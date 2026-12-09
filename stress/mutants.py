#!/usr/bin/env python3
"""Mutation check of the jcstress tests: weaken one guard in core, run the jcstress group that should
catch it, put the code back, and report whether the mutant was caught.

    stress/mutants.py list                              # the mutant ids, one per line
    stress/mutants.py json [id]                         # the same as a JSON array (for a CI matrix)
    stress/mutants.py run <id> [mode] [--clean] [args]  # apply, run, restore; mode defaults to quick
    stress/mutants.py check                             # every mutant still applies and names existing tests

A mutant is caught when jcstress reports at least one FAILED test in its group (jcstress then exits
non-zero, which fails the Gradle task); the failed tests are read from its console output.

Most mutants weaken a memory ordering (an acquire or volatile read made opaque, a release write made
plain). x86 keeps loads and stores in order (TSO) and every atomic read-modify-write there is a full
fence, so those can only fail on a machine that reorders, such as ARM. The "store-buffering" ones can
fail on x86 too (TSO lets a later load pass an earlier store), and the "atomicity" one is a control
that every machine must catch. The "masked" ones weaken an ordering that an atomic read-modify-write
just before it already provides on x86 and on ARM (the AQS enqueue CAS before the semaphore's re-check,
exit()'s getAndAdd of the permit before its read of the waiter count): they are expected to survive, and they stay in the
list in case that neighbour changes. On aarch64 HotSpot compiles getAcquire and getVolatile to the same
instruction (ldar), so a mutant must go down to opaque or plain to change anything there.

--clean runs the mutant's jcstress group on the unchanged code: the baseline when a run is
inconclusive (a test hung, which jcstress reports as an error rather than a failure). Other arguments
go to Gradle. Run from the repository root. Writes one JSON line per run to
stress/build/mutants/<id>[-clean].json. Exit code: 0 caught, 2 survived, 3 inconclusive, 1 error.
"""

import json
import os
import platform
import re
import subprocess
import sys
from pathlib import Path

CORE = "core/src/main/java/dev/resilience4cata/generated/"
REACTOR = "reactor/src/main/java/dev/resilience4cata/reactor/generated/"
OPENTELEMETRY = "opentelemetry/src/main/java/dev/resilience4cata/opentelemetry/"

# id: (kind, file, exact text, replacement, jcstress test regex, what the mutant breaks)
MUTANTS = {
    "timeout-enter-plain": (
        "ordering", CORE + "TimeoutPolicy.java",
        "STATE.setRelease(scope, running); // publishes start and limit to the watchdog",
        "STATE.set(scope, running);",
        "TimeoutStress.TickSeesWholeCall",
        "enter() publishes RUNNING with a plain store: the watchdog may read RUNNING with an old start or limit.",
    ),
    "timeout-watchdog-opaque": (
        "ordering", CORE + "TimeoutPolicy.java",
        "long seen = (long) STATE.getAcquire(this);",
        "long seen = (long) STATE.getOpaque(this);",
        "TimeoutStress.TickSeesWholeCall",
        "The watchdog reads the stamp without acquire: start and limit may be read before it.",
    ),
    "timeout-end-release-cas": (
        "ordering", CORE + "TimeoutPolicy.java",
        "long witness = (long) STATE.compareAndExchangeAcquire(scope, running, call | IDLE);",
        "long witness = (long) STATE.compareAndExchangeRelease(scope, running, call | IDLE);",
        "TimeoutStress",
        "RUNNING -> IDLE without acquire: the next call's limit may be seen with this call's stamp.",
    ),
    "semaphore-recheck-opaque": (
        "masked", CORE + "BulkheadSemaphore.java",
        "        int get() {\n            return (int) VALUE.getVolatile(this);",
        "        int get() {\n            return (int) VALUE.getOpaque(this);",
        "BulkheadSemaphoreStress",
        "A queued thread re-checks the permits with an opaque read: the release's wake-up can be lost.",
    ),
    "waiters-count-opaque": (
        "masked", CORE + "BulkheadWaiters.java",
        "return (int) COUNT.getVolatile(this);",
        "return (int) COUNT.getOpaque(this);",
        "BulkheadWaitersStress",
        "exit() reads the waiter count with an opaque read: a slot freed while a waiter queues is not handed over.",
    ),
    "breaker-quiet-release": (
        "store-buffering", CORE + "CircuitBreakerPolicy.java",
        "QUIET.setVolatile(this, quiet);",
        "QUIET.setRelease(this, quiet);",
        "CircuitBreakerQuietStress",
        "publishQuiet sets quiet with release only: its re-check of the window can pass a failure's write.",
    ),
    "flux-emitter-release": (
        "store-buffering", REACTOR + "FluxCall.java",
        "EMITTER.setVolatile(this, me);",
        "EMITTER.setRelease(this, me);",
        "FluxCallStress.ElementVsEnd",
        "emit marks the emitter with release only: an end can be delivered while an element is in onNext.",
    ),
    "breaker-transition-not-atomic": (
        "atomicity", CORE + "CircuitBreakerPolicy.java",
        "if (PHASE.compareAndSet(this, from, to)) {",
        "if (PHASE.getVolatile(this) == from && PHASE.getAndSet(this, to) != null) {",
        "EventStress|CircuitBreakerStress.ConcurrentFailuresOpenOnce",
        "Control: a check-then-set transition; two threads can both make it. Every machine must catch it.",
    ),
    "breaker-auto-task-stale-check": (
        "atomicity", CORE + "CircuitBreakerPolicy.java",
        "transition(current, new HalfOpen(current.generation + 1, halfOpenCalls, ticker.getAsLong(),",
        "transition(phase(), new HalfOpen(current.generation + 1, halfOpenCalls, ticker.getAsLong(),",
        "CircuitBreakerAutoHalfOpenStress.TaskRacesACall",
        "The autoHalfOpen task swaps whatever phase it finds, not the opening it checked: when a call has already"
        " moved the breaker to half-open, the task moves it again and gives out a second probe.",
    ),
    "breaker-waiting-swap-not-atomic": (
        "atomicity", CORE + "CircuitBreakerPolicy.java",
        "PHASE.compareAndSet(this, current, started);",
        "PHASE.setVolatile(this, started);",
        "CircuitBreakerAutoHalfOpenStress.TwoCallsStartTheProbes",
        "The first calls after autoHalfOpen replace the waiting half-open phase without a compare-and-set: two calls"
        " can each install a started phase with its own permits, and both are let through.",
    ),
    "history-index-not-atomic": (
        "atomicity", CORE[:-len("generated/")] + "event/EventHistory.java",
        "long index = next.getAndIncrement();",
        "long index = next.get();\n            next.set(index + 1);",
        "EventHistoryStress.FirstEventsShareABuffer",
        "Two publishers take the next slot with a read then a write: both can write the same slot, and one event"
        " that fits in the buffer is lost.",
    ),
    "history-ring-created-twice": (
        "atomicity", CORE[:-len("generated/")] + "event/EventHistory.java",
        "return rings.computeIfAbsent(id, k -> new Ring(capacity));",
        "Ring created = new Ring(capacity);\n        rings.put(id, created);\n        return created;",
        "EventHistoryStress.FirstEventsShareABuffer",
        "The first two events of an instance each create its buffer: the second replaces the first, and the event"
        " written to the first is lost.",
    ),
    "otel-bind-after-close": (
        "atomicity", OPENTELEMETRY + "OpenTelemetryMetrics.java",
        "if (closed || !bound.add(registry)) {",
        "if (!bound.add(registry)) {",
        "OpenTelemetryMetricsStress.BindVsClose",
        "bindTo does not check again under the lock that the metrics are open: a close() between its first check and"
        " the registration leaves the gauges registered after close returned.",
    ),
    "otel-bind-twice": (
        "atomicity", OPENTELEMETRY + "OpenTelemetryMetrics.java",
        "if (closed || !bound.add(registry)) {",
        "if (closed || (!bound.add(registry) && false)) {",
        "OpenTelemetryMetricsStress.ConcurrentBind",
        "bindTo relies on its unlocked first check alone: two threads binding one registry both register a callback,"
        " and every gauge point is reported twice.",
    ),
    "flux-missed-request-lost": (
        "atomicity", REACTOR + "FluxCall.java",
        "long more = (long) MISSED_REQUESTED.getAndSet(this, 0L);",
        "long more = 0L;\n            MISSED_REQUESTED.getAndSet(this, 0L);",
        "FluxCallStress.RequestVsNewAttempt",
        "The drain drops the demand that a request left while another thread drained: the new attempt is asked for"
        " the 2 requested before, not the 3 requested meanwhile, and the stream stalls.",
    ),
    "flux-missed-attempt-lost": (
        "atomicity", REACTOR + "FluxCall.java",
        "AttemptSubscriber<T> next = (AttemptSubscriber<T>) MISSED_SUBSCRIBER.getAndSet(this, null);",
        "AttemptSubscriber<T> next = null;\n            MISSED_SUBSCRIBER.getAndSet(this, null);",
        "FluxCallStress.RequestVsNewAttempt|FluxCallStress.LateAttemptVsNewAttempt",
        "The drain drops an attempt that subscribed while another thread drained: the retry's new attempt is never"
        " asked for elements.",
    ),
    "flux-late-attempt-wins": (
        "atomicity", REACTOR + "FluxCall.java",
        "boolean newer = now == null || next.number > now.number;",
        "boolean newer = true;",
        "FluxCallStress.LateAttemptVsNewAttempt",
        "An attempt that subscribes late replaces a newer one: the late attempt, which the retry has moved on from,"
        " gets the demand.",
    ),
}

FAILED = re.compile(r"\[FAILED\]\s+(\S+)")
HUNG = re.compile(r"^(\S+) \[[^\]]*\] had timed out", re.MULTILINE)


def apply(file, old, new):
    path = Path(file)
    text = path.read_text()
    count = text.count(old)
    if count != 1:
        raise SystemExit(f"error: expected the mutated text exactly once in {file}, found {count}:\n{old}")
    path.write_text(text.replace(old, new))
    return text


def run(mutant_id, mode, clean, gradle_args):
    if mutant_id not in MUTANTS:
        raise SystemExit(f"error: unknown mutant {mutant_id}; known: {', '.join(MUTANTS)}")
    kind, file, old, new, tests, what = MUTANTS[mutant_id]
    original = None if clean else apply(file, old, new)
    try:
        # --configure-on-demand: a plugin that only the native and Quarkus projects apply cannot fail the run.
        command = ["./gradlew", "--configure-on-demand", ":stress:jcstress", f"-Pjcstress=-m {mode} -t {tests}",
                   "--console=plain"]
        command += gradle_args  # for example the CI's JDK selection
        process = subprocess.run(command, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
        output = process.stdout
        sys.stdout.write(output)
    finally:
        if original is not None:
            Path(file).write_text(original)
    failed = sorted(set(FAILED.findall(output)))
    hung = sorted(set(HUNG.findall(output)))
    if process.returncode != 0 and not failed and not hung:
        print(f"error: the run failed without a jcstress result (exit {process.returncode})", file=sys.stderr)
        return 1
    # A test that hangs is a jcstress error, not a forbidden outcome: it may be the mutant (a lost
    # wake-up) or the machine (a loaded two-core runner). A clean run of the same group tells which.
    verdict = "caught" if failed else "inconclusive" if hung else "survived"
    record = {
        "mutant": mutant_id,
        "kind": kind,
        "clean": clean,
        "arch": platform.machine(),
        "mode": mode,
        "verdict": verdict,
        "caught": bool(failed),
        "failed": failed,
        "hung": hung,
        "what": what,
    }
    out = Path("stress/build/mutants")
    out.mkdir(parents=True, exist_ok=True)
    (out / f"{mutant_id}{'-clean' if clean else ''}.json").write_text(json.dumps(record) + "\n")
    label = f"{mutant_id} (clean code)" if clean else f"mutant {mutant_id} ({kind})"
    detail = f" by {', '.join(failed)}" if failed else f", hung: {', '.join(hung)}" if hung else ""
    print(f"\n{label} on {record['arch']}: {verdict}{detail}")
    return {"caught": 0, "survived": 2, "inconclusive": 3}[verdict]


def check():
    """Every mutant's text is in its file exactly once, and its jcstress groups name existing test classes.

    The build runs it: code changes move the text a mutant weakens, and stress-mutants, run by hand, would only
    find out then (two mutants had gone stale for weeks that way)."""
    sources = {p.stem: p.read_text() for p in Path("stress/src").rglob("*.java")}
    problems = []
    for mutant_id, (_, file, old, _, tests, _) in MUTANTS.items():
        count = Path(file).read_text().count(old)
        if count != 1:
            problems.append(f"{mutant_id}: its text is in {file} {count} times, expected once:\n    {old}")
        for group in tests.split("|"):
            outer, _, inner = group.partition(".")
            if outer not in sources:
                problems.append(f"{mutant_id}: no jcstress class {outer} under stress/src")
            elif inner and not re.search(r"\bclass " + re.escape(inner) + r"\b", sources[outer]):
                problems.append(f"{mutant_id}: no class {inner} in {outer}")
    for problem in problems:
        print(f"error: {problem}", file=sys.stderr)
    if problems:
        print("Update the mutant in stress/mutants.py to the code as it is now.", file=sys.stderr)
        return 1
    print(f"{len(MUTANTS)} mutants apply, and their tests exist")
    return 0


def main():
    args = sys.argv[1:]
    if args and args[0] == "check":
        return check()
    if not args or args[0] not in ("list", "json", "run"):
        print(__doc__)
        return 1
    only = args[1] if args[0] == "json" and len(args) > 1 and args[1] else None
    ids = [only] if only else list(MUTANTS)
    if only and only not in MUTANTS:
        raise SystemExit(f"error: unknown mutant {only}; known: {', '.join(MUTANTS)}")
    if args[0] == "list":
        print("\n".join(ids))
        return 0
    if args[0] == "json":
        print(json.dumps(ids))
        return 0
    if len(args) < 2:
        print("usage: stress/mutants.py run <id> [mode] [--clean] [gradle args...]", file=sys.stderr)
        return 1
    rest = args[2:]
    mode = rest.pop(0) if rest and not rest[0].startswith("-") else "quick"
    clean = "--clean" in rest
    return run(args[1], mode, clean, [a for a in rest if a != "--clean"])


if __name__ == "__main__":
    sys.exit(main())
