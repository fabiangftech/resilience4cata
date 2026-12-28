# Toward 2.0 and 3.0: a compiler of resilience policies :id=vision

resilience4cata started as a resilience library with no proxies: an annotation processor writes the code that a
framework would otherwise build at run time. Because the processor sees every policy of a method before the code
runs, it can do more than a library: check the policies, explain what they add up to, and tie each one to what is
observed in production. This page plans that direction for 2.0 and the 2.x line; a 3.0 exists only if that work
needs a break.

The [roadmap](roadmap.md) covers what Resilience4j has and the work of the 1.x line; this page covers what comes after.
Each decision here is a proposal until its pull request starts: the owner confirms or changes it there. A task built is
marked done here, with its pull request's number. The checks are ordered by the evidence that they prevent real
incidents ([sources](#sources)).

## The idea :id=idea

A protected method goes through six steps: **declare → validate → plan → generate → prove → observe**. Most of them
exist today, but the plan stays inside the processor and the telemetry does not know about it.

| Step | 1.4.0 (1 January 2027) | State |
|---|---|---|
| Declare | Policy annotations, [bundles](guides/bundles.md), `@PolicyOrder`; one expectation, [`@TimeBudget`](policies/README.md#time-budget) | Time is the only expectation that can be declared |
| Validate | `R4C-*` errors at compile time ([error codes](errors.md)) | Errors only: no warning or note yet |
| Plan | The order of the layers, the worst case of a [time budget](policies/README.md#time-budget), the [manifest](guides/configuration.md#manifest) | Opt-in: the attributes as written, and the worst case |
| Generate | Straight-line code per method, `<Type>$Resilient` | Done |
| Prove | `testkit` and its `ManualClock` ([testing](guides/testing.md)) | Scenarios over generated code exist only in this repository's tests |
| Observe | [Micrometer](guides/micrometer.md) and [OpenTelemetry](guides/opentelemetry.md) metrics | Not linked to the plan |

Being more than a library means making **the compiled plan the product**: something a team reads, compares between
versions, reasons about and checks against what runs. We know of no other library or proxy that publishes such a plan
from the code: meshes and libraries show their effective configuration only at run time (Envoy's configuration dump,
`istioctl proxy-config`, Resilience4j's endpoints); .NET's standard HTTP resilience handler checks at startup that its
timeouts and its breaker's window agree; and service meshes bound retries with budgets at run time without analysing
them first. The runtime in `core` stays, as the engine that executes the plan.

A team declares two things: what it applies, the policies, and what it expects of them, a **contract**: how long the
caller may wait, how many attempts the method may start, how many calls may run at once in one instance, and whether
repeating it is safe. `@TimeBudget` is the first clause of that contract, and the compiler already checks it against
the policies. The contract is the architect's tool: a limit reviewed in a pull request, checked by the build with the
values it knows and again by each instance with the values it runs with.

## One operation, one pull request :id=example

What the contract adds, on one method. The retry and the timeout, with its [`total`](policies/timeout.md#total) for
the whole operation (R2-POLICY-1), compile since 1.4.0; the contract (R2-CONTRACT-1) is planned, and its syntax is
decided in its pull request.

<!-- not-compiled: the contract is planned, not built -->
```java
@ResilienceContract(maxLatency = "500ms", maxAttempts = 2, sideEffects = IDEMPOTENT)
@Retry(maxAttempts = 2, delay = "50ms", backoff = FIXED)
@Timeout(value = "200ms", total = "500ms")   // 200 ms per attempt, 500 ms for the whole operation
Quote quotePrice(String sku);
```

**The contract holds.** How long a call can last and how many attempts can start are two questions, checked apart.

- *Duration.* Two attempts that each use their whole timeout take 200 + 50 + 200 = 450 ms, within `maxLatency`.
- *Attempts.* The retry allows two, so at most two can start: `maxAttempts = 2` holds.

**A pull request raises the attempts to three.** The deadline still bounds the duration, but not the attempts.

- *Duration.* The sequence that uses every timeout would take 200 + 50 + 200 + 50 + 200 = 700 ms. The deadline cuts it:
  the third attempt would start at 500 ms, with nothing left, so it does not start, and the caller waits at most
  500 ms. `maxLatency` still holds.
- *Attempts.* If the first two attempts fail in 10 ms each, the third starts at 10 + 50 + 10 + 50 = 120 ms, with
  380 ms of the deadline left. The retry starts an attempt while time is left after its wait, so the deadline allows
  three attempts, and `maxAttempts = 2` fails. A stricter rule, which starts no attempt that cannot finish in time, is
  proposed for later (R3-ADAPT-1); it would not change this case, since 380 ms is more than the 200 ms timeout.

**The diagnosis** names the scenario, not only the sum (its wording is decided in R2-CONTRACT-1's pull request):

```text
quotePrice: @ResilienceContract(maxAttempts = 2), but 3 attempts can start:
    attempt 1 fails after 10ms, wait 50ms
    attempt 2 fails after 10ms, wait 50ms
    attempt 3 starts at 120ms, with 380ms of the 500ms deadline left
  An early failure leaves room for a third attempt: the deadline cuts only the slow sequence (700ms).
```

To count attempts, the check assumes every earlier attempt fails as early as a retried failure can, and every wait is
its shortest after jitter. An attempt is left out of the count only when the rules stop it from starting in every
scenario they allow; a deadline that cuts only slow sequences removes none.

**Where the change is caught** depends on where it is made:

- *In an annotation.* The build fails: at compile time the contract is checked with the values the processor knows,
  those written in the annotations and the built-in defaults.
- *In a deployment's configuration.* The build does not see it. The plan check (R2-PLAN-2) shows it in the pull
  request only if the project's CI runs that check with that deployment's configuration.
- *Always, when an instance is created.* The contract is checked again with the effective configuration; an override
  that breaks it fails `Resilient.of` or `Resilient.create` before any call, as a time budget does today
  ([R4C-REG-010](errors.md#r4c-reg-010)).

**In production**, Micrometer and OpenTelemetry report what happens; dashboards and alerts on them, in Grafana or the
like, belong to the team. The attempts with their number (R2-METRICS-2) show whether a third attempt ever ended, and
the duration of logical calls gives their average wait. They report sums of what was observed, not what the plan
allows: they cannot say how long the slowest call waited, nor whether one call broke a clause
([what telemetry can show](#telemetry-semantics)).

**Nested retries.** A caller with its own retry of three attempts calls `quotePrice()` once per attempt. If each of
its attempts reaches `quotePrice()` once, `quotePrice()` keeps its two attempts, no client library, proxy or remote
service retries on its own, and no outer deadline cuts them, one call of the caller can send up to 3 × 2 = 6 calls
to the service: a bound under those conditions, not a measurement. Metrics are aggregates: the attempts of
`quotePrice()` divided by the caller's logical calls give an average, and cannot say whether one original call reached
six. Checking the amplification per original call needs each attempt joined to the call that caused it: the
in-process context of the deadlines carries the outer call into the nested one (R3-ANALYSIS-4), and a trace puts every
attempt under the span of its logical call, so the attempts can be counted per root.

**Through the lines.** Today (1.4.0) there is no attempts clause. Without `total`, `@TimeBudget("500ms")` fails the
change only by its time, since the three attempts can take 3 × 200 ms + 50 ms + 50 ms = 700 ms
([R4C-BUD-001](errors.md#r4c-bud-001)). With `total = "500ms"` the worst case is capped at 500 ms, the time fits, and
nothing sees the third attempt: only `maxAttempts` will. In 2.0 the plan is written by default with the margin of each clause, so a reviewer sees how close
a change brings the operation to its limits; the nested case is reported at run time by R3-ANALYSIS-4.

## What a contract counts :id=contract-semantics

Two implementations of the contract must give the same answer on the same method. So each clause names the unit it
counts and what stays outside it, and a clause the check cannot prove fails: it never passes by default. R2-CONTRACT-1
implements these semantics; the wording of its diagnoses and its error codes are decided in its pull request.

### The units :id=contract-units

| Unit | What it is | Bounded by |
|---|---|---|
| Logical call | One call of the protected method by its caller, until it returns or fails, the fallback included | — |
| Attempt | One pass through the layers inside the retry or the hedge. It counts as started even when a layer inside it rejects it. A method with neither makes one attempt per logical call | `maxAttempts` |
| Delegate invocation | An attempt that reaches the method: no layer rejected it | — (at most `maxAttempts`) |
| Attempt in flight | A delegate invocation that a bulkhead or an adaptive limit still counts: from taking its slot until the method returns, its stage completes or its stream ends, or until it is cancelled | `maxConcurrency` |
| Caller's wait | The time from the call until the logical call returns or fails, without the fallback's own time | `maxLatency` |

Each clause bounds one unit, and nothing else:

- **`maxLatency`** bounds the caller's wait, as a time budget does. Outside it: the fallback's own time; a timer that
  fires a few ticks late; synchronous code that ignores the timeout's interrupt; the time an asynchronous method takes
  before it returns its stage, which no timeout covers ([timeout](policies/timeout.md#async-the-future-fails)); and
  work that keeps running after a timeout cancelled it. It does not bound the end-to-end latency of a request, which
  includes the work of the service behind.
- **`maxAttempts`** bounds the attempts one logical call can start, with the [counting rule](#example). A rejected
  attempt counts, since it was started, so the delegate invocations of one call are never more than `maxAttempts`,
  though they can be fewer.
- **`maxConcurrency`** bounds the attempts in flight in one instance. Only an enabled bulkhead or adaptive limit that
  counts attempts meets it: one inside the hedge, or one anywhere on a method with no hedge, since a retry's attempts
  never overlap. A limiter outside a hedge counts logical calls, each of which can have every hedged attempt in
  flight, so it bounds its limit times the hedge's `maxAttempts`. Outside the clause: work that a timeout gave up on
  (a bulkhead inside the timeout frees its slot when the timeout cancels the attempt), other instances and replicas,
  and the concurrency of the service behind. A limiter shared by `name` bounds its methods together, so it meets each
  method's clause when its limit is no larger.
- **`sideEffects`** is declared by the team, never inferred: the processor does not read method bodies. The plan
  prints it as declared, apart from the values the check computed.

### A hedge and a bulkhead :id=contract-hedge

The same number makes two different limits, depending on the order:

<!-- not-compiled: the contract is planned, not built -->
```java
@ResilienceContract(maxConcurrency = 5)
@Hedge(maxAttempts = 3, delay = "50ms")
@Bulkhead(maxConcurrent = 5)
CompletableFuture<Quote> quote(String sku);
```

- *In the default order* the bulkhead is inside the hedge and counts attempts: at most 5 are in flight, and the
  clause holds.
- *With `@PolicyOrder({BULKHEAD, HEDGE})`* the bulkhead counts logical calls. Five calls, each with up to three
  overlapping attempts (when the hedge budget allows them), put up to 15 attempts in flight. The clause fails, and the
  diagnosis names the order: `quote: maxConcurrency = 5, but 15 attempts can be in flight: the bulkhead (5) is
  outside the hedge (3 attempts)`.

A team that means to limit callers rather than attempts writes no `maxConcurrency`; the plan shows both numbers
anyway.

### Disabled policies, configuration and order :id=contract-inputs

- **A disabled policy limits nothing.** A bulkhead or an adaptive limit with `enabled = false` admits every call, and
  a disabled timeout bounds no time, so neither meets a clause. Written in an annotation, the build fails. A disabled
  retry or hedge makes one attempt, which `maxAttempts` counts as such.
- **Configuration.** At compile time the check uses the values as written and the built-in defaults. A policy that
  configuration can still change (a named `config`, configuration keys, `enabled` not written) is marked in the plan
  as checked again when the instance is created, and its compile-time result does not count as proved for a
  deployment. When the instance is created, the effective configuration decides by the same rules:
  `defaults.bulkhead.enabled=false` fails `Resilient.of` or `Resilient.create` when that bulkhead was what met
  `maxConcurrency`. A [locked](guides/configuration.md) annotation value is final.
- **Shared names.** A policy shared by `name` is checked with the configuration it has once created, which is one for
  all its methods ([R4C-REG-008](errors.md#r4c-reg-008)).
- **Order.** The check reads the effective order, `@PolicyOrder` included: the one the generated code runs.
- **Contradictions.** `@TimeBudget` and `maxLatency` on one method are the same clause written twice, and the build
  fails, whatever their values. A contract on a type and one on its method merge clause by clause, with the
  precedence of policy attributes: interface, interface method, class, class method.

### Supported methods :id=contract-support

| Method | `maxLatency` | `maxAttempts` | `maxConcurrency` | `sideEffects` |
|---|---|---|---|---|
| Synchronous | Yes | Yes | Yes, while the method runs | Yes |
| `CompletionStage`, `CompletableFuture` | Yes, without the time taken to return the stage | Yes | Yes, until the stage completes or is cancelled | Yes |
| `Mono` | Yes, from the timeouts of its attempts: `total` is not available there ([R4C-ASY-005](errors.md#r4c-asy-005)) | Yes | Yes, until it completes or is cancelled | Yes |
| `Flux` | No: the build fails | Yes: the subscriptions the retry makes | Yes, until the stream ends or is cancelled | Yes |
| `Pipeline` | Not yet: R2-CONTRACT-3 | | | |

A [`Flux`](guides/reactor.md#flux)'s `@Timeout` bounds the time without an element, so a stream that keeps emitting
can run without end, and no policy bounds the whole stream. `maxLatency` cannot be proved there and is refused, as a
time budget on a `Flux` is today ([R4C-BUD-003](errors.md#r4c-bud-003)), until a [deadline](guides/deadlines.md) can bound a whole stream.

### When a clause cannot be proved :id=contract-unproved

A clause holds only when the check proves it from the plan; a value that is unknown or unbounded does not prove it.
A missing limiter, a disabled one, a clause that the method's form does not support: each fails with a diagnosis that
says why the clause could not be proved, not only that it failed. A value known only once the instance is created
is checked then, and the plan says so. A clause the team does not write is not checked.

### Worked cases :id=contract-cases

Each case is an acceptance test of R2-CONTRACT-1, and an example in every language of this documentation:

| Case | Result |
|---|---|
| Hedge of three attempts, bulkhead of 5 in the default order, `maxConcurrency = 5` | Holds: 5 attempts in flight |
| The same with `@PolicyOrder({BULKHEAD, HEDGE})` | Fails at compile time: 15 attempts in flight |
| Bulkhead of 5 with `enabled = false`, `maxConcurrency = 5` | Fails at compile time: no limiter |
| Bulkhead of 5 that `defaults.bulkhead.enabled=false` disables, `maxConcurrency = 5` | Fails when the instance is created |
| Three attempts under a 500 ms deadline, `maxAttempts = 2` | Fails through an early failure ([above](#example)) |
| `Flux` with `@Timeout("5s")`, `maxLatency = "10s"` | Fails at compile time: nothing bounds the whole stream |
| `CompletableFuture` method with `@Timeout("200ms")` and a fallback, `maxLatency = "300ms"` | Holds; the plan notes that the fallback's own time and the time taken to return the stage are not counted |

## What a plan check proves :id=plan-semantics

A plan check (R2-PLAN-2) is worth something only when the same code gives the same plan on every build, and when
incomplete input cannot pass for a proof. These are the rules R2-PLAN-1 to R2-PLAN-3 implement; field names are
decided in their pull requests.

### Three kinds of values :id=plan-values

| Kind | Where | What it is |
|---|---|---|
| Declared | The compiled plan, `attributes` | The attributes as written, once merged with the type's and the bundles'. Defaults are left out, as in the manifest today ([design](design.md#manifest)) |
| Computed | The compiled plan, `worstCase` and later fields | What the processor derives by arithmetic from the declared values and the built-in defaults: the worst case, the attempts, the margin of each clause |
| Resolved | The resolved plan (R2-PLAN-3), at run time | The values an instance has once its configuration is resolved. Never in the compiled plan |

A computed value can be reproduced from the plan alone. Each plan names its **ruleset**: a number that identifies the
table of built-in defaults and the arithmetic that produced its computed values, published in this documentation for
every ruleset. It changes only when a default or the arithmetic changes, never with each release, so an upgrade that
changes neither rewrites no plan. One that does changes the ruleset line and the computed values it affects, and the
check reports those changes as coming from the ruleset, apart from changes in the code. Each policy also lists the
names of the attributes it took from the defaults, without their values, so that a reader sees which numbers the
code did not choose.

### The preview in 1.x and format 2 :id=plan-format

Until 2.0 the compiled plan is the manifest that `-Ar4c.manifest=true` writes, with new fields: `format` stays `1`, as
[compatibility](reference/compatibility.md#beyond-java) promises, and a reader written for 1.4.0 ignores the fields it
does not know. Fields still marked as a preview may change between minor versions; the format's page says which, and a field enters
`contract/manifest.txt`, which forbids changing it, when it leaves the preview. In
2.0 the plan is written by default and `format` becomes `2`, only for what cannot be added: the default and the
removal or renaming of fields. The migration guide lists each one, for example:

```text
// format 1 (1.x, with the preview fields)
{ "format": 1, "ruleset": 1, "type": "com.acme.QuoteClient", "methods": [ … ] }
// format 2 (2.0): written by default; renamed or removed fields are listed in the migration guide
{ "format": 2, "ruleset": 1, "type": "com.acme.QuoteClient", "methods": [ … ] }
```

A plan check reads both formats, so a baseline committed in 1.x can be compared with a 2.0 build.

### Identity, order and discovery :id=plan-identity

- **Identity.** A plan is identified by its module and its type's binary name; a method by its name and erased
  parameter types, as `method` is today (`charge(java.lang.String,long)`), so overloads stay apart. The module is
  given by the build (the Gradle project path or the Maven `groupId:artifactId`), since the processor does not know
  it.
- **Order.** Files are compared by identity, never by position: a method moved within its type is not a change. Inside
  a file, the order stays as in format 1, and the same input always writes the same bytes, on javac and on ECJ.
- **Discovery.** The check never lists a class path. Its inputs are explicit: the directory of the committed baseline
  and the class output directories of the modules the build names. In each class output, every generated
  `$Resilient` class must have its plan and every plan its generated class, so a stale plan is found whether the build
  was clean or incremental, and whether Gradle's `Sync` or Maven's `copy-resources`, which keeps the files of removed
  types, copied it.
- **Dependencies.** A library's plans are inputs only when the build names that library. Its plan says which ruleset
  produced it, so libraries compiled by different 1.x processors can be checked together.

### Outcomes :id=plan-outcomes

A check reports what it compared and what it could not compare. Only a complete comparison with no change passes:

| Input | Outcome |
|---|---|
| Same plans, clean or incremental build | Passes |
| A changed declared value | Fails, naming the change: "`search`: `Retry.maxAttempts` 3 → 5; worst case 3.6s → 7.2s" |
| A changed ruleset | Fails, naming the ruleset and each computed value it changed, apart from code changes |
| A removed type or method | Fails, naming it, until the baseline drops it |
| A generated class without its plan, or a plan without its class | Fails: the plan is missing or stale |
| One type in two modules | Fails: the plan is duplicated |
| A `format` the check does not know | Fails, naming the format and the version of the check needed |
| A value that is unbounded or unknown (`worstCase` `null`) | Compared as a value; it never counts as meeting a clause ([contracts](#contract-unproved)) |
| A class generated before 1.4.0, which has no plan | Not covered: listed, and it fails the check unless the project lists it as accepted |
| No plan at all | Fails: an empty input proves nothing |

Coverage is reported apart from changes: how many protected types had a plan, and which did not.

### Checking a deployment :id=plan-deployment

A deployment's resolved plans are computed in a test, without starting the application: the check reads the
deployment's configuration files and an environment given to it explicitly, never the machine's own, and creates each
instance over a stub implementation, as `Resilient.of` already allows. Only keys of resilience4cata are read, and none
of them holds a secret, so the check needs no production credentials; a file that does hold them should not be
given to it. A committed resolved plan holds the resolved values and the key each came from, never the file's other
keys, its location on disk or values of the environment that are not keys of resilience4cata. The endpoints of
R2-PLAN-3 follow the same rule.

### Worked cases :id=plan-cases

Each case is an acceptance test of R2-PLAN-1 or R2-PLAN-2, and an example in every language of this documentation:

| Case | Result |
|---|---|
| Two builds of the same code, one clean and one incremental | Same bytes; the check passes |
| An upgrade that changes a built-in default | The ruleset changes, and the check names the computed values it changed |
| A protected type deleted, with Maven's `copy-resources` | The stale plan is found; the check fails |
| Two modules, each with its own protected types | Each plan is identified by its module; one change is reported once, in its module |
| A deployment's `instances.search.retry.maxAttempts=5` against `maxAttempts = 3` in a contract | The deployment's resolved plan breaks the clause; the check fails in CI before the instance would fail at startup |

## What telemetry can show :id=telemetry-semantics

Metrics tell a team how a policy behaves over time; they do not prove that every call kept its contract. This section
says what joins a metric to a plan, what each existing counter counts, and what only a test or a complete trace can
show. It prescribes no new metric, tag or tracing API: those are decided in the pull requests of R2-METRICS-4,
R3-ANALYSIS-4 and R3-TRACE-2.

### Three identities :id=telemetry-identity

| Identity | What it names | Where it is found |
|---|---|---|
| Method | One protected method: its type's binary name and its erased signature, as the [plan](#plan-identity) identifies it | The plan. It is also the instance id of a policy with no `name` ([observability](guides/observability.md)) |
| Policy instance | One policy in one registry: its kind and its instance id, the `name` it was given or the id derived from its method | The plan, the metrics' `name` tag, events and snapshots |
| Deployment | The service, the replica and the registry an instance runs in | Not in the library's tags: the exporter adds it, as OpenTelemetry's resource or Prometheus's `job` and `instance` labels |

A metric joins a plan through the policy instance: its kind and its `name` tag. The join is one to many. A policy with
no `name` belongs to one method, so its metrics belong to that method. A `name` shared by several methods is one
instance, and its metrics are the sum of their calls:

<!-- not-compiled: an illustration of a shared name -->
```java
@Retry(name = "catalog", maxAttempts = 3)
List<Item> search(String query);

@Retry(name = "catalog", maxAttempts = 3)
List<Item> suggest(String prefix);
```

`r4c.retry.attempts{name="catalog", attempt="3"}` counts the third attempts of both methods. The join leads to both,
and no metric says which one made a given attempt: a team that wants each method apart gives each its own `name`. No
tag with the method is added for this, and none with a call or trace id, which would grow without bound. The same
`name` in two services, or in two registries, is told apart only by the deployment's labels, which the team's exporter
sets.

### What the counters count :id=telemetry-units

In the units of a [contract](#contract-units), the metrics of 1.4.0 count:

| Unit | Metric | What is left out |
|---|---|---|
| Logical call, ended | `r4c.retry.calls`, `r4c.circuitbreaker.calls`, `r4c.timeout.calls`, with `recordCalls` | Cancelled calls; a disabled timeout counts nothing |
| Logical call, rejected by a layer | `r4c.calls.rejected`, with the layer as `kind` | — |
| Attempt, ended | `r4c.retry.attempts`, by `attempt` (`1`, `2`, `3`, `4+`) and `outcome`, with `recordAttempts` | Cancelled asynchronous attempts; a hedge's attempts until 1.5 |
| Attempt rejected inside the retry | `r4c.retry.attempts{outcome="rejected"}`: an inner layer or a passed deadline refused it, so the method was not called | — |
| Delegate invocation | The attempts with `outcome` `success` or `failure` | Cancelled attempts |
| Attempt in flight | `r4c.bulkhead.concurrent.calls` and `r4c.adaptivelimit.concurrent.calls`, gauges read at each scrape | What happens between two scrapes: the peak is not seen |
| Caller's wait | The `.duration` counters, with `recordLatency`: a sum of seconds | Any single call: a sum gives an average, not a maximum or a percentile |

Absent is not zero. An instance whose key is off exports no series, and a series that does not exist proves nothing.
Older generated code supplies less: a synchronous retry generated before 1.4.0 counts its failures but not its
successes, and no attempts ([design](design.md#call-metrics-generated)); asynchronous, `Mono`, `Flux` and `Pipeline`
retries count everything with any generated code. A check that reads metrics reports such an instance as not covered,
never as passing. These metrics stay as they are: what is missing is added beside them.

### Per-call conformance :id=telemetry-conformance

Two questions need two tools:

- **Monitoring** asks how a policy behaves over time: rates, averages, how often a third attempt ends. Sums and counts
  answer it, and they cost little. They never prove that every call stayed within a clause: a sum of durations hides
  its maximum, and a count of attempts hides which call made them.
- **Conformance** asks whether one call broke its contract. Only a complete record of that call answers it: each
  attempt, its outcome and its time, joined to its logical call and to the original call above it. A complete record
  can show a breach. It cannot certify the calls it did not record: sampled traces and missing context leave calls
  unseen, and a check reports how many it saw, apart from what it found.

What per-call conformance needs, before R3-ANALYSIS-4 and R3-TRACE-2 can promise it:

- **The context reaches the nested call.** The deadlines' in-process context already reaches asynchronous attempts;
  each kind of method (sync, async, `Mono`, `Flux`, `Pipeline`) is supported only once a test shows it, and a call
  that the context does not reach is counted as not seen, never as a call with no nesting.
- **Sampling is stated.** A trace that is sampled, or a span that is missing, makes that call unknown, never conforming.
- **Its cost is an opt-in.** Counting per original call reads and carries state on every call, so it is off by
  default and measured, before and after, as any change to the hot path.
- **One process.** The context does not cross the network; topology across services comes from traces or a mesh,
  never from the plan files alone.

A deterministic test can assert exact conformance, because it records every call: `testkit` runs the generated code
over a stub with a `ManualClock`, so each attempt, wait and cut is known, as in R3-SIM-1.

### Worked cases :id=telemetry-cases

Each case is an acceptance test of R2-METRICS-4, R3-ANALYSIS-4 or R3-TRACE-2, and an example in every language of this
documentation:

| Case | What can be shown |
|---|---|
| `search` and `suggest` share the retry `catalog` | The metrics join to both methods; no metric attributes an attempt to one of them |
| An inner breaker rejects the retry's second attempt | It counts as attempt `2` `rejected`: started, with no call of the method |
| A caller cancels an asynchronous call during its second attempt | Neither the call nor that attempt is counted; the first attempt is |
| A trace loses the span of one nested call | That original call is reported as unknown, and the count of calls seen drops by one |
| A test with a `ManualClock` and a stub that fails twice | The assertion sees exactly three attempts and their times, and fails if the plan allows two |

## What a replay proves :id=replay-semantics

A finite set of scenarios cannot prove a bound by itself: failure times, jitter and overlapping hedges are continuous,
and the two worst cases (the longest wait and the most attempts) come from different paths. This section says what
R3-SIM-1 claims, how its search is bounded, and what it never claims. It complements the arithmetic of time budgets
([design](design.md#time-budgets)) rather than repeating it.

### Three tools, three claims :id=replay-claims

| Tool | What it shows | What it does not show |
|---|---|---|
| The arithmetic bound | An upper bound on every execution of the supported model: `WorstCase` at compile time and when an instance is created | That some execution reaches it: the bound may be loose, for example a retry's `maxDuration` cap plus one attempt |
| A witness | One concrete execution, built deterministically and played over the generated code with a `ManualClock`, that reaches a value | That the bound is tight, when the witness stays below it; anything about the executions it did not play |
| Exhaustive analysis | Every execution of a finite abstract model, below | Anything outside that model: other timings, other policies, non-cooperative work |

### The model :id=replay-model

Each attempt ends in one outcome from a finite set, at a boundary of the time it may take:

- **Success**, or **a failure that is not retried**: the path ends.
- **A retried failure**, at the earliest (at once) or at the latest (just before its timeout).
- **A timeout**, at its value or where the deadline cuts it.
- **A rejection** by an inner layer (breaker, bulkhead, rate limiter, adaptive limit, a passed deadline), which takes
  no time and counts as an attempt.

Each wait takes its shortest or its longest value after jitter. An attempt whose wait ends with no time left on the
deadline does not start, as the [deadline guide](guides/deadlines.md) shows; equality counts as no time left. The
layers are read in the effective order, `@PolicyOrder` included, so a timeout around the retry and one per attempt
give different models. A policy whose decision depends on history (a breaker's window, a hedge budget, an adaptive
limit) is modelled by the admission that lengthens the path: it admits, or rejects at once where a rejection is
retried. A hedge's attempts start at their delays, or earlier after a failure listed in `hedgeOn`.

Outside the model, as for the contract: the fallback's own time, the timer's lateness, synchronous code that ignores
the interrupt, the time an asynchronous method takes to return its stage, and work that goes on after a cancel.

Boundaries are enough for the two worst cases of a retry under timeouts and a deadline: the longest wait comes from the
latest failures and the longest waits, and the most attempts from the earliest failures and the shortest waits. Both
witnesses are therefore built directly; exhaustive analysis is for checking the model itself, and for combinations
where a path's length is not monotone in its times.

### Bounded search :id=replay-search

Four continuing outcomes and two waits give eight choices per retried attempt, so a retry of N attempts has 8^(N−1)
prefixes: 64 for three attempts, about 134 million for ten. A search is therefore bounded:

- **Limits** on states, attempts and simulated time, stated in the report.
- **Pruning** only where it is sound: a prefix that has passed the deadline ends; prefixes that reach the same state
  (attempt number, time used, time left) are merged.
- **Determinism:** outcomes are tried in a fixed order, and any random choice comes from a seed the report prints,
  so a run can be replayed.
- **Three results:** *complete*, every state of the finite model was visited; *truncated*, a limit was reached, with
  what was visited and which limit stopped it, and it is never reported as complete; *counterexample*, an execution
  beyond the bound or the contract, with its trace.

### What a test establishes :id=replay-oracle

- **No played execution exceeds the arithmetic bound.** The generated code, on a `ManualClock`, is the oracle; a
  failure prints the trace and the first step where it diverges from the plan's timeline. The time budgets already
  test this over random retries and timeouts.
- **Each worst case has its own witness.** For the [example](#example) once its attempts are raised to three (a 200 ms
  timeout each, waits of 50 ms, `total = "500ms"`):

```text
longest wait     attempt 1 times out at 200ms, wait 50ms
                 attempt 2 times out at 450ms, wait 50ms
                 500ms: no time left, attempt 3 does not start              -> 500ms, 2 attempts
most attempts    attempt 1 fails at once, wait 50ms
                 attempt 2 fails at once, wait 50ms
                 attempt 3 starts at 100ms                                  -> 3 attempts
```

- **A counterexample fails the test.** Generated code that started a fourth attempt, or kept the caller 520 ms, would
  fail with its trace and the step where it left the plan.

Out of scope, as on the rest of this page: load, network timing, predictions of how an algorithm performs, and
guarantees for a fleet.

## The rules :id=rules

- **Real major versions, started by conditions, not by a date.** 2.0 is a major in the sense of
  [compatibility](reference/compatibility.md): it may break what 1.x kept. A break is listed in the major's section
  below before its work starts, and comes with a migration guide. A major starts only when
  [its conditions](#gate-2) are met, and is not made without a break that needs it: the work after 2.0 ships in 2.x
  minors, and a 3.0 exists only if one of them needs a break.
- **Opt-in first, default in the major.** What a major turns on by default ships first as an opt-in in a minor version
  of the line before (marked `@Experimental` while it settles), so that it is used before it becomes the default.
- **Evidence first.** Checks are built in the order of the evidence that they prevent incidents. An analysis finding is
  reported as a note: a build fails on one only when the project asks for it, as a contract does. An invalid
  declaration stays an error, as every `R4C-*` code is today.
- **The hot path stays as it is.** No allocation on success, no lock, no clock read that a feature does not need, JMH
  numbers before and after for any change to a policy. Analysis happens at compile time and when an instance is
  created, never on a call.
- **Checked, not synthesized.** The team picks the policies and their numbers; the compiler checks them against the
  contract, and derives only what follows from it by arithmetic, printed in the plan as if written. It never picks a
  number that needs data it does not have: the latency, error rate or capacity of the service behind.
- **Adaptation stays inside the plan.** At run time a policy may lower a limit and raise it back up to its ceiling, or
  give up work the plan allows, such as an attempt that cannot finish before the deadline, but never goes beyond the
  plan's worst case. Each such decision is an event and a metric, and can be watched before it is enforced; watching
  shows when a controller would act, not where it would settle.
- **Per call, not per system.** The plan bounds what one call and one instance can do. Metastable failures depend on
  rates, queues and the number of instances, so passing every check of the plan does not certify a system against
  them.
- **Measured, not promised.** No cost or speed is claimed before it is measured ([benchmarks](benchmarks.md)).
- **The library ends at telemetry.** It emits metrics through Micrometer and OpenTelemetry; dashboards and alerts
  belong to Grafana and the like.
- **What an annotation processor can see.** A processor that runs on javac and on ecj, as this one is tested to, sees
  signatures, not method bodies, and cannot list the resources of its dependencies. Which protected method calls which
  is therefore found at run time, never at compile time.

## 1.x: the execution engine :id=line-1

Done: the eight policies, sync, async and Reactor ([policies](policies/README.md)); their semantics pinned by tests
(what an attempt is, what is retried, a timeout per attempt or around the retry, what is cancelled, what a breaker
records); bundles and `@PolicyOrder` (1.3.0); time budgets, the manifest, deadlines and the tasks marked done below
(1.4.0). *Done for 1.4.0* means merged on `main` and shipped in 1.4.0, planned for 1 January 2027; until that
release is on Maven Central, it is only in snapshots.

What is left for 1.x, compatible with it. The tasks of the sections below also ship here first, as opt-ins: the
*Ships* column of 2.0 and the introduction of 2.x say when.

| ID | Task | Done when |
|---|---|---|
| R1-TEST-1 | **Done for 1.4.0** (#284). The docs say what the tests prove: cancelling an async call reaches the delegate (`design.md`), the timeout's layer number and the timeout around the whole retry (`policies/timeout.md`) | The pages match the tests, in every language |
| R1-TEST-2 | **Done for 1.4.0** (#282). One test runs the same failing operation with the breaker inside and outside the retry | It records three failures inside, one outside |
| R2-METRICS-1 | **Done for 1.4.0** (#282). The acceptance test in both metrics modules: an operation fails twice and succeeds on the third attempt | One logical call, three attempts and a success can be read from the metrics |
| R2-METRICS-2 | **Done for 1.4.0** (#298). Attempts are a metric of their own, added beside the existing metrics: the duration of each attempt with its number, apart from the logical call, as Polly reports them (OpenTelemetry has no convention for this beyond HTTP's `http.request.resend_count`). Sync retries generated before this task report no attempts. Async, Mono/Flux and Pipeline do. Done for the retry's attempts; the hedge's attempts are left for 1.5 ([design](design.md#attempt-metrics)) | The acceptance test reads three attempts without a formula; no metric changes |
| R2-METRICS-3 | **Done for 1.4.0** (#283). The metrics contract lists every transition and every reason a retry or a hedge gives up | `contract/metrics.txt` has them |
| R2-POLICY-1 | **Done for 1.4.0** (#294). A timeout per attempt and a bound on the whole operation on one method: `@Timeout(value, total)`, built on the [deadlines](guides/deadlines.md). Inside the deadline a timeout waits the smaller of its value and the time left, and the retry starts a further attempt while time is left once its delay has passed, even less than a whole attempt needs: the deadline then cuts that attempt. A rule that starts no attempt unless it can finish in time is not 1.4.0's; it is proposed under R3-ADAPT-1. `@Retry(maxDuration = …)` still bounds the operation without cutting an attempt it has started ([timeout](policies/timeout.md#total)). Not on `Mono` and `Flux` ([R4C-ASY-005](errors.md#r4c-asy-005)) | Tests with a `ManualClock`, and the time budget's worst case knows it |
| R2-POLICY-2 | **Done for 1.4.0** (#292). `Pipeline` takes an order, like `@PolicyOrder` | `Pipeline` and generated code behave the same in every order |
| R2-COMPILER-1 | **Done for 1.4.0** (#285). Every compile error says how to fix it, or links to its section of the error reference | A test checks every code |
| R2-COMPILER-2 | **Notes.** The processor reports a finding the project did not ask to enforce as a note, not as an error; today it reports only errors. An option, named in its pull request, turns notes into errors | A test shows a note that leaves the build passing, and the option making it fail |
| R2-CONTRACT-1 | **The contract.** `@ResilienceContract(maxLatency, maxAttempts, maxConcurrency, sideEffects)` states what a method expects of its policies, with the units and exclusions of [what a contract counts](#contract-semantics). It is checked at compile time with the values the processor knows (as written, and the built-in defaults), and again when an instance is created with its effective configuration, as time budgets are ([R4C-REG-010](errors.md#r4c-reg-010)): settings that govern failure handling are often never checked until a failure runs them (PCheck). `@TimeBudget` stays as its short form for `maxLatency`. **`maxLatency`** bounds the caller's wait, not the work that goes on after a timeout cancels it. **`maxAttempts`** counts the attempts the method's own retry or hedge can start; retries in a client library, a proxy or the service behind are not seen, and counting them needs evidence the plan does not have, such as a declaration from the team or traces. **`maxConcurrency`** counts the attempts in flight in one instance, not in the fleet: N replicas admit up to N times the limit. A clause that cannot be proved fails, and breaking one fails the build or the creation of the instance: the team asked for it | The [worked cases](#contract-cases) are tests, among them: three attempts with a 500 ms deadline break `maxAttempts = 2` through an early failure, though the time fits; a bulkhead outside a hedge breaks `maxConcurrency`; a named `config` that raises the attempts fails when the instance is created |
| R2-CONTRACT-2 | **Side effects.** `sideEffects` is `NONE`, `IDEMPOTENT`, `NON_IDEMPOTENT` or, by default, `UNKNOWN`, like protobuf's `idempotency_level`. A retry or a hedge on a `NON_IDEMPOTENT` method fails the build; a retry on a method whose contract leaves it `UNKNOWN` gets a note (R2-COMPILER-2). A hedge already declares its method idempotent | A hedge on a `NON_IDEMPOTENT` method fails; a retry on an `UNKNOWN` one passes with a note |
| R2-CONTRACT-3 | **Contracts on a `Pipeline`**, with the semantics of R2-CONTRACT-1. A `Pipeline` is built at run time and never seen by the processor, so its clauses can only be checked when it is built; this is a task of its own, and until it is done a `Pipeline` has no contract | A `Pipeline` and the generated code with the same layers give the same result on every [worked case](#contract-cases) |

## 2.0: the plan as the product :id=line-2

The plan stops being an opt-in JSON file and becomes the contract between the code, the build and the telemetry. There
are two plans: the one the compiler writes, with what the annotations say, and the one an instance has once its
configuration is resolved, which only exists at run time.

| ID | Task | Ships | Done when |
|---|---|---|---|
| R2-PLAN-1 | **The compiled plan**, written for every protected type: the effective order, the values as written, the worst case, the contract and the margin of each clause, each policy's key (its kind and its registry key), and whether configuration can still change each policy (a named `config`, configuration keys). No defaults: a default that changes would rewrite every plan on an upgrade ([design](design.md#manifest)); the plan names its ruleset instead, so its computed values can be reproduced ([three kinds of values](#plan-values)). Its format is documented so that queueing models and simulators, which study what the plan does not, can read it | 1.x opt-in, 2.0 default | The plan's format is documented and checked by a contract test |
| R2-PLAN-2 | **A plan check** for any build: a `testkit` assertion compares a project's plans with a committed baseline and names each change ("`search`: worst case 3.6s → 7.2s"). A project can also run it in CI on the resolved plans of a deployment's configuration (R2-PLAN-3), so that a change to those properties is reviewed like a change to the code: configuration changes cause failures that tests with the default configuration miss (ctest). It sees only the configurations CI gives it; the check when an instance is created covers the rest. It never lists a class path: its inputs are explicit, and incomplete input fails ([what a plan check proves](#plan-semantics)) | 1.x opt-in, on the current manifest | A policy change in the code, or in a deployment configuration that CI checks, fails the check until the baseline is updated in the same pull request |
| R2-PLAN-3 | **The resolved plan**: the values an instance has once created, from its snapshot, readable from the registry and the endpoints, next to the compiled plan | 1.x opt-in | A test shows a configured value that differs from the annotation in both plans |
| R2-METRICS-4 | Every metric's `name` tag is a registry key found in the plan, joined by kind and key. The join is one to many: a key shared by `name` leads to every method that uses it ([three identities](#telemetry-identity)) | 1.x | A test joins the metrics of a running example to its plan, including two methods that share one retry |

What 2.0 breaks, the only change incompatible with 1.x:

- The manifest becomes the compiled plan: written by default, still JSON, with a new `format`. `-Ar4c.manifest=false`
  still turns it off, and the migration guide lists what changes between formats 1 and 2.

What 2.0 keeps, by decision:

- Code generated by a 1.x processor runs on a 2.x runtime. This keeps, for the whole 2.x line, the members of
  `dev.resilience4cata.generated` and the configuration builders that generated code calls. Classes generated before
  1.4.0 report no call counts, sync retries generated before R2-METRICS-2 no attempts (async, Mono/Flux and Pipeline
  ones do), and a library with no plan is left out of the analysis of 2.x.
- Metric names and tags. New metrics, such as attempts, are added in 1.x; 2.0 removes none, so dashboards and alerts
  keep working.
- Everything else [compatibility](reference/compatibility.md) lists: the annotations, the configuration keys, the Java
  API, the error codes, the endpoints' JSON, the integrations' properties, and Java 21 as the minimum.

### When 2.0 starts :id=gate-2

The owner reviews the state of the plan about six months after 1.4.0 (mid-2027). That is a review, not a release
date: 2.0.0 is published when its gates are met, and never because a date has come. Three steps have their own
prerequisites:

| Step | What it allows | Prerequisites |
|---|---|---|
| Preview work in 1.x | New fields of the manifest, `@Experimental` APIs, opt-in checks | The semantics on this page, and the task's design approved in its pull request |
| Changing the default, on a 2.0 branch | Writing the plan by default, format 2 | Every technical gate below |
| Releasing 2.0.0 | Publishing the major | The technical gates, and the plan check's adoption or a recorded decision of the owner ([below](#gate-2-decision)) |

**Technical gates.** All must pass:

- **Format migration.** A plan check reads formats 1 and 2, a test compares a baseline committed in 1.x with a 2.0
  build, and the migration guide lists every field that changes ([plan format](#plan-format)).
- **The opt-in was used.** The plan's fields have shipped in a released 1.x minor and left the preview.
- **Reproducible checks.** The [worked cases](#plan-cases) of the plan check pass: a clean and an incremental build
  write the same bytes, on javac and on ECJ.
- **No regression with features off.** With the plan written by default, the generated code and the allocation gate
  are unchanged, and the JMH numbers of the policies, with one and four threads, are measured before and after on ARM
  and on x86 (the x86 comparison still open in [plan-1.0](plan-1.0.md#after-10)). Tests of failures and cancellations
  under an open-loop load, on both machines, behave as before. These are evidence of quality, not targets: no
  multiplier against another library is a gate.

**Adoption.** One signal is required, the others inform the review:

- *Required:* at least three projects outside this repository use the plan check (R2-PLAN-2), seen in public code or
  reported by their team with permission to count them. A private pilot may stay anonymous ("a payments team"),
  only with its consent.
- *Informative:* organisations that run resilience4cata in a pilot or in production; people other than the owner who
  open issues or discussions, counted by author, not by issue, with bots and automated issues left out; a second
  person with merge or release rights; a reported bug or incident that the plan or its analysis would have caught, in
  one of the classes the studies below count (a missing or misused timeout, an uncapped retry, a retry of an
  operation that is not safe to repeat, settings that contradict each other, a fallback that fails with what it
  protects).

#### The decision :id=gate-2-decision

The decision is written in a GitHub issue opened for the review, with the evidence seen for
each gate and signal. Without the technical gates, 2.0 does not start. With them and without the required adoption,
the owner decides: release, with the reasons written in that issue, or defer, with the plan staying opt-in in 1.x and
the next review set there. 1.x keeps getting compatible features in the meantime; its [support](reference/support.md)
is unchanged.

### In what order :id=delivery-order

Each step needs the ones before it. Work outside this path ships in compatible minors when its own evidence justifies
it.

| Step | Tasks | Needs |
|---|---|---|
| 1. Finish 1.4.0 | The tasks marked done in [1.x](#line-1) | — |
| 2. Semantics and notes | [Contracts](#contract-semantics), [plan checks](#plan-semantics) and [telemetry](#telemetry-semantics), written; notes, R2-COMPILER-2 | 1 |
| 3. Opt-in contract and compiled plan | R2-CONTRACT-1, R2-CONTRACT-2 (its notes need R2-COMPILER-2), R2-PLAN-1 | 2 |
| 4. A baseline check in CI | R2-PLAN-2 on compiled plans | R2-PLAN-1 |
| 5. Deployment checks | R2-PLAN-3, R2-PLAN-2 on resolved plans, R2-METRICS-4 | 4 |
| 6. Observed conformance | R3-ANALYSIS-4, R3-TRACE-2, with their [prerequisites](#telemetry-conformance) | 5 |
| 7. The plan by default | 2.0, format 2 | The [gates](#gate-2) |

Adaptation and replay (R3-ADAPT-1 to R3-ADAPT-4), derived values (R3-DERIVE-1) and simulation (R3-SIM-1) come after
step 4 in 2.x minors, each when its own evidence justifies it, and never hold back 2.0. Contracts on a `Pipeline`
(R2-CONTRACT-3) follow step 3.

## 2.x: reasoning about the system :id=line-3

The compiler explains consequences, not only errors. This work evolves in 2.x minor versions, compatible with 2.0;
the IDs keep their `R3` prefix, and a 3.0 is made only if one of these tasks needs a break, listed here before its work
starts. The checks are listed in the order of their evidence; each ships first as an opt-in note in 1.x or 2.x. When a
method has a contract, a check measures against its clause and a breach fails the build; without one, the check is a
note.

| ID | Task | Evidence | Done when |
|---|---|---|---|
| R3-ANALYSIS-2 | **Load.** The plan says how many calls the service behind a method can receive for one logical call from the method's own policies: the attempts of its retry or of its hedge (never both on one method), counted as `maxAttempts` counts them. Retries in a client library, a proxy or the service are not in the count | Retries at several layers multiply: the SRE book and AWS show 64× and 243×. In the metastable incidents studied, the retry policy is the most common effect that keeps a failure going; a policy of at most two retries amplifies the work at most three times, and one with no cap leaves the system no stable region (Huang et al.) | Known cases give known numbers in the plan's tests, including an early failure that a deadline does not cut |
| R3-ANALYSIS-5 | **Budgets.** A retry or a hedge without a load budget is reported, ahead of a missing jitter: backoff spreads retries but does not bound their load | Retry bugs split about evenly between whether, when and how to retry; missing caps and delays are a third of them, and most of what WASABI's checkers find (Stoica et al.). Backoff stopped most of the vicious cycles reproduced, but not once its cap is reached (Qian et al.), and does not reduce load when clients are many and independent (Brooker); gRPC throttles retries with tokens | A retry with no budget gets a note; one with a budget does not |
| R3-ANALYSIS-1 | **Time.** Every remote call has a timeout; a timeout per attempt fits inside the bound of the whole operation; when an outer bound cuts what the inner policies could take, the build says so, with the sum and the cut. Settings that must agree are a catalogue, each with an ID, a test and an error code: a breaker's window at least twice the attempt timeout, as .NET's standard HTTP resilience handler checks; a hedge delay shorter than the attempt timeout; a bulkhead's or a rate limiter's wait shorter than the timeout around it; a breaker's slow-call threshold no longer than the timeout | 78% of the timeout bugs studied in cloud systems are missing or misused timeouts (Dai et al.). Dependencies between settings are common and seldom documented (cDep); 48% of the partial failures studied leave a function stuck (Lou et al.) | The example above reports 700 ms possible and a cut at 500 ms, and each rule of the catalogue has a failing example |
| R3-ANALYSIS-3 | **Semantics.** The plan says what each policy observes given its place: a breaker that records each attempt or the whole operation, a fallback that hides a rejection. A fallback that calls the same dependency as the method it protects is reported when its target is declared, since the processor cannot read method bodies | Most catastrophic failures come from mishandled non-fatal errors (Yuan et al.); fallbacks to the same server and misconfigured timeouts on nested calls are among the bugs that service-level fault injection reproduces (Filibuster) | The values change with `@PolicyOrder` |
| R3-ANALYSIS-4 | **Across methods, at run time.** With the deadlines of 1.4.0, a protected call made inside another one is seen when it happens: the in-process context carries the outer call, so its depth and the attempts it multiplies are reported as a metric, and each attempt can be counted against the original call. Its prerequisites are listed in [per-call conformance](#telemetry-conformance): the context must reach the nested call, sync, async and Reactor, and counting is an opt-in with a measured cost. It sees calls within one process; the plan files alone give no topology across services, but the plan can be exported as a call graph for tools that see the network and the mesh | Retries layered across services are the costliest case above; the processor cannot see which method calls which | An example with two protected types reports a nested retry at run time, with the attempts of one original call |
| R3-DERIVE-1 | **Derived values.** With a contract, a value left unwritten that follows from it by arithmetic is derived and printed in the plan as if written: under `maxLatency = "300ms"`, two attempts with one wait of 50 ms give a `@Timeout` with no value (300 − 50) / 2 = 125 ms each. A derived timeout comes with a note that it must stay above the service's measured tail latency: more attempts under the same `maxLatency` shorten it, and a short timeout starts the amplification sooner (Huang et al.). A value that needs data, such as a hedge delay from the latency or attempts from an availability target, is not derived | Good timeouts come from measured percentiles, such as the service's p99.9 (Brooker), which a compiler does not see; arithmetic it can do | The plan shows a derived value with its note, and a change to the contract changes it |
| R3-ADAPT-1 | **Adaptation within the contract.** At run time a policy moves only inside what the plan allows: it skips an attempt that cannot finish before the deadline (stricter than 1.4.0's deadline, which starts an attempt while any time is left, R2-POLICY-1), stops retrying when its budget is spent, and an adaptive limit moves between its `minLimit` and its ceiling, the contract's `maxConcurrency` or, without one, its own `maxLimit`, with the algorithms it already has (Gradient2, with its exponential average, and AIMD). Each decision is an event and a metric. A limit bounds one instance: many instances at their limits can still overload the service behind, which only admission control at that service bounds (Breakwater), and limits driven by latency are not promised to be fair between instances (Arun et al.) | gRPC bounds all attempts by the call deadline; gRPC, Finagle and the AWS SDKs throttle retries with tokens. AWS does not recommend its adaptive retry mode as a general default, and breakers can oscillate (Brooker) | Tests with a `ManualClock`: an adaptive limit never exceeds its ceiling, and a skipped attempt is not counted as a call |
| R3-ADAPT-2 | **Shadow mode.** An adaptive limit computes its limit and reports it without enforcing it: "would have lowered the limit to 60" is an event and a metric, while the calls keep the active policy. A shadow limit never sees the effect of its own decisions, so it shows when and in which direction the controller would act, not the limit it would settle at | A team sees what a controller would do before it rejects a call; decisions evaluated without their feedback can differ widely from the same decisions deployed (Lécuyer et al.) | A test shows the shadow limit falling under load while no call is rejected |
| R3-ADAPT-3 | **Replay.** `testkit` plays a limit algorithm over a recorded series of window observations (average and minimum latency, throughput, calls in flight, drops), with a `ManualClock`, and lists each decision and whether it stayed within the contract. Replaying the recorded algorithm checks that it is deterministic. Comparing another one is valid only up to the first window where its decision differs from the recorded one, since a different decision would have changed the observations that follow; the replay names that window. Recording takes one event per window, opt-in. What a change would do to latency, and the decisions after that window, still need a controlled test | Trace-driven evaluation assumes the algorithm does not change the trace, and is biased when it does (CausalSim); schemes that looked better in simulation did not beat a simple baseline when deployed (Puffer) | A replay of the recorded algorithm reproduces its decisions one by one; a replay of another one names the first window where they diverge |
| R3-ADAPT-4 | **Algorithms of a team's own.** A public interface for limit algorithms (`ResilienceAlgorithm`; the name is decided in its pull request), `@Experimental`, called once per window and never on a call. The library still clamps its result between `minLimit` and the ceiling, and keeps the last good limit when the algorithm throws or misses its window, so a team can try a PID or another controller without the library promising it | Netflix's concurrency-limits exposes its algorithms through a `Limit` interface; learned controllers cannot be fully vetted offline, so their limits are enforced at run time (SOL) | An algorithm written in a test runs in shadow mode and in a replay, a result above the ceiling is clamped, and one that throws keeps the last good limit |
| R3-SIM-1 | **Worst case, played.** `testkit` runs the generated code of a type against a failing implementation the test writes, with a `ManualClock`, and lists the timeline: each attempt, wait and cut. It builds a witness for each worst case, the longest wait and the most attempts, from the [model](#replay-model) of outcomes and waits, as service-level fault injection does (Filibuster), and can search that finite model within stated limits, reporting a run as complete, truncated or a counterexample ([what a replay proves](#replay-semantics)). A witness shows a value is reached; only the arithmetic bound covers every execution. It does not simulate load or outages, which depend on traffic the plan does not have | Metastable failures depend on load, the number of clients and cycles between services, and happen with no bug in the code (Isaacs et al.) | For the example above, two separate witnesses: 500 ms with two attempts, and three attempts; no played execution exceeds the arithmetic bound; a search that reaches its limit reports itself truncated |
| R3-TRACE-1 | **Traceability.** For one operation of `examples`: the declared policy, what the compiler checked, the plan, the generated code, the test and the metrics, joined by its registry key | — | One test crosses the six steps |
| R3-TRACE-2 | **Conformance.** A `testkit` assertion that observed attempts and latency stay within what the plan allows; in production, the same comparison over metrics and traces finds amplification that no budget bounds. Metrics give totals, which cannot prove a maximum or a percentile; a bound per original call needs its attempts correlated, as in R3-ANALYSIS-4, and only a test or a complete trace can show it ([per-call conformance](#telemetry-conformance)) | What callers observe can differ from what health checks report (gray failure) | A bound exceeded fails the test with the plan's numbers and the first step that left the plan; a test that saw only some calls says how many |

What 3.0 would break: nothing planned. The work above ships in 2.x minor versions, and 3.0 is made only if one of them
needs a break.

## Out of scope :id=out-of-scope

- Dashboards and alerts.
- Changing configuration at run time ([not planned](roadmap.md#not-planned)).
- Proxies, agents, bytecode weaving or reflection.
- Reading method bodies or building a call graph at compile time.
- Simulating load or outages: chaos and load-testing tools do that with real traffic.
- Policies synthesized from objectives, such as an availability target: when failures are correlated, retries add load
  and no availability, and good values need the latency, error rate and capacity of the service behind. A team's own
  numbers go in [bundles](guides/bundles.md).
- Adaptation that adds work or tunes itself toward an objective, such as the estimated chance that an attempt succeeds.
- Choosing a set of policies at run time: the layers are compiled, and configuration changes only their values.
- Built-in PID or model-predictive controllers. Feedback control of a concurrency limit is published (Diao et al.,
  Hellerstein et al.), but each design relies on a model identified for one system, and its guarantees hold near that
  model; the library has none, which is why overload controllers such as SEDA's chose AIMD (Welsh and Culler). A team
  can plug in its own (R3-ADAPT-4).
- A constraint solver: the contract's clauses are checked with arithmetic.
- Queueing models, Monte Carlo and simulation of a system. They are the tool for metastable failures (Isaacs et al.),
  but their results depend on rates and distributions the library does not have. The plan's documented format is their
  input (R2-PLAN-1); R3-SIM-1 enumerates the worst case of one call.

## Sources :id=sources

Industry:

- Google, *Site Reliability Engineering*, "Addressing Cascading Failures":
  https://sre.google/sre-book/addressing-cascading-failures/
- M. Brooker, "Timeouts, retries and backoff with jitter", Amazon Builders' Library:
  https://builder.aws.com/content/3EumjoZascWd1oZiEgL8ORlv3qE/timeouts-retries-and-backoff-with-jitter
- M. Brooker, "Fixing retries with token buckets and circuit breakers" and "What is backoff for?":
  https://brooker.co.za/blog/2022/02/28/retries.html and https://brooker.co.za/blog/2022/08/11/backoff.html
- gRPC A6, client retries and retry throttling: https://github.com/grpc/proposal/blob/master/A6-client-retries.md
- Polly telemetry, and .NET's HTTP resilience handler: https://www.pollydocs.org/advanced/telemetry.html
  and https://learn.microsoft.com/en-us/dotnet/core/resilience/http-resilience
- The checks of .NET's standard HTTP resilience handler, in its source:
  https://source.dot.net/Microsoft.Extensions.Http.Resilience/Resilience/Internal/Validators/HttpStandardResilienceOptionsCustomValidator.cs.html
- protobuf, `MethodOptions.idempotency_level`:
  https://protobuf.dev/reference/java/api-docs/com/google/protobuf/DescriptorProtos.MethodOptions.IdempotencyLevel.html
- Retry modes of the AWS SDKs, and when adaptive mode is not recommended:
  https://docs.aws.amazon.com/sdkref/latest/guide/feature-retry-behavior.html and
  https://docs.aws.amazon.com/general/latest/gr/api-retries.html
- Netflix concurrency-limits, Gradient2, AIMD and the `Limit` interface: https://github.com/Netflix/concurrency-limits
- Finagle, retry budgets and timeouts: https://twitter.github.io/finagle/guide/Clients.html
- OpenTelemetry HTTP semantic conventions (`http.request.resend_count`):
  https://opentelemetry.io/docs/specs/semconv/http/http-spans/

Research:

- L. Huang et al., "Metastable Failures in the Wild", OSDI 2022:
  https://www.usenix.org/conference/osdi22/presentation/huang-lexiang
- R. Isaacs, P. Alvaro et al., "Analyzing Metastable Failures", HotOS 2025:
  https://doi.org/10.1145/3713082.3730380
- B. Stoica et al., "If At First You Don't Succeed, Try, Try, Again…?" (WASABI), SOSP 2024: https://doi.org/10.1145/3694715.3695971 and
  https://github.com/bastoica/wasabi
- Y. Qian, W. Fan, L. Tan, Y. Zhang, "Vicious Cycles in Distributed Software Systems", ASE 2023:
  https://www.cs.purdue.edu/homes/lintan/publications/vc-ase23.pdf
- T. Dai, J. He, X. Gu, S. Lu, "Understanding Real-World Timeout Problems in Cloud Server Systems", IC2E 2018:
  https://tingdai.github.io/files/understanding_IC2E18.pdf
- J. He, T. Dai, X. Gu, TFix+, timeout bugs fixed by drill-down analysis: https://arxiv.org/abs/2110.04101
- C. Lou, P. Huang, S. Smith, "Understanding, Detecting and Localizing Partial Failures in Large System Software",
  NSDI 2020: https://www.usenix.org/conference/nsdi20/presentation/lou
- P. Huang et al., "Gray Failure: The Achilles' Heel of Cloud-Scale Systems", HotOS 2017:
  https://doi.org/10.1145/3102980.3103005
- D. Yuan et al., "Simple Testing Can Prevent Most Critical Failures", OSDI 2014:
  https://www.usenix.org/conference/osdi14/technical-sessions/presentation/yuan
- T. Xu et al., "Early Detection of Configuration Errors to Reduce Failure Damage" (PCheck), OSDI 2016:
  https://www.usenix.org/conference/osdi16/technical-sessions/presentation/xu
- X. Sun et al., "Testing Configuration Changes in Context to Prevent Production Failures" (ctest), OSDI 2020:
  https://www.usenix.org/conference/osdi20/presentation/sun
- Q. Chen et al., "Understanding and Discovering Software Configuration Dependencies in Cloud and Datacenter Systems"
  (cDep), ESEC/FSE 2020: https://tianyin.github.io/pub/cdep.pdf
- C. S. Meiklejohn et al., "Service-Level Fault Injection Testing" (Filibuster), SoCC 2021:
  https://doi.org/10.1145/3472883.3487005
- I. Cho et al., "Overload Control for µs-scale RPCs with Breakwater", OSDI 2020:
  https://www.usenix.org/conference/osdi20/presentation/cho
- V. Arun, M. Alizadeh, H. Balakrishnan, "Starvation in End-to-End Congestion Control", SIGCOMM 2022:
  https://people.csail.mit.edu/venkatar/cc-starvation.pdf
- M. Welsh, D. Culler, "Adaptive Overload Control for Busy Internet Servers", USITS 2003:
  https://www.usenix.org/legacy/event/usits03/tech/full_papers/welsh/welsh_html/usits.html
- Y. Diao et al., "Using MIMO Feedback Control to Enforce Policies for Interrelated Metrics With Application to the
  Apache Web Server", NOMS 2002: https://cs.uwaterloo.ca/~brecht/servers/readings-new/noms2002_MIMO.pdf
- J. L. Hellerstein, Y. Diao, S. Parekh, D. M. Tilbury, *Feedback Control of Computing Systems*, Wiley-IEEE Press, 2004.
- M. Lécuyer et al., "Harvesting Randomness to Optimize Distributed Systems", HotNets 2017:
  https://sidsen.azurewebsites.net/papers/harvest-hotnets17.pdf
- A. Alomar et al., "CausalSim: A Causal Framework for Unbiased Trace-Driven Simulation", NSDI 2023:
  https://www.usenix.org/conference/nsdi23/presentation/alomar
- F. Y. Yan et al., "Learning in situ: a randomized experiment in video streaming" (Puffer), NSDI 2020:
  https://www.usenix.org/conference/nsdi20/presentation/yan
- Y. Wang et al., "SOL: Safe On-Node Learning in Cloud Platforms", ASPLOS 2022: https://arxiv.org/abs/2201.10477
