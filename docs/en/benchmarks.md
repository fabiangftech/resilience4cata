# Benchmarks

> Measured results only. Every number here comes from a run in this repository; anything else is a hypothesis and belongs in the research documents.

## Retry, single thread (2026-10-23)

`./gradlew :benchmark:jmh -Pjmh="RetryBenchmark -prof gc"` — source: `benchmark/src/main/java/dev/resilience4cata/benchmark/RetryBenchmark.java`.

**Setup:** JMH 1.37, JDK 21.0.10, Apple M1 laptop, 3 forks × 5 × 1 s warmup × 5 × 1 s measurement, `-Xms1g -Xmx1g`. Both libraries: 3 attempts, zero delay, no jitter, every exception retried, no event listeners. The failure is a preallocated, stackless exception, so neither library pays for creating it.

| Scenario | Baseline (no library) | resilience4cata 0.1.0-SNAPSHOT | Resilience4j 2.4.0 |
|---|---:|---:|---:|
| First attempt succeeds | 1.14 ± 0.13 ns | **1.55 ± 0.08 ns**, 0 B/op | 12.61 ± 0.10 ns, 0 B/op |
| Fails once, then succeeds | 3.03 ± 1.43 ns | **7.50 ± 0.75 ns**, 0 B/op | 411.6 ± 15.1 ns, 16 B/op |
| Same, Resilience4j without its `Thread.sleep(0)` | — | — | 38.8 ± 3.6 ns, 16 B/op |

**Overhead over the baseline:**
- Success path: about **0.4 ns** for resilience4cata vs **11.5 ns** for Resilience4j.
- One retry: about **4.5 ns** vs **36 ns** for Resilience4j's retry machinery alone, or **409 ns** as Resilience4j behaves by default.

**Reading these numbers:**
- Resilience4j 2.4.0 calls `Thread.sleep` between attempts even when the delay is zero (verified in its bytecode). That accounts for most of the 411 ns. The `NoSleep` variant removes it with Resilience4j's own `RetryImpl.setSleepFunction`, to isolate the cost of the rest.
- This is a best case for Resilience4j: one decorated supplier, so the JIT sees a single type at every call site and escape analysis removes its per-call objects on the success path. Real applications decorate many methods. The research predicts larger differences with a polluted JIT profile ([03 §7.4](research/03-performance-internals.md)); that scenario is not measured yet.
- Single thread only. Retry has no shared mutable state, so contention is not expected to matter for it; it will for the circuit breaker and rate limiter.
- One laptop, one JDK. Pending: JDK 25, x86-64, polluted profile.

## Retry, four services (2026-10-23)

`./gradlew :benchmark:jmh -Pjmh="MultiTypeRetryBenchmark -prof gc"` — source: `benchmark/src/main/java/dev/resilience4cata/benchmark/MultiTypeRetryBenchmark.java`.

Same setup and settings as above, but with four unrelated services (own interface, own implementation class), each called from its own call site, as in a real application. **One operation calls the four services**; the "per call" columns divide by four.

| Scenario | Baseline | resilience4cata | Resilience4j 2.4.0 | Resilience4j, no `Thread.sleep(0)` |
|---|---:|---:|---:|---:|
| First attempt succeeds, per op | 1.87 ± 0.03 ns | **4.39 ± 0.11 ns**, 0 B | 87.1 ± 4.0 ns, 320 B | — |
| ↳ overhead per call | — | **0.6 ns**, 0 B | 21.3 ns, 80 B | — |
| Fails once, then succeeds, per op | 3.57 ± 0.09 ns | **41.1 ± 0.9 ns**, 0 B | 2794 ± 128 ns, 64 B | 1094 ± 13 ns, 64 B |
| ↳ overhead per call | — | **9.4 ns**, 0 B | 698 ns, 16 B | 273 ns, 16 B |

**What changed compared with the single-service run:**
- **Resilience4j starts allocating on the success path: 80 B per call**, where the single-service run showed 0 B. All four decorated suppliers go through the same `supplier.get()` call site inside `Retry.decorateSupplier`. The JIT can no longer inline across it, so escape analysis stops removing Resilience4j's per-call objects. This is the effect predicted in [03 §7.4](research/03-performance-internals.md), now measured.
- **resilience4cata stays at 0 B** and its success-path overhead barely moves (0.4 → 0.6 ns per call): each generated class has its own call site, with a single receiver type.
- Its retry path goes from 4.5 to 9.4 ns per call. Resilience4j's goes from 36 to 273 ns per call without the sleep: a failure that crosses frames the JIT could not inline is much more expensive to unwind.

Still pending: JDK 25, x86-64, more than one thread.

## Circuit breaker, 1 and 4 threads (2026-10-23)

`./gradlew :benchmark:jmh -Pjmh="CircuitBreakerBenchmark -t 4 -prof gc"` — source: `benchmark/src/main/java/dev/resilience4cata/benchmark/CircuitBreakerBenchmark.java`.

Same machine and JMH settings as above. Both libraries: count-based window of 100 calls, evaluated after 100 calls, opening at 50% failures, no event listeners. All threads share **one** breaker. Resilience4j is measured with both window strategies: `SYNCHRONIZED` (its default) and `LOCK_FREE`. In the mixed scenario one call in ten fails, so the breaker stays closed while its window records failures. Difference in defaults: Resilience4j always times calls for slow-call detection; resilience4cata does not unless `slowCallDuration` is set.

| Scenario | Threads | Baseline | resilience4cata | R4j `SYNCHRONIZED` | R4j `LOCK_FREE` |
|---|---:|---:|---:|---:|---:|
| Every call succeeds | 1 | 1.10 ns | **2.03 ± 0.03 ns**, 0 B | 66.4 ± 1.7 ns, 16 B | 124 ± 16 ns, 224 B |
| One in ten fails | 1 | 1.91 ns | **11.4 ± 0.3 ns**, 0 B | 95.0 ± 4.6 ns, 7 B | 135 ± 7 ns, 243 B |
| Every call succeeds | 4 | 1.44 ns | **3.16 ± 0.08 ns**, 0 B | 477 ± 41 ns, 1 B | 1074 ± 96 ns, 776 B |
| One in ten fails | 4 | 2.82 ns | **202 ± 21 ns**, 0 B | 601 ± 13 ns, 1 B | 1103 ± 64 ns, 768 B |

(Times per call; B is bytes allocated per call.)

**Overhead over the baseline:** about **0.9 ns** per successful call on one thread (Resilience4j: 65 ns) and **1.7 ns** with four threads sharing the breaker (Resilience4j: 476 ns).

**How the success path got there.** The first working version cost 9.5 ns on one thread and 244 ns with four threads. Each step was measured:

| Change | 1 thread, success | 4 threads, success | 4 threads, mixed |
|---|---:|---:|---:|
| First version: atomic counters in separate objects, acquire reads | 9.5 ns | 244 ns | 500 ns |
| Skip writes when the window holds only fast successes | 9.5 ns | 10.2 ns | 259 ns |
| Opaque instead of acquire reads (safe: everything reached is `final`) | 5.7 ns | — | — |
| Counters as fields of the window, no pointer hops | 4.9 ns | — | — |
| `quiet` field: one read per call while healthy | 2.0 ns | 3.1 ns | 317–351 ns ⚠ |
| Write `quiet` only when it changes; cursor in its own object; no `completed` counter while closed | 2.0 ns | 3.2 ns | 202–230 ns |

- **Under contention, shared writes dominate, not locks.** Writing a cache line that other cores read costs more than a lock-free design saves. The biggest win came from not writing at all when nothing changes.
- **On ARM, acquire reads are not free.** Each one became an `ldar`; five per call cost about 4 ns.
- **Every change was checked in all four scenarios.** Two of them made the mixed four-thread case worse before they were fixed (⚠ row): co-locating the cursor with the counters, and rewriting `quiet` on every failure, both put per-call writes on a line that every call reads.
- **The mixed case with four threads remains the bottleneck** (about 200 ns): every call advances one shared cursor so that the window keeps exactly the last 100 calls. Relaxing that semantics (for example striped windows) could remove it; that is a design decision, not done.
- Resilience4j's `LOCK_FREE` strategy is slower than its default in every scenario here and allocates 200–800 B per call.
- One laptop (Apple M1: 4 performance + 4 efficiency cores), JDK 21. Pending: JDK 25, x86-64, 8+ threads.

## Circuit breaker, time-based window (2026-10-23)

Same benchmark class (`*Time*` methods): a 10-second window, evaluated after 100 calls, 50% threshold; Resilience4j `TIME_BASED` with its default `SYNCHRONIZED` strategy.

| Scenario | Threads | resilience4cata | Resilience4j 2.4.0 |
|---|---:|---:|---:|
| Every call succeeds | 1 | **46.6 ± 0.3 ns**, 0 B | 111.4 ± 0.5 ns, 0 B |
| One in ten fails | 1 | **69 ± 19 ns**, 0 B | 135.3 ± 0.8 ns, 0 B |
| Every call succeeds | 4 | **164 ± 28 ns**, 0 B | 703 ± 52 ns, 41 B |
| One in ten fails | 4 | **191 ± 11 ns**, 0 B | 744 ± 53 ns, 41 B |

**The clock dominates.** A time-based window has to read the clock on every call, and on this machine `System.nanoTime()` alone costs **21 ns on one thread and 163 ns with four threads** (measured separately). On macOS, HotSpot keeps `nanoTime` monotonic across threads with a compare-and-set on one global value, so concurrent callers contend on it; on Linux it is a vDSO call with no shared state. Without the clock, resilience4cata's time window costs roughly 25 ns on one thread and a few nanoseconds with four. Every counter is striped (`LongAdder`) so that successes do not contend; the only allocation is one bucket per second.

Two consequences:
- The count-based window, which reads no clock unless `slowCallDuration` is set, is much cheaper wherever both fit. It is the default.
- A cached, coarse clock (updated by a background thread every millisecond) would remove most of this cost. It is not done: it means a daemon thread per JVM and millisecond resolution.

## Timeout, 1 and 4 threads (2026-10-23)

`./gradlew :benchmark:jmh -Pjmh="TimeoutBenchmark -t 4 -prof gc"` — source: `benchmark/src/main/java/dev/resilience4cata/benchmark/TimeoutBenchmark.java`.

Calls that finish in time (trivial work, 1 s timeout). resilience4cata runs the call on the caller's thread and a shared watchdog would interrupt it if it ran late. Resilience4j's `TimeLimiter` needs a `Future`, so a blocking call has to be handed to another thread: that is how it is used for synchronous code, and what is measured (a fixed pool of 4 platform threads).

| Threads | Baseline | resilience4cata | Resilience4j 2.4.0 (`TimeLimiter` + executor) |
|---:|---:|---:|---:|
| 1 | 1.10 ns | **15.6 ± 0.1 ns**, 0 B | 9 225 ± 1 353 ns, 189 B |
| 4 | 1.44 ns | **20.2 ± 2.4 ns**, 0 B | 19 194 ± 3 763 ns, 160 B |

- About **14.5 ns of overhead per call**, roughly 600× less than handing the call to another thread. No clock read and no shared write per call: each thread writes only its own reusable scope.
- This is more than the other policies cost (retry 0.4 ns, circuit breaker 0.9 ns). Likely candidates, not investigated yet: the `ThreadLocal` lookup for the thread's scopes and the compare-and-set when the call ends.
- The price of not reading the clock is precision: the watchdog ticks every `timeout / 16` of the shortest timeout in use (1 to 50 ms) and interrupts a call between its timeout and about two ticks later, never earlier.

## Bulkhead, 1 and 4 threads (2026-10-23)

`./gradlew :benchmark:jmh -Pjmh="BulkheadBenchmark -t 4 -prof gc"` — source: `benchmark/src/main/java/dev/resilience4cata/benchmark/BulkheadBenchmark.java`.

All threads share one bulkhead. *Free*: a limit of 1000 that is never reached, no waiting. *Waiting*: the same limit with `maxWait = 100ms`, so resilience4cata uses its `Semaphore` mode. *Full*: a limit of 1 held by the setup, so every call is rejected. Resilience4j: `SemaphoreBulkhead`, same limits, stack traces disabled on its rejection exception.

| Scenario | Threads | resilience4cata | Resilience4j 2.4.0 |
|---|---:|---:|---:|
| Free | 1 | **9.3 ± 0.2 ns**, 0 B | 22.9 ± 0.1 ns, 0 B |
| Free | 4 | **324 ± 15 ns**, 0 B | 445 ± 4 ns, 0 B |
| Waiting mode, free | 1 | 23.2 ± 0.3 ns, 0 B | 23.4 ± 1.2 ns, 0 B |
| Waiting mode, free | 4 | 447 ± 6 ns, 0 B | 451 ± 12 ns, 0 B |
| Full (every call rejected) | 1 | **2.4 ± 0.6 ns**, 0 B | 143 ± 11 ns, 464 B |
| Full (every call rejected) | 4 | **3.3 ± 0.4 ns**, 0 B | 267 ± 41 ns, 464 B |

- **Rejections are 60–80× cheaper**: a full bulkhead only reads its counter (no write, so no contention) and throws a preallocated exception. Under overload, which is when a bulkhead matters, that keeps the rejection path from becoming a bottleneck itself.
- **Free slots: 9.3 ns vs 22.9 ns on one thread.** The first version measured 23.2 ns, the same as Resilience4j: it used full-fence (volatile) atomics. Taking a slot only needs *acquire* and freeing it *release* semantics, the same as a lock; on ARM that turns `casal`/`ldaddal` into cheaper instructions and brought it to 9.3 ns (421 → 324 ns with four threads).
- **With four threads, both libraries pay for contention** (300–450 ns): an exact global limit needs one shared counter written twice per call. Splitting the limit across stripes could reduce it, at the price of a limit that is only enforced per stripe; not done.
- The waiting mode uses the JDK's `Semaphore`, as Resilience4j does, so it costs the same.
- The same weaker-ordering change may apply to the timeout's end-of-call compare-and-set and to the circuit breaker's window updates; not measured yet.

## Rate limiter, 1 and 4 threads (2026-10-24)

`./gradlew :benchmark:jmh -Pjmh="RateLimiterBenchmark -t 4 -prof gc"` — source: `benchmark/src/main/java/dev/resilience4cata/benchmark/RateLimiterBenchmark.java`.

All threads share one limiter, and neither library waits for a permit. *Free*: one billion permits per second, never reached, so every call is let through. *Exhausted*: one permit per hour, taken by the setup, so every call is rejected. Resilience4j: its default `AtomicRateLimiter`, same limits, stack traces disabled on its rejection exception. Both libraries read `System.nanoTime()` once per call.

| Scenario | Threads | resilience4cata | Resilience4j 2.4.0 |
|---|---:|---:|---:|
| Free | 1 | **25.3 ± 0.4 ns**, 0 B | 57.5 ± 5.2 ns, 40 B |
| Free | 4 | **131 ± 1 ns**, 0 B | 206 ± 7 ns, 40 B |
| Exhausted (every call rejected) | 1 | **22.9 ± 0.1 ns**, 0 B | 243 ± 12 ns, 560 B |
| Exhausted (every call rejected) | 4 | **164 ± 1 ns**, 0 B | 1763 ± 60 ns, 524 B |

- **Most of resilience4cata's cost is the clock.** `System.nanoTime()` costs 21 ns on one thread and 163 ns with four on this machine (see the time-window section above); the limiter itself adds about 2–4 ns on one thread. A rejection only reads, so with four threads an exhausted limiter costs exactly what the contended clock costs. On Linux, where `nanoTime` has no shared state, these numbers should be much lower; not measured yet.
- **Rejections are 10× cheaper and allocate nothing**; Resilience4j allocates a new `State` per attempt and ~520 B per rejected call.
- **Contention: the first version lost with four threads, 658 ns vs 214 ns.** Every admitted call writes the one shared `tat`, and callers that lost the compare-and-set retried at once, so the cache line bounced between cores. Changing the atomic (strong, weak, acquire) changed nothing; spinning with `onSpinWait` (once or with exponential backoff) and `Thread.yield()` barely helped (565–665 ns and 414 ns). Parking for 1 ns after a lost compare-and-set, as Resilience4j does, brought it to **131 ns** (351 ns vs Resilience4j's 523 ns with eight threads). The cost moves to the caller that lost the race: on Linux a platform thread's shortest park is about 50 µs of timer slack. It only happens when admitted calls arrive faster than the cache line can move between cores, which is far above any rate a limiter is normally configured for.

## Async methods, 1 thread (2026-10-24)

`./gradlew :benchmark:jmh -Pjmh="AsyncBenchmark -prof gc"` — source: `benchmark/src/main/java/dev/resilience4cata/benchmark/AsyncBenchmark.java`.

Success path only: the delegate returns an already completed `CompletableFuture`, and each benchmark returns the stage the caller gets. Resilience4j uses its `decorateCompletionStage` variants with the same settings; its retry and time limiter get a one-thread `ScheduledExecutorService`. *Stack* nests retry, circuit breaker, timeout and bulkhead in the same order in both libraries. The circuit breaker, rate limiter, timeout and stack rows were rerun with 6 forks because the first run was noisy (±137 ns on resilience4cata's breaker).

| Policy | resilience4cata | Resilience4j 2.4.0 |
|---|---:|---:|
| Circuit breaker | **18.8 ± 0.5 ns**, 48 B | 85.8 ± 3.7 ns, 71 B |
| Retry | **19.3 ± 1.6 ns**, 48 B | 28.7 ± 1.4 ns, 48 B |
| Bulkhead | **28.1 ± 0.8 ns**, 48 B | 33.1 ± 9.5 ns, 48 B |
| Rate limiter | **48.0 ± 1.6 ns**, 48 B | 63.6 ± 1.3 ns, 88 B |
| Timeout | **213 ± 19 ns**, 200 B | 3551 ± 1772 ns, 184 B |
| Stack (retry, breaker, timeout, bulkhead) | **344 ± 21 ns**, 362 B | 3600 ± 2205 ns, 352 B |

- **Allocation is about the same as Resilience4j's**: each layer returns a new future (48 B). Async cannot be allocation-free; the sync path is unaffected by this work.
- **The timeout dominates both libraries.** Each call schedules a task on a `ScheduledThreadPoolExecutor` and cancels it when the stage completes: a lock and a heap insert and removal. resilience4cata removes cancelled tasks at once (`setRemoveOnCancelPolicy`). Resilience4j's numbers vary widely between forks (1.8–5.3 µs); not investigated. A timer that does not lock, like the sync watchdog, should bring resilience4cata's 213 ns down; not done yet.
- The rate limiter row includes one `System.nanoTime()` (≈21 ns, see above); the breaker reads no clock unless `slowCallDuration` is set.

## Timer rewrite and async bulkhead wait (2026-10-24)

Same machine and settings. Run after the parallel work on the async timer (`TimeoutTimer`), the sync timeout protocol and the async bulkhead wait was integrated, one benchmark at a time on an idle machine.

**Async timeout.** `*TimeoutPending` returns a future that is still pending, which the benchmark completes right after the call, so the timer's schedule and cancel are measured; `baselinePending` is the same without any library (14.5 ns, 24 B). Resilience4j gets a remove-on-cancel scheduler there. `*Timeout` returns an already completed future: resilience4cata recognises it and skips the timer (it cannot time out).

| Scenario | Threads | resilience4cata | Resilience4j 2.4.0 |
|---|---:|---:|---:|
| Pending stage | 1 | **127 ± 10 ns**, 192 B | 257 ± 11 ns, 234 B |
| Pending stage | 4 | **510 ± 35 ns**, 192 B | 928 ± 60 ns, 234 B |
| Completed stage | 1 | **7.1 ± 0.2 ns**, 24 B (was 213 ns) | 3795 ± 3163 ns, 181 B |
| Completed stage | 4 | **11.2 ± 0.6 ns**, 24 B | 3173 ± 1003 ns, 180 B |

- The lock-free timer halves the cost of a timed async call against Resilience4j's scheduler, even when Resilience4j is given remove-on-cancel. With four threads both pay for shared state: resilience4cata's per-thread-id inbox stripes and the result future's completion.
- Behaviour change: async timeouts are now tick-based like sync ones (never early, at most about two ticks late, tick = shortest async timeout / 16 within 1–50 ms), where the `ScheduledThreadPoolExecutor` was sub-millisecond precise.

**Sync timeout** (`TimeoutBenchmark`), after removing one ThreadLocal lookup per call and using an acquire CAS at the end of the call:

| Threads | Before | After | Resilience4j 2.4.0 |
|---:|---:|---:|---:|
| 1 | 15.6 ns | **13.1 ± 0.1 ns** | 9039 ± 439 ns |
| 4 | 20.2 ns | **15.9 ± 0.7 ns** | 18423 ± 771 ns |

The overhead over the baseline drops from about 14.5 to 12 ns on one thread. A release-only CAS would be cheaper still but allows an early interrupt (see the comment in `TimeoutPolicy.end`), so it is not used.

**Bulkhead, sync path after the async wait queue** (`BulkheadBenchmark`): `exit()` with `maxWait > 0` now does one more volatile read, to see whether async callers are queued. No measurable cost: *Waiting* 23.1 ± 0.05 ns (was 23.2) on one thread and 442 ± 3 ns (was 447) on four; *Free* 9.2 ns and *Full* 2.2 ns, unchanged.

## Parallel runs on AWS (`infra/`)

`infra/bench.sh <base-rev> <new-rev> [include-regex]` runs every benchmark on temporary EC2 machines in parallel and compares two git revisions. A full run (150 benchmark/thread-count units, 283 JMH runs) takes about 20 minutes end to end instead of about 3 hours on one machine, and costs well under US$1.

- **Setup.** Each revision is compiled locally in a fresh clone; its benchmark runtime classpath is packaged and uploaded to a per-run S3 bucket, so the machines only install a JDK (Amazon Corretto 21) and run `org.openjdk.jmh.Main`. Terraform (`infra/main.tf`) creates a throwaway VPC, the bucket, an instance role limited to that bucket, and the machines; `bench.sh` destroys everything at the end, also on failure.
- **Fairness.** A unit is one benchmark method at one thread count. Its base and new runs execute back to back on the same machine (alternating which goes first), so every base/new comparison is made on the same hardware. Units are spread longest-first over the least-loaded machine (`infra/plan.py`).
- **Hardware.** `c7g.xlarge`: 4 Graviton3 cores without SMT and with a fixed clock (no turbo), which keeps machines interchangeable: every machine also runs one calibration benchmark (`BulkheadBenchmark.resilience4cataFree`, 1 thread), and across 19 machines it measured 20.45–20.47 ns (0.1% spread). JMH settings are the benchmarks' own (3 forks × 5 × 1 s warm-up and measurement, `-prof gc`).
- **Account limits.** This account allows only 3 spot instances at a time (separately from its 96-vCPU spot quota) and 64 on-demand vCPUs, so a run uses 3 spot and 16 on-demand machines of the same type (`MACHINES`, `SPOT_MACHINES`).
- Graviton numbers are not comparable with the Apple Silicon numbers in the sections above; compare base and new within one run.

The HTTP load test has its own driver and Terraform state: `infra/loadtest.sh [variant...]` builds the 14 services (`./gradlew :loadtest:bundles`), creates one cell of three on-demand machines per service (`infra/loadtest/`, with its own state, VPC, bucket and role), runs 10 minutes of k6 load in every cell in parallel, in as few batches as the On-Demand vCPU quota allows, and destroys everything at the end, also on failure or Ctrl+C; it then lists, with the AWS CLI, anything tagged with the run that is left (`cleanup.txt`). `RATE`, `RAMP` and `SCALE` set the load, and `PHASES=local,zero` with `RATES` runs the [cheap protected call](#http-cheap-call) instead; `infra/loadtest/local.sh` runs the same cells on one machine with shorter stages, as a dry run. Method and results: [HTTP load test](#http-load-test).

## MVP completion: classifier, pipeline, events, testkit (2026-10-24, AWS Graviton3)

Base: commit `3bc496f`. New: the integrated work of the classifier, programmatic `Pipeline`, events and snapshots, and testkit (`PolicyEnvironment`). Measured with `infra/bench.sh` as described above. Two regressions found in the first run were fixed and measured again; the table shows the final numbers.

**No regression check** (resilience4cata, ns/op, all 0 B/op on sync paths):

| Benchmark | Threads | Base | New | Change |
|---|---:|---:|---:|---:|
| Retry, success | 1 | 1.4 ± 0.0 | 1.2 ± 0.1 | −11% |
| Retry, success | 4 | 1.3 ± 0.0 | 1.4 ± 0.1 | +3% |
| Retry, one retry | 1 | 7.3 ± 0.1 | 6.5 ± 0.1 | −11% |
| Retry, one retry | 4 | 7.3 ± 0.1 | 6.6 ± 0.1 | −10% |
| Retry, four services, one retry | 1 | 38.4 ± 0.1 | 38.8 ± 0.1 | +1% |
| Retry, four services, one retry | 4 | 39.2 ± 0.6 | 37.6 ± 1.2 | −4% |
| Circuit breaker, success | 1 | 1.9 ± 0.0 | 1.9 ± 0.0 | 0% |
| Circuit breaker, success | 4 | 1.9 ± 0.0 | 1.9 ± 0.0 | 0% |
| Circuit breaker, mixed | 1 | 17.5 ± 0.1 | 17.2 ± 0.0 | −2% |
| Circuit breaker, mixed | 4 | 282 ± 10 | 274 ± 29 | −3% |
| Circuit breaker (time window), mixed | 4 | 126 ± 9 | 130 ± 10 | +3% |
| Rate limiter, free | 1 | 42.2 ± 0.1 | 41.8 ± 0.1 | −1% |
| Rate limiter, free | 4 | 188 ± 2 | 187 ± 2 | 0% |
| Rate limiter, exhausted | 4 | 35.0 ± 0.3 | 34.7 ± 0.2 | −1% |
| Bulkhead, free | 1 | 20.5 ± 0.0 | 20.5 ± 0.0 | 0% |
| Bulkhead, full (rejecting) | 1 | 2.1 ± 0.1 | 2.3 ± 0.0 | **+12%** |
| Bulkhead, full (rejecting) | 4 | 2.0 ± 0.0 | 2.3 ± 0.0 | **+15%** |
| Bulkhead, waiting mode | 1 | 18.9 ± 0.0 | 18.9 ± 0.0 | 0% |
| Bulkhead, waiting mode | 4 | 359 ± 36 | 338 ± 38 | −6% |
| Timeout (sync) | 1 | 22.4 ± 0.2 | 22.2 ± 0.2 | −1% |
| Timeout (sync) | 4 | 23.5 ± 0.3 | 23.5 ± 0.5 | 0% |
| Async circuit breaker | 1 | 24.4 ± 0.1 | 24.4 ± 0.1 | 0% |
| Async retry | 1 | 24.1 ± 0.1 | 24.1 ± 0.1 | 0% |
| Async rate limiter | 4 | 275 ± 1 | 273 ± 6 | −1% |
| Async timeout, pending stage | 1 | 152 ± 17 | 152 ± 12 | 0% |
| Async stack (five policies) | 1 | 122 ± 0.3 | 122 ± 0.2 | 0% |

- **Bulkhead rejections cost 0.3 ns more** (also measured on Apple Silicon: 2.06 → 2.36 ns). A full bulkhead now checks the `final` event-listener field before returning `false`: the price of rejection events. Success paths have no such check.
- **Fixed: contended retry failures.** The first run showed *four services, one retry* at 4 threads going from 37 to 57 ± 22 ns, with forks split between ~40 and 60–85 ns. `RetryPolicy` had gained a second `ClassValue` (for classifier verdicts) that was never queried without a classifier. Every `ClassValue` shares the exception class's small lookup cache, and in some JVMs the extra one made lookups collide and fall back to `ClassValue`'s slower path, which writes to that shared cache. One `ClassValue` per policy, returning a three-way verdict, restored uniform forks (39.2 → 37.6 ns).
- **Fixed: sync timeout, one thread** (22.4 → 23.8 ns, reproduced twice). The timed-out branch of `TimeoutPolicy.end` had grown by the event call, which affects how the JIT inlines the per-call method. Moving that branch into its own method brought it back to 22.2 ns.
- In the first run, *Bulkhead, waiting mode* at 4 threads showed 366 → 452 ns; a repeat run gave 359 → 338 ns, so that difference was noise between JVM runs, not a regression.

**Against Resilience4j 2.4.0 on Graviton3** (new revision, ns/op and B/op):

| Benchmark | Threads | resilience4cata | Resilience4j |
|---|---:|---:|---:|
| Retry, success | 1 | **1.2 ns**, 0 B | 22.9 ns, 0 B |
| Retry, one retry (Resilience4j without its `sleep(0)`) | 1 | **6.5 ns**, 0 B | 61.6 ns, 16 B |
| Circuit breaker, success (Resilience4j: count window, default `SYNCHRONIZED` strategy) | 1 | **1.9 ns**, 0 B | 89.2 ns, 0 B |
| Circuit breaker, success | 4 | **1.9 ns**, 0 B | 832 ns, 2 B |
| Circuit breaker, mixed | 4 | **274 ns**, 0 B | 910 ns, 2 B |
| Rate limiter, free | 4 | **187 ns**, 0 B | 275 ns, 40 B |
| Rate limiter, exhausted | 4 | **34.7 ns**, 0 B | 1599 ns, 505 B |
| Bulkhead, free | 1 | 20.5 ns, 0 B | 20.4 ns, 0 B |
| Bulkhead, free | 4 | **264 ns**, 0 B | 432 ns, 0 B |
| Bulkhead, full | 1 | **2.3 ns**, 0 B | 139 ns, 416 B |
| Timeout (sync) | 1 | **22.2 ns**, 0 B | 8842 ns, 176 B |
| Async timeout, pending stage | 1 | **152 ns**, 192 B | 598 ns, 240 B |
| Async timeout, pending stage | 4 | **369 ns**, 192 B | 1563 ns, 234 B |

**Classifier** (`ClassifierBenchmark`: a result-based classifier on the protected call, all calls succeed):

| Benchmark | Threads | resilience4cata | Resilience4j |
|---|---:|---:|---:|
| Circuit breaker, no classifier | 1 | 2.1 ns, 0 B | — |
| Circuit breaker + classifier | 1 | **2.4 ns**, 0 B | 102 ns, 24 B (`recordResult`) |
| Circuit breaker + classifier | 4 | **2.4 ns**, 0 B | 902 ns, 18 B |
| Retry + circuit breaker + classifier | 1 | **2.7 ns**, 0 B | 148 ns, 104 B (`retryOnResult` + `recordResult`) |
| Retry + circuit breaker + classifier | 4 | **2.8 ns**, 0 B | 1274 ns, 90 B |

A classifier costs about 0.3 ns per policy on a successful call: one direct, monomorphic `classify` call.

**Programmatic `Pipeline`** (`PipelineBenchmark`, ns/op; generated code and pipeline allocate 0 B):

| Policies | Threads | Generated (annotations) | `Pipeline` | Resilience4j |
|---|---:|---:|---:|---:|
| Retry + circuit breaker | 1 | 2.3 | 2.9 | 175, 288 B |
| Retry + circuit breaker | 4 | 2.4 | 3.0 | 1647, 830 B |
| Retry, breaker, rate limiter, bulkhead | 1 | 61.6 | 62.3 | 261, 328 B |
| Retry, breaker, rate limiter, bulkhead | 4 | 318 | 294 | 1234, 350 B |
| All six policies | 1 | 76.3 | 80.3 | — |
| Capturing lambda (retry + breaker) | 1 | 2.4 | 2.8 | 190, 336 B |

- The pipeline adds about 0.5 ns over generated code on these stacks and stays allocation-free, also with a lambda that captures an argument on every call (escape analysis removes it).
- `pipelinePolluted` (the same pipeline after five other pipelines ran through `Pipeline.execute`) measures 7.9 ns on one thread against 2.9 ns unpolluted: the single `call.call()` site inside `Pipeline` turns megamorphic in an application with many pipelines. Generated code has one call site per method and does not have this cost.
- Resilience4j has no synchronous caller-thread timeout, so there is no Resilience4j column for six policies.

## Annotated classes, generics, config overrides, ticker bulkhead (2026-10-24, AWS Graviton3)

Base: commit `53a6651`. New: annotated classes (subclass style), `@Fallback` on generic methods and wildcard async stages, `onExhaustedResult` / `GaveUp` on classifier failure / `Pipeline.run` and async pipeline fallbacks, `config` per-instance overrides, and the sync bulkhead's `maxWait` on a manual ticker. Same method as the previous section (`infra/bench.sh`, 19 `c7g.xlarge`, 160 units, 329 runs; calibration 20.51–20.54 ns, 0.1% spread).

**No regression check** (resilience4cata, ns/op, 1 thread unless noted; all 0 B/op on sync paths):

| Benchmark | Base | New | Change |
|---|---:|---:|---:|
| Retry, success | 1.3 ± 0.0 | 1.3 ± 0.0 | +2% |
| Retry, one retry | 6.5 ± 0.0 | 6.5 ± 0.0 | +1% |
| Retry, four services, one retry (4 threads) | 37.8 ± 0.9 | 37.7 ± 0.5 | 0% |
| Circuit breaker, success | 1.8 ± 0.0 | 1.9 ± 0.0 | +1% |
| Circuit breaker, mixed | 17.2 ± 0.0 | 17.2 ± 0.0 | 0% |
| Rate limiter, free | 41.7 ± 0.1 | 41.7 ± 0.1 | 0% |
| Rate limiter, exhausted | 34.2 ± 0.1 | 34.6 ± 0.1 | +1% |
| Bulkhead, free | 20.5 ± 0.0 | 20.5 ± 0.0 | 0% |
| Bulkhead, full | 2.3 ± 0.0 | 2.3 ± 0.0 | −1% |
| Bulkhead, waiting mode | 18.9 ± 0.0 | 18.9 ± 0.0 | 0% |
| Classifier on retry + breaker | 2.8 ± 0.0 | 2.7 ± 0.0 | −3% |
| Async circuit breaker | 24.4 ± 0.1 | 24.4 ± 0.1 | 0% |
| Async timeout, pending stage | 149 ± 12 | 149 ± 12 | 0% |
| Async stack (five policies) | 122 ± 0.2 | 122 ± 0.2 | 0% |
| Timeout (sync) | 22.1 ± 0.2 | 23.7 ± 0.1 | **+7%** |
| Timeout (sync), 4 threads | 23.6 ± 0.2 | 23.4 ± 0.3 | −1% |

- Everything at one thread is within ±2% except the sync timeout. At four threads the differences go both ways within their error bars (for example *Bulkhead, free* 258 → 228 ± 32 ns, *Circuit breaker, mixed* 257 → 271 ± 22 ns).
- **Open: sync timeout +1.5 ns on one thread.** It is stable (6 forks: 22.1–22.4 vs 23.6–23.8 ns, also with `-XX:-TieredCompilation`: 22.3–22.5 vs 23.6–23.8 ns), but the code it runs did not change: the generated `TimedService$Resilient`, `TimeoutPolicy` and `Watchdog` are identical, the policy's resolved state is identical, and the watchdog's `ThreadLocal` lands in its home slot in both builds. Four threads show no difference. The previous section's "fix" for the same number (moving the timed-out branch out of `end`) may have been the same layout effect going the other way. Next step: `-prof perfasm` on the machines (needs `perf` and `hsdis`) to compare the compiled code.
- The classified retry layer gained a `try`/`catch` around `classify` (for `GaveUp` on a throwing classifier); the classifier benchmarks show no cost.

**New in this round** (ns/op, 0 B/op):

| Benchmark | Threads | Result |
|---|---:|---:|
| Retry, success: annotated class (subclass) vs interface wrapper | 1 | **1.0** vs 1.2 |
| Retry, one retry: annotated class vs interface wrapper | 1 | **5.6** vs 6.5 |
| Retry, one retry: annotated class vs interface wrapper | 4 | **5.5** vs 6.6 |
| `Pipeline.run` (void call), retry + circuit breaker | 1 | 3.0 (`execute`: 2.9) |

- The subclass style is slightly faster than the wrapper: the override calls `super.method()` directly instead of going through a `delegate` field, one load and one interface call fewer.
- `Pipeline.run` costs the same as `execute` and allocates nothing.
- Not measured, by design: config per-instance overrides (resolved once at creation) and the bulkhead's ticker mode (test clocks only; the default path adds one `final` boolean read after a failed `tryAcquire`, and *Bulkhead, waiting mode* is unchanged).

## Retry budget, 0.3.0 (2026-10-25, AWS Graviton3)

Base: `6d82305` (0.2.0). New: the 0.3.0 integration (retry budget, Micrometer, OpenTelemetry and JUnit modules, `onInstanceCreated`). Same method as above (`infra/bench.sh`, `c7g.xlarge`; calibration 20.48–20.53 ns, 0.2% spread). Every sync path stays at 0 B/op.

**No regression without a budget** (ns/op, 1 / 4 threads):

| Benchmark | Base | New |
|---|---:|---:|
| `RetryBenchmark.resilience4cataSuccess` | 1.4 / 1.3 | 1.2 / 1.3 |
| `MultiTypeRetryBenchmark.resilience4cataSuccess` | 4.3 / 4.3 | 3.9 / 4.0 |
| `PipelineBenchmark.pipelineRetryCircuitBreaker` | 2.9 / 2.9 | 2.9 / 2.9 |
| `RetryBenchmark.resilience4cataRetryOnce` | 6.7 / 6.5 | 6.8 / 6.7 |
| `SubclassBenchmark.wrapperRetryOnce` | 6.6 / 6.5 | 6.8 / 6.8 |

A retried call costs 0.1–0.3 ns more (the null check of the budget on the failure path); successes are unchanged.

**The budget's per-call counting** (`RetryBudgetBenchmark`, `budgetPercent = 1000` so every retry is granted; ns/op, 1 / 4 threads; without a budget: 1.3 / 1.3 success, 6.9 / 7.1 retried):

| How a call is counted | Success | Retried once |
|---|---:|---:|
| Compare-and-set loop on the thread's stripe (`threadId & mask`) | 9.7 / 9.8 | 64 / 380 |
| One atomic add (`getAndAddRelease`, LDADD) on a hashed stripe | 12.0 / 12.0 | 73 / 400 |
| **Plain read-and-write on a hashed stripe (shipped)** | **3.5 / 3.6** | **62 / 301** |

Two lessons. A compare-and-set, even uncontended on a line no other thread writes, cost about 8 ns per call on Graviton3, and the single-instruction atomic add more; the shipped counter is lossy instead (two threads that share a stripe and race can lose a call, which only lowers the budget). And taking the stripe from the low bits of the thread id put every JMH worker on one stripe (their ids were multiples of the stripe count): the compare-and-set version paid for it in contention (380 ns), the lossy one lost so many calls that the budget refused retries even with ten times the needed margin. Mixing the id first (Fibonacci hashing) fixed both. With 4 threads, a retried call is dominated by the shared retry counter and the clock read, on the failure path only.

## Hedge and async cancellation, 0.4.0 (2026-10-25, AWS Graviton3)

Base: `4fc079a` (0.3.0 plus docs). New: the 0.4.0 integration (downward cancellation in every async policy, `@Hedge`, generated subclasses no longer `final`). Same method as above (`infra/bench.sh`, `c7g.xlarge`; calibration 20.51–20.54 ns).

**Async cancellation.** The first version linked each policy's future to its inner stage with a release store in the constructor. On Graviton3 C2 compiled that into two extra full barriers (`dmb ish`) per policy layer, about 5 ns each (async circuit breaker 24.4 → 29.1 ns); on Apple Silicon the same barriers were within noise. A plain store is enough (the future is always handed on with a happens-before) and brings the cost down to about 0.5 ns per layer (ns/op, 1 / 4 threads; allocation unchanged):

| Benchmark | Base | Release store | Plain store (shipped) |
|---|---:|---:|---:|
| `AsyncBenchmark.resilience4cataCircuitBreaker` | 24.4 / 24.9 | 29.1 / 29.9 | 24.9 / 25.6 |
| `AsyncBenchmark.resilience4cataRetry` | 24.1 / 24.6 | 28.9 / 29.5 | 24.7 / 25.3 |
| `AsyncBenchmark.resilience4cataBulkhead` | 41.8 / 392 | 46.2 / 503 | 42.8 / 418 |
| `AsyncBenchmark.resilience4cataRateLimiter` | 66.0 / 275 | 71.2 / 294 | 66.9 / 278 |
| `AsyncBenchmark.resilience4cataStack` | 121.5 / 573 | 139.3 / 554 | 123.5 / 558 |

A refactor during the same change also moved the bulkhead's async callback into a shared helper; the extra call level stopped C2 from inlining the stacked path, and escape analysis no longer removed one object (the four-policy stack went from 200 to 224 B/op). The allocation gate caught it; the callback is back in one method.

**Hedge** (new, no base; ns/op and B/op, 1 / 4 threads). Resilience4j 2.4.0's `resilience4j-hedge` with the same settings (see `HedgeBenchmark`'s Javadoc for the adjustments):

| Benchmark | resilience4cata | Resilience4j 2.4.0 | Hand-written `CompletableFuture` |
|---|---:|---:|---:|
| first attempt already complete | 9.4 / 9.7 ns, 24 B | — | — |
| first attempt wins before the delay | 154 / 267 ns, 216 B | 3601 / 5577 ns, 1561 B | 649 / 1968 ns, 297 B |
| same, no hedge budget | 150 / 268 ns, 216 B | | |
| the hedge fires (1 ms delay; µs) | 2114 / 2116 µs | 1067 / 1070 µs | |

When the hedge fires, the time is the delay plus each library's timer precision: ours works in ticks of a sixteenth of the delay, at least 1 ms, and fires up to about two ticks late, so a 1 ms delay hedges after about 2 ms; Resilience4j's scheduled executor fires on time but leaves every cancelled delay queued, which is where most of its cost on the common path goes. Generated subclasses without `final` changed nothing measurable (`SubclassBenchmark` within noise).

## Adaptive limit, 0.6.0 (2026-10-26, AWS Graviton3)

Base: `67e1ebd` (0.5.0 plus docs). New: the `@AdaptiveLimit` integration. Same method as above (`infra/bench.sh`, `c7g.xlarge`, 3 forks; calibration 20.47–20.50 ns on 19 machines). `AdaptiveLimitBenchmark` is new, so it has no base; ns/op and B/op, 1 / 4 threads, every thread on the same limiter (fairness adjustments in the benchmark's Javadoc: same limits, Netflix's default tolerance and windows, and `minRttThreshold(0)` so that Netflix records every sample, as `@AdaptiveLimit` does):

| Benchmark | ns/op, 1 / 4 threads | B/op, 1 / 4 threads |
|---|---:|---:|
| `@AdaptiveLimit` (Gradient2, limit never reached) | 86.3 / 380 | 0 / 0 |
| same, async on a completed stage | 108.7 / 565 | 48 / 48 |
| same, every call rejected (limit full) | 2.1 / 2.1 | 0 / 0 |
| fixed `@Bulkhead` with the same limit | 20.5 / 284 | 0 / 0 |
| Netflix concurrency-limits 0.5.4, `SimpleLimiter` + windowed `Gradient2Limit` | 118.0 / 1087 | 40 / 95 |
| Netflix, every call rejected | 3.0 / 2.9 | 0 / 0 |

- **The clock is the difference with the fixed bulkhead.** An adaptive limit must time every call, so it reads `System.nanoTime()` twice. On this machine one read costs about 33 ns (the exhausted rate limiter, which reads it once and does little else, takes 34.6 ns), so the two reads explain the 66 ns between `@AdaptiveLimit` and `@Bulkhead` on one thread; the limiter's own work (the slot, the sample on this thread's stripe, the window check) is in the noise of that.
- **Against Netflix's limiter:** 27% faster on one thread and 2.9 times faster with four, without allocating. Netflix allocates the `Optional` and listener of every call, and its windowed sample is shared by every thread, where `@AdaptiveLimit` writes each sample to the calling thread's stripe and lets only the thread that ends the window read them all.
- **Rejections only read:** 2.1 ns whatever the number of threads.

The rest of the suite did not move, except `Pipeline`: a pipeline built without `adaptiveLimit` now checks one more null field per call, +0.2 ns (`pipelineRetryCircuitBreaker` 3.0 → 3.2 ns; generated code is unchanged). Four 4-thread benchmarks moved by 15–48% in the first run (`CircuitBreakerBenchmark.resilience4cataMixed`, `PipelineBenchmark.pipelineFour`, `BulkheadBenchmark.resilience4cataWaiting`, `HedgeBenchmark.resilience4cataPending`) although their code did not change; with 6 forks each the base and the new ranges overlap completely (−7% to +5%), so they were noise.

## Reactor support and the async rate limiter, 0.11.0 (2026-10-27, AWS Graviton3)

Base: `9a26494` (0.10.0 plus docs). New: `resilience4cata-reactor` and the asynchronous rate limiter that no longer parks. Same method as above (`infra/bench.sh`, `c7g.xlarge`, 3 forks; calibration 20.45–20.48 ns on 19 machines).

**`Mono` methods against resilience4j-reactor 2.4.0.** `ReactorBenchmark` is new, so it has no base. Each benchmark builds the protected `Mono` and subscribes to it; Resilience4j uses its Reactor operators with `transformDeferred` and the settings of `AsyncBenchmark` (fairness notes in the benchmark's Javadoc). The source is `Mono.just` (the value is there at subscription), or for `*Pending` a `Sinks.One` filled right after subscribing, so that every layer waits. ns/op and B/op, 1 / 4 threads; bytes are the typical fork (see the note below):

| Benchmark | resilience4cata, ns/op | Resilience4j, ns/op | resilience4cata, B/op | Resilience4j, B/op |
|---|---:|---:|---:|---:|
| no policy (`baseline`) | 52.4 / 53.1 | — | 88 | — |
| circuit breaker | **130.2 / 118.8** | 246.4 / 1378.7 | 200 | 248 |
| retry, first attempt succeeds | **127.8 / 139.0** | 726.2 / 734.1 | 200 | 1000 |
| timeout | **105.2 / 105.3** | 3165.5 / 6229.7 | 176 | 1344 |
| bulkhead | **144.1 / 621.7** | 157.5 / 683.7 | 200 | 200 |
| rate limiter | **166.5 / 351.6** | 184.2 / 659.3 | 200 | 240 / 195 |
| retry + breaker + timeout + bulkhead | **227.3 / 587.7** | 4337.8 / 5598.1 | 368 | 2624 |
| same stack, `MonoPipelineOperator` | 251.0 / 606.2 | (the same Resilience4j stack) | 448 | — |
| no policy, pending (`baselinePending`) | 152.7 / 154.3 | — | 168 | — |
| timeout, pending | **441.0 / 560.5** | 3725.1 / 6332.8 | 480 | 1787 |
| stack, pending | **703.1 / 935.5** | 4394.8 / 6513.9 | 912 | 2704 |

- **Every pair is faster, on one thread and four.** The gaps: 1.9× (breaker, one thread) to 11.6× (breaker, four threads), 5.7× for the retry, 19× for the stack on one thread. The bulkhead is the closest: 9% on one thread, and within the error with four (621.7 ± 107.6 vs 683.7 ± 38.0), where both pay for one shared counter.
- **The timeout:** a value that is there at subscription cannot miss its deadline, so `@Timeout` arms no timer for it (105 ns); Resilience4j's `TimeLimiterOperator` is `Mono.timeout`, which schedules a task on Reactor's parallel scheduler for every subscription. With a pending value both arm a timer, and resilience4cata stays 8.4× (one thread) and 11.3× (four) faster.
- **Bytes per call, beyond the 88 B of subscribing:** one policy around a constant `Mono` costs 112 B (the method's `Mono` and its lambda, the subscription that delivers the value, the call lambda, the policy's future, the constant's completed future); its value is read without subscribing, as Reactor's own operators do. These objects are scalar-replaced in some forks and not in others: the same benchmark measured 200 B in one fork and 224–280 B in another, so the allocation gate's budgets are the highest fork, not these typical values.

**The asynchronous rate limiter no longer parks.** `RateLimiterPolicy.reserve` used to park for 1 ns after losing the CAS on its `tat`, like the synchronous `tryAcquire`. An asynchronous caller may be an event loop thread, which must never park, and BlockHound reported it (`MonoBlockHoundTest` in examples), so `reserve` now retries the CAS at once (`Thread.onSpinWait()` is reported by BlockHound too). `AsyncBenchmark.resilience4cataRateLimiter`, base → new: 67.1 → 66.9 ns on one thread, 277.7 ± 0.6 → 297.2 ± 28.1 ns with four (+7%); 48 B either way. The other `AsyncBenchmark` methods measured did not move (circuit breaker 25.0 → 24.9 / 25.6 → 25.6, stack 123.6 → 123.4 / 589.0 → 558.0). On Apple M1 (JDK 21, 4 forks) the same change cost much more under contention, 264.5 ± 52.2 → 661.0 ± 29.0 ns with four threads, where parking also took the losers away from macOS's contended `System.nanoTime()`; an exponential `onSpinWait` backoff (up to 64 spins) measured the same 659.9 ± 16.0 ns there and was rejected. The synchronous path still parks.

## Flux methods and already-done stages, 0.11.0 (2026-10-29, AWS Graviton3) :id=flux-and-done-stages

Base: `4649484` (`Flux` support before this tuning). New: `53cba0a`: elements of an attempt without a timeout go to the subscriber as they are, a cheaper serializer when a timeout listens, no attempt boundary without a retry or a fallback, the arbiter's fast paths, and the already-done shortcut of the circuit breaker, bulkhead, rate limiter and adaptive limit. Same method as above (`infra/bench.sh`, `c7g.xlarge`, 3 forks; calibration 20.51–20.54 ns on 19 machines).

**`Flux` methods against resilience4j-reactor 2.4.0.** `FluxBenchmark` is new, so it has no base. Each benchmark builds the protected `Flux`, subscribes, and every element reaches a `Blackhole`; one operation is one whole stream. Resilience4j uses its Reactor operators with `transformDeferred` and the settings of `ReactorBenchmark`; on a `Flux` its time limiter is `flux.timeout`, a deadline restarted by every element like `@Timeout` (fairness notes in the benchmark's Javadoc). Ten elements there at subscription unless noted; `pending`: ten elements emitted right after subscribing, so that every layer waits and both timeouts arm a timer; `1000 elements`: a thousand elements there at subscription. ns/op 1 / 4 threads, B/op of the typical fork on one thread:

| Benchmark | resilience4cata, ns/op | Resilience4j, ns/op | resilience4cata, B/op | Resilience4j, B/op |
|---|---:|---:|---:|---:|
| no policy (`baseline`) | 56.0 / 57.3 | — | 96 | — |
| circuit breaker | **195.1 / 189.3** | 272.3 / 1322.0 | 283 | 216 |
| retry, first attempt succeeds | **270.3 / 215.8** | 1196.8 / 1257.1 | 392 | 1024 |
| timeout | **680.5 / 688.4** | 28896.1 / 63439.9 | 384 | 3983 |
| bulkhead | **212.3** / 754.9 | 244.6 / **697.2** | 288 | 219 |
| rate limiter | 240.1 / **354.1** | **234.3** / 885.4 | 283 | 248 |
| retry + breaker + timeout + bulkhead | **788.8 / 984.3** | 30583.2 / 63403.4 | 616 | 5104 |
| same stack, `FluxPipelineOperator` | 824.4 / 1040.0 | (the same Resilience4j stack) | 752 | — |
| no policy, pending (`baselinePending`) | 1088.3 / 1004.5 | — | 1248 | — |
| timeout, pending | **1842.8 / 2135.3** | 30396.9 / 50648.3 | 1656 | 5390 |
| stack, pending | **2157.6 / 2703.1** | 31580.6 / 55194.6 | 2224 | 6264 |
| no policy, 1000 elements (`baselineLong`) | 1043.2 / 1042.6 | — | 96 | — |
| timeout, 1000 elements | **45057.8 / 45107.2** | 2632248.7 / 5172988.8 | 384 | 241529 |
| stack, 1000 elements | **46189.5 / 46545.0** | 2822600.4 / 5586559.5 | 579 | 242903 |

- **The timeout is where the gap is:** Reactor's `flux.timeout` schedules a task on the parallel scheduler for every element (about 2.6 µs and 240 B per element here); `@Timeout` reads the clock and writes one field per element and moves no timer (about 44 ns per element, 0 B), so a thousand elements take 45 µs against 2.6 ms. With ten elements: 42× on one thread, 92× with four; the stack 39× and 64×.
- **The circuit breaker** is 1.4× faster on one thread and 7× with four, where Resilience4j's breaker contends. **The retry** is 4.4× and 5.8× faster: Resilience4j's `RetryOperator` builds a retry context and resubscription machinery per subscription.
- **Two cases are within the error:** the bulkhead with four threads (754.9 ± 36.7 vs 697.2 ± 41.8, both paying for one shared counter, as for `Mono` methods) and the rate limiter on one thread (240.1 ± 9.7 vs 234.3 ± 0.9). The bulkhead on one thread and the rate limiter with four are faster (1.2× and 2.5×).
- **Bytes:** a protected stream allocates its `Flux`, the call's subscription, the attempt and its subscriber, and the layers' lambdas, about 190 B beyond subscribing, once per stream; its elements allocate nothing. Resilience4j allocates less for a single breaker, bulkhead or rate limiter (one subscriber each) and far more as soon as a retry or a timeout is involved.

**Tuning, measured on Apple M1 while it was done (JDK 21, 2 forks, ten elements):** the first version lost the single policies (circuit breaker 428 ns against 148 ns). Two CASes per element to serialize elements against the end cost about 8.5 ns per element; the store-buffering pair that replaced them, about 7–11 ns (its volatile read after a volatile write waits for the store buffer), so elements of an attempt without a timeout, whose end can only come from its own stream, skip it altogether (circuit breaker 217 → 146 ns there). The already-done shortcut and the boundary that is skipped without a retry took the rest.

**The already-done shortcut in the existing benchmarks**, base → new, ns/op 1 / 4 threads (bytes on one thread):

| Benchmark | Base | New |
|---|---:|---:|
| `AsyncBenchmark` circuit breaker | 24.9 / 25.5 (48 B) | **9.7 / 9.2** (24 B) |
| `AsyncBenchmark` bulkhead | 42.7 / 396.1 (48 B) | **28.4 / 312.1** (24 B) |
| `AsyncBenchmark` rate limiter | 67.1 / 283.8 (48 B) | **52.5** / 289.6 (24 B) |
| `AsyncBenchmark` stack | 123.4 / 586.2 (200 B) | **91.2 / 474.5** (152 B) |
| `AdaptiveLimitBenchmark` async | 108.6 / 505.1 (48 B) | **94.7** / 499.8 (24 B) |
| `ReactorBenchmark` circuit breaker | 129.3 / 121.7 | **105.7 / 105.3** (176 B) |
| `ReactorBenchmark` bulkhead | 140.8 / 514.5 | **126.4** / 525.3 (176 B) |
| `ReactorBenchmark` rate limiter | 166.7 / 360.7 | **146.5** / 377.6 (176 B) |
| `ReactorBenchmark` stack | 228.5 / 567.4 | **201.4 / 540.8** (376 B) |

A stage that is already complete when the call returns (a cached value, `Mono.just`, a stream that ended during its subscription) is now recorded at once and answered with a completed copy, as the timeout already did, instead of a linked future, a lambda and `whenComplete`'s dependent future. The retry, the timeout, the hedge, pending stages and every synchronous path did not move beyond the error (`PipelineBenchmark`, `HedgeBenchmark`, `AsyncBenchmark.resilience4cataRetry`/`Timeout*`, `ReactorBenchmark.*Pending`: within ±9%, all inside their error bars). Resilience4j's numbers in `ReactorBenchmark` did not move either (circuit breaker 243.3 / 1290.7, stack 4318.7 / 6671.2), so against resilience4j-reactor the `Mono` circuit breaker is now 2.3× faster on one thread and 12.3× with four.

## Framework beans and a full comparison, 0.13.0 (2026-11-01, AWS Graviton3) :id=frameworks

Every benchmark against every rival, plus three new ones that call the beans a framework hands to an application: `SpringBenchmark` (Spring Boot 4.1.2, resilience4j-spring-boot4 2.4.0's aspects), `MicronautBenchmark` (Micronaut 5.2.2 on JDK 25, resilience4j-micronaut 2.4.0's interceptors and Micronaut's own `@Retryable`/`@CircuitBreaker`) and `QuarkusBenchmark` (Quarkus 3.40.1, SmallRye Fault Tolerance's annotations and Resilience4j decorators built in a bean). resilience4cata's beans are the generated subclasses each integration creates. New: `f6e9097`. Same method as above (`infra/bench.sh`, `c7g.xlarge`, 3 forks; calibration 20.48–20.53 ns on 19 and 10 machines, two runs). Settings are those of the core benchmarks (retry 3 attempts with no delay, breaker count window of 100, bulkhead of 1000 without wait, rate limiter that never runs out, timeout 1 s); each setup checks that every Resilience4j instance takes part in its call, so a missing interceptor cannot look like a fast one (fairness notes in each benchmark's Javadoc). The plain bean costs 0.5–1.6 ns in every framework.

**Framework beans**, ns/op 1 / 4 threads, against the fastest rival in that framework (B/op on one thread: resilience4cata allocates 0 B in every row):

| Call | Spring: resilience4cata | Spring: Resilience4j | Micronaut: resilience4cata | Micronaut: fastest rival | Quarkus: resilience4cata | Quarkus: fastest rival |
|---|---:|---:|---:|---:|---:|---:|
| retry, first attempt succeeds | **1.1 / 1.1** | 1346.0 / 1530.9 | **1.1 / 1.0** | 104.8 / 100.4 (R4j) | **1.1 / 1.1** | 22.9 / 51.5 (R4j) |
| retry, one failure | **6.1 / 6.7** | 5068.3 / 6007.2 | **10.2 / 9.3** | 959.5 / 1758.8 (R4j / Micronaut) | **6.2 / 6.3** | 471.3 / 568.4 (R4j) |
| circuit breaker | **1.5 / 1.4** | 1737.0 / 2142.5 | **1.5 / 1.5** | 304.5 / 1500.7 (R4j) | **1.5 / 1.5** | 101.6 / 897.6 (R4j) |
| open circuit breaker | **2.3 / 2.3** | 4174.2 / 4444.6 | **2.3 / 2.3** | 1127.4 / 1316.6 (R4j) | **2.3 / 2.3** | 355.9 / 452.7 (R4j) |
| bulkhead | **20.4 / 280.4** | 1687.7 / 4411.2 | **20.7 / 279.9** | 490.2 / 2797.8 (R4j) | 20.4 / **270.2** | 20.3 / 460.8 (R4j) |
| rate limiter | **42.0 / 184.4** | 1481.8 / 3956.2 | **42.0 / 181.7** | 141.9 / 629.8 (R4j) | **42.0 / 180.6** | 66.7 / 270.2 (R4j) |
| timeout, sync | — | — | — | — | **24.2 / 23.2** | 1510.2 / 2246.9 (FT) |
| timeout, completed future | **3.7 / 3.7** | 3632.2 / 8404.7 | **4.2 / 4.2** | 27816.7 / 17510.6 (R4j) | **3.7 / 3.7** | 444.1 / 1194.5 (R4j) |
| retry + breaker + rate limiter + bulkhead | **62.1 / 289.6** | 6104.4 / 8317.4 | **62.1 / 268.2** | 1117.9 / 3474.8 (R4j) | **62.0 / 329.3** | 217.2 / 1067.9 (R4j) |

- **Spring:** resilience4j-spring-boot4's aspects cost 1.3–6 µs and 1.6–6.3 KB per call: their pointcut is dynamic, and matching it loads a class by name (`Class.forName`) on every call. resilience4cata's subclass is a plain override, so a Spring bean costs what the policy costs in the core benchmarks.
- **Micronaut:** resilience4j-micronaut's interceptors cost 100 ns–1.1 µs; Micronaut's own `@Retryable` and `@CircuitBreaker` cost 1.0–1.8 µs and 2.3–3.6 KB (`micronautRetry`, `micronautCircuitBreaker`). Resilience4j's timeout through the interceptor varies by forks (27.8 ± 23.1 µs).
- **Quarkus:** Fault Tolerance's interceptors cost 0.3–1.9 µs and 0.6–2.2 KB per call; Resilience4j's decorators, called by hand from a bean with no interceptor at all, are the fastest rival in every row but the sync timeout (Resilience4j has none). Its bulkhead (two atomics, like ours) ties on one thread: 20.3 ± 0.0 against 20.4 ± 0.1.

**The other benchmarks**, the same rows as the sections above, rerun against the fastest Resilience4j variant (`LockFree`, `Synchronized`, `NoSleep`) or Netflix's limiter: 156 comparable cases across this run and the framework benchmarks, 150 won. The other six are the Quarkus bulkhead on one thread (above) and the five below; the bulkhead with waiting allowed is a narrow win on one thread and a tie with four, so it is listed too:

| Benchmark | resilience4cata | Fastest rival | Why |
|---|---:|---:|---|
| `HedgeBenchmark` hedge fires (1 ms delay), 1 / 4 threads | 2114.7 / 2116.6 | **1067.6 / 1069.4** | `TimeoutTimer`'s coarse ticks: never early, up to ~2 ticks late, so a 1 ms hedge starts after ~2 ms |
| `BulkheadBenchmark` free slot, 1 thread | 20.5 ± 0.0 | **20.4 ± 0.0** | both are two atomics: the hardware's floor |
| `BulkheadBenchmark` waiting allowed, 1 / 4 threads | **18.9** / 427.0 ± 85.1 | 20.4 / 445.6 ± 52.6 | a tie with four threads |
| `FluxBenchmark` bulkhead, 4 threads | 740.4 ± 83.9 | 688.2 ± 38.6 | within the error (309 B against 203 B) |
| `FluxBenchmark` rate limiter, 1 thread | 256.6 ± 22.9 | 234.2 ± 1.0 | within the error (296 B against 248 B) |

## Hedge delays on time (2026-11-01, AWS Graviton3) :id=hedge-precision

Base: `04e045e` (main). New: `7c9f25f`: a hedge's delay goes to a precise lane of `TimeoutTimer`; the caller passes its start (one clock read), the deadline is `start + delay`, and the timer thread wakes up at the earliest such deadline instead of only at the next tick. Same method as above (`infra/bench.sh`, `c7g.xlarge`; three runs, the last two with 6 forks; calibration 20.49–20.54 ns). ns/op 1 / 4 threads (µs for the hedge that fires):

| Benchmark | Base | New | Resilience4j |
|---|---:|---:|---:|
| hedge fires (1 ms delay), µs | 2113.5 / 2116.8 | **1059.6 / 1067.7** | 1067.3 / 1070.5 |
| first attempt still running, the call returns | 149.9 / 280.3 | 179.4 / 259.1 | 3667.7 / 5441.8 |
| same, no budget | 152.4 / 256.7 | 180.1 / 268.7 | — |
| first attempt already complete | 9.4 / 9.7 | 9.5 / 9.7 | — |

- **The hedge that fires** started up to two timer ticks late: with a 1 ms delay the tick is 1 ms, the timer took the entry up to a tick after the call and then waited the whole delay, so in this closed loop every call paid both (2.1 ms). It now fires at the delay plus the thread's wake-up, as Resilience4j's `ScheduledThreadPoolExecutor` does: 0.7% faster on one thread, 0.3% with four (within the error there). Neither library can go lower: both wait the delay and the OS's wake-up.
- **The price is one clock read** when the first attempt is still running as the call returns, about 29 ns on one thread (with four threads the change is within the error). An attempt already complete reads no clock. Still about 20× faster than `resilience4j-hedge`.
- **Async timeouts did not move** (`AsyncBenchmark.resilience4cataTimeout*`, `TimeoutBenchmark`, `ReactorBenchmark` and `FluxBenchmark` timeouts: within ±5%). A first version took every inbox oldest first by reversing it, which made the timer thread walk each inbox twice: `AsyncBenchmark.resilience4cataTimeoutPending` with four threads went from 436 to 514 ns in two runs, since the timer thread shares the four cores with the benchmark's threads. Only precise entries are reordered now, and the plain ones are taken in one pass as before (455.0 ± 61.1 → 437.1 ± 36.7).

## Flux streams: one object less per attempt, no copy per layer (2026-11-01, AWS Graviton3) :id=flux-ended

Base: `04e045e` (main). New: `b6d6ac4`: a `Flux` attempt is its own subscriber (one object instead of two), and a stream that ended during its subscription goes through every policy layer as one shared, immutable stage (`Elements.ended()`) instead of a completed copy per layer; the timeout, `Pipeline` and the attempt boundary recognize it. Same method as above (`infra/bench.sh`, `c7g.xlarge`, 3 forks on 19 machines; the bulkhead, rate limiter and resilience4j rows again with 6 forks, which are the ones shown for them; calibration 20.47–20.53 ns). ns/op 1 / 4 threads, B/op of the typical fork on one thread:

| `FluxBenchmark` | Base | New | Base B/op | New B/op | Resilience4j |
|---|---:|---:|---:|---:|---:|
| circuit breaker | 189.2 / 204.0 | **182.8 / 200.5** | 288 | 264 | 272.2 / 1401.7 |
| bulkhead | 211.1 / 762.2 | **194.6 / 702.8** | 288 | 264 | 267.7 / 721.0 |
| rate limiter | 239.8 / 376.7 | **222.5 / 348.2** | 283 | 264 | 229.2 / 843.0 |
| retry, first attempt succeeds | 249.7 / 232.3 | 252.8 / 222.7 | 392 | 392 | 1202.0 / 1277.3 |
| timeout | 676.9 / 683.9 | **665.7 / 666.2** | 384 | 360 | 29051.8 / 63827.3 |
| retry + breaker + timeout + bulkhead | 787.8 / 1023.1 | **751.3 / 928.8** | 616 | 512 | 31170.0 / 61439.4 |
| same stack, `FluxPipelineOperator` | 822.6 / 1047.2 | **778.6 / 975.3** | 752 | 648 | — |

- **The two `Flux` cases that were within the error** in [the full comparison](#frameworks) are now ahead: the rate limiter on one thread by 3% (Resilience4j's forks measured 234 ns but for one at 205 ns), and the bulkhead with four threads by 2.5%, still inside both error bars (our forks 592–804 ns, Resilience4j's 695–742 ns: both pay for one shared counter under contention, as for `Mono` methods). The bulkhead on one thread is 1.4× faster.
- **Bytes**: 24 B less per stream for each single policy, 104 B for the stacks. A stream still allocates 27–48 B more than resilience4j-reactor's operator for one breaker, bulkhead or rate limiter (its `Flux`, the call's subscription, the attempt and the layers' lambdas, against one operator subscriber), and far less as soon as a retry or a timeout is involved.
- **Unchanged:** pending and long streams, the retry (its attempt already skipped the boundary for a stream that ended), and every `ReactorBenchmark` (`Mono`) and `AsyncBenchmark` row, within the error. A first run showed the `Flux` rate limiter with four threads 10% slower and the `Mono` retry up to 10% slower, each from one or two slow forks; with six forks both were 8% faster and unchanged. The sync adaptive limit with four threads (`AdaptiveLimitBenchmark.resilience4cata`, code this change does not touch) measured +40% in that run and +6% with six forks (342.3 ± 43.6 → 364.2 ± 45.2), while the plain bulkhead next to it moved −12%: four-thread rows there vary that much from run to run.

## A waiting bulkhead with the no-wait bulkhead's atomics (2026-11-01, AWS Graviton3) :id=bulkhead-semaphore

Base: `410a649` (main). New: `6395eb1`: with `maxWait > 0` the bulkhead used `java.util.concurrent.Semaphore`, whose `tryAcquire` and `release` are full-fence compare-and-set loops on the AQS state; it now uses `BulkheadSemaphore`, whose permits are a padded counter taken with an opaque read and one acquire compare-and-set, as without waiting, while `AbstractQueuedSynchronizer` only queues and parks the threads that wait. A release is a volatile add followed by the queue's wake-up. Same method as above (`infra/bench.sh`, `c7g.xlarge`, 6 forks on 8 machines; calibration 20.48–20.51 ns). ns/op 1 / 4 threads:

| Benchmark | Base | New | Resilience4j |
|---|---:|---:|---:|
| `BulkheadBenchmark`, waiting allowed | 18.9 / 385.1 | **18.6 / 209.7** | 20.1 / 475.4 |
| `BulkheadBenchmark`, no wait (unchanged code) | 20.5 / 263.9 | 20.5 / 257.4 | 20.0 / 430.4 |
| `AsyncBenchmark` bulkhead (no wait) | 28.4 / 321.2 | 28.5 / 329.2 | 40.9 / 590.3 |
| `QuarkusBenchmark` bulkhead (no wait) | 20.4 / 275.0 | 20.4 / 278.7 | 20.3 / 467.3 |

- **With four threads the waiting bulkhead is 1.8× faster than before**, and 2.3× faster than Resilience4j's `SemaphoreBulkhead`, which it tied (both used AQS's full-fence atomics on one shared state).
- **The waiting bulkhead is now faster than the no-wait one** (18.6 against 20.5 ns, 210 against 257 ns), though both take a slot the same way. The only difference left is how they give it back: a volatile `getAndAdd` with waiting, a `getAndAddRelease` without.
- Bytes are unchanged (0 B sync). Bulkheads without waiting are unchanged, within the error.

## Slots given back with a volatile add (2026-11-01, AWS Graviton3) :id=release-counters

The bulkhead without waiting and the adaptive limit gave a slot back with `getAndAddRelease`, the weakest atomic that is correct there; they now use a volatile `getAndAdd` (`95aa67a`). The stronger atomic measured faster. That came out of [the waiting bulkhead](#bulkhead-semaphore), whose release is a volatile add and which had become faster than the no-wait bulkhead. Why the release variant is slower on Graviton3 was not verified. Two runs (`infra/bench.sh`, `c7g.xlarge`, 6 forks): the async, `Mono`, `Flux` and framework rows against `a0139b2` on 8 on-demand machines; the sync, adaptive limit and `Pipeline` rows from a run whose base was `410a649`, whose code differs from `a0139b2` only in the `Flux` and async shortcuts, which those rows do not use. The calibration benchmark is this bulkhead, so it now measures 17.3 ns instead of 20.5. ns/op 1 / 4 threads:

| Benchmark | Base | New | Resilience4j |
|---|---:|---:|---:|
| `BulkheadBenchmark`, no wait | 20.5 / 259.0 | **17.3 / 195.5** | 20.4 / 347.6–450.3 |
| `QuarkusBenchmark` bulkhead | 20.4 / 264.1 | **17.2 / 198.6** | 20.3 / 381.4–467.5 |
| `SpringBenchmark` bulkhead | 20.4 / 278.8 | **17.2 / 197.4** | 1696.8 / 3934.1 |
| `MicronautBenchmark` bulkhead | 20.8 / 276.5 | **17.3 / 264.3** | 496.2 / 2760.2 |
| `FluxBenchmark` bulkhead | 195.2 / 737.4 | **191.3 / 537.5** | 257.2 / 729.3 |
| `ReactorBenchmark` bulkhead | 126.3 / 518.2 | **122.8 / 464.3** | 157.2 / 686.0 |
| `AsyncBenchmark` bulkhead | 28.4 / 346.0 | **25.4** / 359.5 | 40.9 / 510.5 |
| `AsyncBenchmark` stack | 91.8 / 410.6 | **87.8 / 343.5** | 990.9 / 1766.5 |
| `AdaptiveLimitBenchmark` sync | 86.1 / 345.3 | **83.2 / 289.8** | 118.0 / 1068.6 (Netflix) |
| `AdaptiveLimitBenchmark` async | 94.7 / 441.9 | **92.2 / 369.5** | — |
| `PipelineBenchmark` four policies, generated | 62.2 / 339.3 | **59.7 / 268.1** | 259.7 / 1253.0 |

- **The last two ties are wins now**: the bulkhead with a free slot on one thread, called directly (17.3 against 20.4 ns) and in Quarkus (17.2 against 20.3 ns), which [the full comparison](#frameworks) counted as ties at the hardware's floor. The floor was not the hardware's.
- **The `Flux` bulkhead with four threads**, ahead only within the error after [the Flux change](#flux-ended), is now 1.4× faster (537.5 against 729.3 ns).
- Rows within the error: the async bulkhead with four threads (+4%, ± 57 ns), and with four threads the `Pipeline` rows that hold a bulkhead (+6 to +8%, ± 12 to ± 38 ns, in the run with the other base). Resilience4j's own rows moved by up to 30% with four threads between the two revisions, with the same code.

## Circuit breaker at realistic failure rates (2026-11-02, AWS Graviton3) :id=failure-rates

The headline breaker numbers are the two ends: every call succeeds (1.9 ns with four threads) and one call in ten fails (274 ns). Most healthy services sit in between, so `CircuitBreakerFailureRateBenchmark` fails one call in 1 000 (0.1 %) or one in 100 (1 %), with the configuration of the `*Mixed` benchmarks (a count window of 100 calls, judged after 100, opening at 50 %, the same preallocated stackless failure in both libraries). The success and one-in-ten rows below come from the same run (`CircuitBreakerBenchmark`). Code after 0.13.0 (`1ea4fc6`), run as both halves of every machine (8 machines, `-f 6`; the halves agree within the error, so the table gives their mean), nanoseconds per call:

| Failures | Threads | resilience4cata | Resilience4j `SYNCHRONIZED` | Resilience4j `LOCK_FREE` |
|---|---:|---:|---:|---:|
| none | 1 | **1.9** | 89.9 | 134.6 |
| none | 4 | **1.9** | 807.8 | 1708.3 |
| 0.1 % | 1 | **4.6** | 103.6 | 146.3 |
| 0.1 % | 4 | **11.2** | 1024.8 | 1596.8 |
| 1 % | 1 | **16.2** | 104.6 | 147.4 |
| 1 % | 4 | **65.4** | 1005.5 | 1592.0 |
| 10 % | 1 | **17.2** | 98.3 | 136.3 |
| 10 % | 4 | **278.0** | 939.6 | 1615.2 |

resilience4cata allocates 0 B in every row; Resilience4j 0 to 26 B (`SYNCHRONIZED`) and 208 to 816 B (`LOCK_FREE`).

- **The cost follows how often the window holds a failure** (inferred from the code, not profiled). With one failure in 1 000 calls, the window of 100 holds it for a tenth of the calls; the other nine tenths are quiet, one field read each. With one in 100, the window always holds a failure, so every call advances the shared window cursor; most calls then find their slot already holding a success and write nothing else. With one in ten, failures move between slots on almost every lap, so more calls rewrite a slot and the shared counters.
- **The gap to Resilience4j at four threads**: 91× at 0.1 %, 15× at 1 %, 3.4× at 10 %. Resilience4j's cost barely moves with the failure rate: it records every call either way.
- The one row with spread: 1 % with four threads, 63.1 and 67.6 ns in the two halves (forks from 57 to 74 ns), which is the shared cursor under contention.

## Fixes from the pre-1.0 review, and a timeout per new virtual thread (2026-11-02, AWS Graviton3) :id=review-fixes

The [plan to 1.0](plan-1.0.md) (phase 3) fixed four races found in review: a bulkhead slot left free while an asynchronous caller waited, an adaptive-limit window read as 1 ns after a stripe went back, the rate limiter computing its wait from a clock read made before it parked, and a sync timeout clearing an interrupt the caller already had. Base `9184cc5` against `a307d4b`, 10 machines, `-f 6`, nanoseconds per call for one and four threads:

| Benchmark | Base | New |
|---|---:|---:|
| `RateLimiterBenchmark`, permits free | 41.7 / 187.0 | 41.7 / **183.6** |
| `RateLimiterBenchmark`, exhausted | 34.6 / 34.8 | 34.6 / 34.8 |
| `BulkheadBenchmark`, waiting mode, free | 18.7 / 204.8 | 18.6 / 209.9 |
| `BulkheadBenchmark`, free | 17.3 / 205.9 | 17.3 / 208.1 |
| `AdaptiveLimitBenchmark` | 83.6 / 306.7 | 83.1 / 290.9 |
| `TimeoutBenchmark` | 23.8 / 23.6 | 23.8 / 23.5 |

- **The rate limiter now reads the clock again after a lost race**, so a contended caller no longer waits from a stale time. The extra read is only on the path that already parked: with four threads, 183.6 against 187.0 ns (forks 182.9–184.0 against 185.5–188.8).
- The other fixes are on cold paths (a sync wait that gives up, a window that ends, a timeout that fires). The bulkhead rows with four threads moved by +1 % and +3 %, the size of the noise in the same run: Resilience4j's own bulkhead, unchanged, moved by +3 % and +9 %.

**A sync timeout with one new virtual thread per call** (`VirtualThreadTimeoutBenchmark`, new): each call starts a virtual thread, makes the timed call on it and joins it, so every call is its thread's first and registers the thread with the watchdog (a `ThreadScopes` object and one add to the watchdog's shared queue; a dead thread is forgotten on the next tick).

| Threads | Thread, plain call | Thread, `@Timeout` call | Difference |
|---:|---:|---:|---:|
| 1 | 9291 ns, 487 B | 9254 ns, 760 B | none measurable, +273 B |
| 4 | 9274 ns, 443 B | 10069 ns, 711 B | +795 ns (+8.6 %), +268 B |

Starting a virtual thread dominates. With four threads starting at once, the timeout adds about 0.8 µs to each, most likely the shared queue the registrations go through (inferred, not profiled). On a thread that makes several timed calls only the first one pays.

## The landing page's rows on the release candidate (2026-11-02, AWS Graviton3) :id=release-candidate

The four comparisons on the landing page, measured again on the code of 1.0.0-RC1 (`439ba5c`; the release commit only changes the version), so that they all come from one run. Each benchmark ran as both halves of every machine (8 machines, `-f 6`); the table gives the mean of the halves, nanoseconds and bytes per call:

| Scenario | Threads | resilience4cata | Resilience4j 2.4.0 |
|---|---:|---:|---:|
| Retry, first attempt succeeds | 1 | **1.4 ns**, 0 B | 22.9 ns, 0 B |
| Retry, first attempt succeeds | 4 | **1.3 ns**, 0 B | 23.0 ns, 0 B |
| Circuit breaker, every call succeeds (`SYNCHRONIZED` for Resilience4j) | 1 | **1.9 ns**, 0 B | 89.9 ns, 0 B |
| Circuit breaker, every call succeeds | 4 | **1.9 ns**, 0 B | 849.5 ns, 2 B |
| Sync timeout (Resilience4j: `TimeLimiter` + executor) | 1 | **23.6 ns**, 0 B | 8907.6 ns, 183 B |
| Sync timeout | 4 | **23.6 ns**, 0 B | 9976.8 ns, 151 B |
| Bulkhead, slots free | 1 | **17.3 ns**, 0 B | 20.1 ns, 0 B |
| Bulkhead, slots free | 4 | **192.3 ns**, 0 B | 410.8 ns, 0 B |

- The retry on one thread differed between the two halves, with the same code: 1.42 to 1.54 ns in one, 1.25 to 1.28 ns in the other, each stable across its six forks. A layout effect between JVM runs; the table gives the mean, 1.4 ns. The 0.1.0 headline measured 1.2 ns.
- The sync timeout measures 23.6 ns, as in [the run after the MVP](#annotated-classes-generics-config-overrides-ticker-bulkhead-2026-10-24-aws-graviton3) (23.7 ns); the 22.2 ns of the 0.1.0 headline has not been seen since.
- With four threads, the bulkhead (192.3 ns) and Resilience4j's (forks from 361 to 528 ns) carry the usual contention spread.

## The landing page's rows at 1, 4, 8 and 16 threads (2026-12-10, AWS Graviton3) :id=landing-threads

The landing page's four comparisons at 1, 4, 8 and 16 threads, on the code of `main` before 1.4.0 (`3e20f0e`), against Resilience4j 2.4.0. They ran on `c7g.4xlarge` machines: 16 Graviton3 cores without SMT, at the same fixed clock as the `c7g.xlarge` of the other sections, so that 16 threads get 16 real cores (on 4 cores, 8 and 16 threads would measure the operating system's scheduler). Each benchmark ran as both halves of its machine (7 machines, `-f 6`, 5 × 1 s warm-up and measurement, `-prof gc`); the table gives the mean of the halves, nanoseconds and bytes per call. Calibration (`BulkheadBenchmark.resilience4cataFree`, 1 thread): 17.30 to 17.34 ns on the 7 machines (0.2% spread).

```bash
TF_VAR_instance_type=c7g.4xlarge MACHINES=7 SPOT_MACHINES=3 THREADS=1,4,8,16 JMH_OPTIONS="-prof gc -f 6" \
  infra/bench.sh 3e20f0e 3e20f0e '^(RetryBenchmark[.]resilience4(cata|j)Success|CircuitBreakerBenchmark[.]resilience4(cataSuccess|jSynchronizedSuccess|jLockFreeSuccess)|TimeoutBenchmark[.]resilience4(cata|j)|BulkheadBenchmark[.]resilience4(cata|j)Free)$'
```

| Scenario | Threads | resilience4cata | Resilience4j 2.4.0 |
|---|---:|---:|---:|
| Retry, first attempt succeeds | 1 | **1.3 ns**, 0 B | 22.9 ns, 0 B |
| Retry, first attempt succeeds | 4 | **1.3 ns**, 0 B | 22.9 ns, 0 B |
| Retry, first attempt succeeds | 8 | **1.3 ns**, 0 B | 22.9 ns, 0 B |
| Retry, first attempt succeeds | 16 | **1.3 ns**, 0 B | 23.0 ns, 0 B |
| Circuit breaker, every call succeeds (`SYNCHRONIZED` for Resilience4j) | 1 | **1.9 ns**, 0 B | 89.7 ns, 0 B |
| Circuit breaker, every call succeeds (`SYNCHRONIZED` for Resilience4j) | 4 | **1.9 ns**, 0 B | 872.7 ns, 2 B |
| Circuit breaker, every call succeeds (`SYNCHRONIZED` for Resilience4j) | 8 | **1.9 ns**, 0 B | 1768.0 ns, 2 B |
| Circuit breaker, every call succeeds (`SYNCHRONIZED` for Resilience4j) | 16 | **1.9 ns**, 0 B | 3428.7 ns, 2 B |
| Sync timeout (Resilience4j: `TimeLimiter` + executor) | 1 | **22.5 ns**, 0 B | 9008.7 ns, 196 B |
| Sync timeout (Resilience4j: `TimeLimiter` + executor) | 4 | **22.7 ns**, 0 B | 6984.9 ns, 183 B |
| Sync timeout (Resilience4j: `TimeLimiter` + executor) | 8 | **22.7 ns**, 0 B | 7343.3 ns, 178 B |
| Sync timeout (Resilience4j: `TimeLimiter` + executor) | 16 | **22.7 ns**, 0 B | 15626.8 ns, 181 B |
| Bulkhead, slots free | 1 | **17.3 ns**, 0 B | 20.1 ns, 0 B |
| Bulkhead, slots free | 4 | **199.5 ns**, 0 B | 437.8 ns, 0 B |
| Bulkhead, slots free | 8 | **503.1 ns**, 0 B | 1672.5 ns, 0 B |
| Bulkhead, slots free | 16 | **1051.3 ns**, 0 B | 6365.0 ns, 0 B |

- resilience4cata's retry, breaker and timeout take the same time from 1 to 16 threads: 1.3 ns, 1.9 ns and 22.5 to 22.7 ns.
- Both bulkheads share one counter between the threads, so both grow with them. Resilience4j's forks with 16 threads ranged from 1.9 to 8.3 µs (halves of 5684.6 and 7045.5 ns): its mean there is the least stable number of the run.
- Resilience4j's breaker in its default lock-free mode, for reference: 134.8 ns, 208 B with 1 thread; 1695.4 ns, 754 B with 4; 4412.3 ns, 958 B with 8; 18574.5 ns, 957 B with 16. The landing page compares with `SYNCHRONIZED`, Resilience4j's faster mode here at every thread count.
- These numbers are not comparable with the `c7g.xlarge` sections: with four threads, Resilience4j's `TimeLimiter` takes 7.0 µs here and 10.0 µs in [the release candidate's run](#release-candidate), probably because its executor's threads compete there with the benchmark's for 4 cores (not measured).

## Percentiles under contention (2026-11-12, AWS Graviton3) :id=percentiles

The other sections give the average time per call, which hides tails. Here the same `RateLimiterBenchmark` and `BulkheadBenchmark` ran in JMH's `SampleTime` mode, which times individual calls: `MACHINES=6 JMH_OPTIONS="-bm sample" infra/bench.sh HEAD HEAD '^(RateLimiterBenchmark|BulkheadBenchmark)[.]'` on `580a090`, 6 `c7g.xlarge`, 3 forks per benchmark and thread count, each run as both halves of its machine (the table gives the mean of the halves; 1.2 to 2.2 million timed calls per row with four threads).

How to read it:

- **Every value includes about 34 ns of measurement.** Each sampled call is timed with two clock reads: the `baseline` row (the service called directly, no policy) has a median of 34 ns, where the average-time mode measures about 1 ns. Compare rows with each other, not with the averages of the other sections.
- **p99.99 of 2 to 6 µs is the machine**, not the library: the baseline has it too (an interrupt, a JIT or GC safepoint). The largest samples, about 10 ms with four threads, are also in the baseline, and are left out.
- **Closed loop**, as in every other section: each thread calls again as soon as its call returns, so a stalled call delays that thread's next calls instead of piling up more callers. An open-loop run (calls started at a fixed rate, latency counted from the planned start) is not done yet.

Four threads, one shared limiter or bulkhead:

| Scenario | Library | p50 | p90 | p99 | p99.9 | p99.99 | Mean |
|---|---|---:|---:|---:|---:|---:|---:|
| No policy (`baseline`) | — | 34 ns | 35 ns | 46 ns | 52 ns | 3.5 µs | 54 ns |
| Rate limiter, permits free | resilience4cata | 78 ns | 81 ns | 160 ns | **110 µs** | 320 µs | 539 ns |
| | Resilience4j 2.4.0 | 100 ns | 102 ns | 167 ns | 910 µs | 8.4 ms | 4.4 µs |
| Rate limiter, exhausted (all rejected) | resilience4cata | 74 ns | 76 ns | 78 ns | 81 ns | 3.9 µs | 96 ns |
| | Resilience4j 2.4.0 | 431 ns | 488 ns | 56.7 µs | 224 µs | 387 µs | 2.1 µs |
| Bulkhead, slots free | resilience4cata | 348 ns | 410 ns | 526 ns | 555 ns | 5.9 µs | 373 ns |
| | Resilience4j 2.4.0 | 540 ns | 784 ns | 1.1 µs | 1.8 µs | 6.2 µs | 605 ns |
| Bulkhead, waiting allowed, slots free | resilience4cata | 354 ns | 477 ns | 544 ns | 716 ns | 5.4 µs | 407 ns |
| | Resilience4j 2.4.0 | 576 ns | 850 ns | 1.5 µs | 3.1 µs | 7.6 µs | 643 ns |
| Bulkhead, full (all rejected) | resilience4cata | 36 ns | 38 ns | 47 ns | 54 ns | 2.8 µs | 48 ns |
| | Resilience4j 2.4.0 | 297 ns | 316 ns | 348 ns | 1.9 µs | 15.3 µs | 347 ns |

- **The contended rate limiter has the tail the averages hid.** Between 0.1 % and 1 % of the calls lose the race for the shared `tat`, park for 1 ns and wait 110 µs or more (p99.9), up to 320 µs (p99.99); the mean of 539 ns is mostly those calls. That is longer than the 50 µs of timer slack [the rate limiter section](#rate-limiter-1-and-4-threads-2026-10-24) expected. Resilience4j's `AtomicRateLimiter` parks its losers too, and its tail is 8× longer at p99.9 (910 µs) and 26× at p99.99 (8.4 ms). It only happens when admitted calls arrive faster than the shared cache line moves between cores, here four threads doing nothing else.
- **An exhausted limiter has no tail**: a rejection only reads, so every percentile up to p99.9 is within 30 ns of its median. Resilience4j's rejections write its shared state and park on a lost race: 56.7 µs at p99.
- **The bulkheads have no park tail**: a slot is taken with one compare-and-set and given back with one add, and nobody parks while slots are free. resilience4cata's p99.9 is 555 ns (716 ns with waiting allowed), Resilience4j's 1.8 µs (3.1 µs).
- **Rejections by a full bulkhead stay at the baseline** in resilience4cata (36 ns median, a read and a preallocated exception). Resilience4j's reaches 1.9 µs at p99.9 (not investigated).

With one thread nothing parks. resilience4cata's rows stay within 10 ns of their median up to p99.9 (rate limiter 80 → 88 ns, bulkhead 54 → 62 ns). Resilience4j's do the same while calls pass, and reach 1.5 to 1.9 µs at p99.9 on its rejections (its rate limiter allocates about 550 B per rejection, [above](#rate-limiter-1-and-4-threads-2026-10-24)).

## Services under a CPU limit (2026-11-15, AWS Graviton3) :id=cpu-limit

The pilot (`pilot/README.md`: Spring Boot, Micronaut and Quarkus services on 1.0.0-RC4 from Maven Central, 10 minutes of k6 load at 1500 orders per second with the backend down for a minute and slow for another, one `c7g.4xlarge`, JDK 25) ran three times: without a limit, and with each service limited to 1 and to 0.5 core (`CPU=<cores> pilot/run.sh aws`). The limit is a cgroup v2 quota with a 100 ms period, which is what a Kubernetes `limits.cpu` sets; the service's threads run on 4 cores, so it can use a period's quota early and is then frozen until the next one. With the limit the JVM sees 1 processor. The services use 0.34–0.42 core on average outside the first minute, when the JIT compiles.

| | No limit | 1 core | 0.5 core |
|---|---|---|---|
| Throttled periods, first minute | – | 16–22 % | 67–99 % (threads waiting 1.6–2.2 s per second) |
| Throttled periods, steady | – | 0 % | Spring 8 %, Micronaut 0 %, Quarkus 2 % |
| Latest interrupt of a 200 ms `@Timeout`, time in the method | 221.6–225.1 ms | up to 1629 ms | up to 4802 ms, all in the first minute |
| Earliest interrupt | 188 ms | 188 ms | 188 ms |
| First-minute orders answered by an open breaker | 0 % | Spring 2.5 % | 2.9–35.9 % |

- **A timeout is late only while the process is frozen.** Without a limit, the latest interrupt came within the watchdog's two ticks (25 ms for a 200 ms timeout). At 0.5 core every interrupt later than 250 ms came in the first minute, while the service was throttled most of the time: the watchdog's thread and the interrupted one were frozen together. None came later than 250 ms in the steady phase. No timeout fired early in any run.
- **A starved cold start opens the breaker**: calls really took longer than 200 ms, and a timeout counts as a failure of the dependency. The breaker closed again after `waitInOpen` (5 s).
- **The policies held their limits in every run**: at most 40 calls in the bulkhead, the rate limiter's permits, the breaker closed at the end, nothing left inside, one library thread, the heap flat.
- **Spring needs more than half a core at this load**: at 0.5 core its calls slowed enough to fill the bulkhead in the steady phase (1.4 % of orders answered by the bulkhead's fallback, p99 318 ms). Micronaut and Quarkus passed every check.

## Native image footprint (2026-11-17, GitHub runner) :id=native-footprint

What resilience4cata adds to a native image: `./gradlew :native:footprint:footprint` (job `native (footprint)` of the `native` workflow) builds the Spring Boot and Micronaut applications of the native tests (`native/spring`, `native/micronaut`: an annotated class, a wrapped interface with a fallback, `Mono` and `Flux` methods of both styles, YAML configuration, health, Micrometer metrics, the endpoint) and the same sources without the library (`native/spring-plain`, `native/micronaut-plain`: compiled without the processor, with no resilience4cata module on the class path, so the same beans unprotected). The four images start in turn, 10 times each. Startup is the time from starting the process to the first answered `GET /stock/abc`, a call through a retry and a circuit breaker in the applications with the library. RSS is measured with `ps` right after that call, and again after 2000 requests from 8 threads over five endpoints. GraalVM CE for JDK 25.0.2, `ubuntu-24.04` runner (x86, 4 CPUs), Spring Boot 4.1.2, Micronaut platform 5.2.4. Medians, with the range of the 10 runs:

| Image | Size | Startup | RSS after start | RSS after load |
|---|---:|---:|---:|---:|
| Spring Boot | 91.6 MB | 78 ms (73–129) | 122.5 MB | 149.8 MB (145.2–149.9) |
| Spring Boot without resilience4cata | 89.7 MB | 67 ms (64–81) | 113.4 MB | 139.2 MB (139.1–139.3) |
| Micronaut | 79.3 MB | 32 ms (28–37) | 86.9 MB | 134.2 MB (133.6–134.7) |
| Micronaut without resilience4cata | 77.3 MB | 27 ms (25–34) | 82.5 MB | 131.1 MB (130.9–131.6) |

The difference, with minus without: **+1.9 MB of image** in both; **+11 ms (Spring Boot) and +5 ms (Micronaut) of startup**; **+9.1 and +4.4 MB of RSS after start, +10.6 and +3.1 MB after the load**. The difference covers everything the applications with the library have: core, config, the framework integration, the Micrometer binding, the reactor module, the generated classes and the policies' state, and the work of the first call (the registry's instances, the configuration read from YAML). Where the extra RSS goes was not analyzed. The numbers are for these small applications; a larger application adds its own classes to both sides, so the library's share of it is smaller. The RSS barely varies between runs, the startup by a few milliseconds.

## Call counts and latency, 1.4.0 (2026-12-05, AWS Graviton3) :id=call-metrics

`recordCalls` and `recordLatency` ([design](design.md#call-metrics)), measured with `infra/bench.sh` on 8 `c7g.xlarge` machines (JDK 21; the calibration benchmark spread 0.3 % between them), `main` (`cda7ee0`) against the change (`f4ec1da`). `CallStatsBenchmark` runs the same successful call through a circuit breaker, a retry (first attempt succeeds) and a timeout with both keys off, with `recordCalls`, and with `recordLatency`. ns/op:

| | Off | `recordCalls` | `recordLatency` |
|---|---:|---:|---:|
| Circuit breaker, 1 / 4 threads | 1.9 / 1.9 | 12.3 / 12.9 | 89.1 / 95.0 |
| Retry, 1 / 4 threads | 1.3 / 1.3 | 12.2 / 13.0 | 89.0 / 98.1 |
| Timeout, 1 / 4 threads | 22.6 / 22.7 | 30.9 / 34.7 | 106.0 / 111.9 |

- **Off, nothing changes**: against `main`, breaker success 1.8 → 1.8 ns, retry success 1.4 → 1.3 ns, a retried call 6.8 → 6.6 ns, four retried services 3.9 → 3.9 ns, timeout 21.9 → 22.4 ns, and the async breaker, retry and timeout within 4 %, with 1 and 4 threads; the same B/op (0 synchronous, 24 and 48 async).
- **Counting costs about 11 ns per call**, with 1 or 4 threads: one striped add, no clock read, nothing allocated. A breaker that counts still skips its window on successes while it has no failures (its quiet state).
- **Latency costs about 87 ns more**: two clock reads per call. For scale, the breaker with a time window, which reads the clock once per call, costs 60 ns on these machines. Hence the two keys: counting never pays for the clock.
- For comparison, on the same machines: Resilience4j's circuit breaker, which times every call, 135 ns (1 thread) and 1613 ns (4 threads); its retry, which counts every call, 22.9 ns.
- Locally on an Apple M1 the clock is dearer under contention: `recordLatency` cost about 340 ns per call with 4 threads (retry and timeout).

## Attempt counts, 1.4.0 (2026-12-16, AWS Graviton3) :id=attempt-metrics

`recordAttempts` ([design](design.md#attempt-metrics)), measured with `infra/bench.sh` on 14 `c7g.xlarge` machines (JDK 21, 6 forks; the calibration benchmark spread 0.3 % between them), `main` (`e496dbc`) against the change (`90c6795`). `CallStatsBenchmark` runs a retry (3 attempts, no delay) with every key off, with `recordCalls`, with `recordLatency`, with `recordAttempts` alone, and with `recordAttempts` and `recordLatency`: a call whose first attempt succeeds, in generated code and in a `Pipeline`, and a call whose first attempt fails (`retryOnce`). ns/op with 1 / 4 threads, 0 B/op in every case:

| | Off | `recordCalls` | `recordLatency` | `recordAttempts` | `recordAttempts` + `recordLatency` |
|---|---:|---:|---:|---:|---:|
| First attempt succeeds | 1.3 / 1.3 | 12.3 / 13.9 | 87.2 / 93.2 | 12.5 / 14.0 | 108.4 / 112.8 |
| The same, `Pipeline` | 2.1 / 2.1 | 12.7 / 13.8 | 87.5 / 93.7 | 13.1 / 16.6 | 108.8 / 113.2 |
| Second attempt succeeds | 7.1 / 7.0 | 20.8 / 28.1 | 94.0 / 103.1 | 40.5 / 47.0 ± 6.1 | 203.0 / 228.5 |

- **Counting attempts costs what counting calls costs:** one striped add per attempt, about 11 ns, and no clock read. A call that retries once makes two adds.
- **Timing them shares the call's clock reads** when the first attempt succeeds (about 21 ns more than `recordLatency`, for the attempt's two adds), and adds two clock reads per retried attempt, the end of the one and the start of the next: about 109 ns more on these machines for a call that retries once.
- **Off, against `main`:** a retry whose first attempt succeeds 1.3 → 1.3 ns, in a pipeline with a circuit breaker 3.3 → 3.4 ns, generated 2.2 → 2.3 ns, four policies 59.5 → 59.5 ns, the async retry 8.8 → 8.5 ns, the async stack 68.5 → 67.9 ns, with the same bytes per call (0 synchronous, 24 B and 128 B async). A call that retries once, which now carries the attempt's start through the loop, 7.0 → 7.3 ns with one thread and 7.1 → 7.7 ns with four (the subclass style 6.0 → 6.2 and 6.4 ns).
- **The six-policy stacks** (`PipelineBenchmark.*All`, one thread) measured 74 ns on `main` in every fork, and on the change 74 ns in some forks and 80 ns in most. The compiled code of `Pipeline.execute` and `Pipeline.retrying` has the same size in both (3032 and 2904 bytes, Apple M1): it is above C2's `InlineSmallCode`, so whether the benchmark's loop inlines them depends on whether it is compiled before them, and on these machines the change's forks mostly lost that race. With four threads, and with the policies in another order, the two are within the error.

## The async retry's already-done shortcut, 1.4.0 (2026-12-06 Apple M1, 2026-12-07 AWS Graviton3) :id=async-retry-done

The CI allocation gate sometimes failed on `AsyncBenchmark.resilience4cataStack`: 208 B in every fork instead of 152, on pull requests that did not touch the runtime. The 56 B were the asynchronous retry's per-call state (`AsyncAttempts`), created even when the first attempt had already succeeded; it stayed off the heap only when the JIT inlined the stage's `whenComplete`, which some forks on GitHub's two-core x86 runners did not. The other policies already answered an already-done stage with a completed copy ([0.11.0](#flux-and-done-stages)); from 1.4.0 the retry does too, when it has no classifier, so nothing is left to the JIT. With escape analysis turned off the stack measures 160 B instead of 240.

Measured on an Apple M1 (JDK 21), base → new, ns/op with 1 / 4 threads (3 forks; 5 for the stack with 4 threads), or with 1 thread and one fork for Reactor (bytes on one thread):

| Benchmark | Base | New |
|---|---:|---:|
| `AsyncBenchmark` retry | 19.1 / 24.5 (48 B) | **9.7 / 16.0** (24 B) |
| `AsyncBenchmark` stack | 77.7 / 346.8 ± 2.8 (152 B) | 75.0 / 348.8 ± 2.9 (**112 B**) |
| `ReactorBenchmark` retry | 80.1 ± 2.3 (224 B) | 70.0 ± 15.6 (**176 B**) |
| `ReactorBenchmark` stack | 144.6 ± 4.5 (376 B) | **131.7 ± 6.9** (296 B) |
| `FluxBenchmark` retry | 154.2 ± 6.5 (392 B) | 158.9 ± 8.5 (**288 B**) |
| `FluxBenchmark` stack | 473.9 ± 130.8 (512 B) | 448.9 ± 7.4 (**408 B**) |

Measured again with `infra/bench.sh` on 12 `c7g.xlarge` machines (AWS Graviton3, JDK 21; the calibration benchmark spread 0.3 % between them), `f481e81` (`main` before the change) against `d283054` (`main` with it; it also has the twelve pull requests merged after it, #218 to #228; of them only #218 changed `RetryPolicy`, moving the backoff arithmetic into a shared method that a call whose first attempt succeeds does not run, and none changed the `reactor` module), 3 forks, ns/op with 1 / 4 threads (bytes per call):

| Benchmark | Base | New |
|---|---:|---:|
| `AsyncBenchmark` retry | 25.2 / 26.0 (48 B) | **8.8 / 9.2** (24 B) |
| `AsyncBenchmark` stack | 88.9 / 384.4 ± 63.5 (152 B) | **68.2** / 351.2 ± 40.6 (**128 B**) |
| `ReactorBenchmark` retry | 129.4 / 126.2 ± 6.4 (200 B) | **112.1 / 113.1** (**176 B**) |
| `ReactorBenchmark` stack | 199.1 / 503.5 ± 49.5 (339–376 B) | **172.4 ± 5.9** / 529.1 ± 13.0 (280–296 B) |
| `FluxBenchmark` retry | 260.3 ± 15.5 / 226.8 ± 42.1 (328–392 B) | **222.4 / 190.2 ± 9.9** (275–288 B) |
| `FluxBenchmark` stack | 758.6 ± 9.1 / 872.9 ± 23.5 (483–512 B) | **703.8** / 851.2 ± 17.7 (395–408 B) |

- **The retry is about three times as fast** on Graviton3 (twice on the M1) when the first attempt has already succeeded, and allocates one future instead of two.
- **The stack and the `Mono` and `Flux` methods** allocate 24-104 B less per call, and on Graviton3 take 7-15 % less on one thread. With four threads the stacks stay within the error.
- **The allocation budgets** of the `Mono` and `Flux` retry and stack went down to the highest fork measured on Graviton3, on the M1 and in 12 runs of the CI gate (36 forks): `ReactorBenchmark` retry 280 → 200 B and stack 424 → 296 B, `FluxBenchmark` retry 392 → 312 B and stack 512 → 432 B.
- A first attempt that is still pending, or a retry with a classifier, takes the path of before.

## Event history, 1.4.0 (2026-12-06 Apple M1, 2026-12-07 AWS Graviton3) :id=event-history

`EventHistoryBenchmark`: a retry whose first attempt fails, which publishes one `Retry.Retrying` event per call, with
no listener, with a listener that does nothing, and with an [`EventHistory`](guides/observability.md#history) of 100
events per instance. The registry is shared, so every thread writes to the same instance's ring: with 4 threads they
contend for its counter, the worst case. Resilience4j 2.4.0 runs the same retry (3 attempts, no wait, shared by every
thread) with no consumer and with a `CircularEventConsumer` of 100 events, the buffer its Spring Boot starter attaches
to every instance for the actuator's event endpoints; it publishes two events per call here (the retry and the success
after it), and its `Thread.sleep(0)` between attempts is replaced with a no-op, as in the [retry](#retry-single-thread-2026-10-23)
section. 3 forks, `-prof gc`, ns/op. AWS Graviton3: 10 `c7g.xlarge` machines (Linux, JDK 21, `infra/bench.sh`,
`c5ffd55`; the calibration benchmark spread 0.6 % between them). Apple M1: macOS, JDK 21, resilience4cata only:

| Listener | Graviton3, 1 thread | Graviton3, 4 threads | M1, 1 thread | M1, 4 threads | Allocated |
|---|---:|---:|---:|---:|---:|
| resilience4cata, none | 6.9 ± 0.3 | 6.8 ± 0.2 | 7.0 ± 0.4 | 13.1 ± 2.4 | 0 B |
| resilience4cata, empty | 40.0 ± 0.1 | 40.8 ± 1.0 | 27.6 ± 0.6 | 174.9 ± 4.2 | 0 B |
| resilience4cata, `EventHistory` | **79.6 ± 0.4** | **217.4 ± 26.2** | 43.0 ± 2.3 | 250.9 ± 5.2 | **40 B** |
| Resilience4j, none | 62.5 ± 0.4 | 100.4 ± 39.1 | — | — | 16 B |
| Resilience4j, `CircularEventConsumer` | 422.9 ± 8.1 | 2,479.8 ± 214.6 | — | — | 408–447 B |

- **Any listener** costs the event and a clock read, on failure paths only; with an empty listener the JIT removes
  the event itself. On Linux that cost is the same with four threads as with one. On macOS it is not, because
  `System.nanoTime()` serializes its callers there ([time-based window](#circuit-breaker-time-based-window-2026-10-23)):
  a plain loop of `nanoTime` calls measured 21 ns on one thread and 161 ns with four on this M1, and 32 and 34 ns in
  Linux on the same machine (Docker, Temurin 21, 4 CPUs).
- **The history adds**, on Graviton3, 40 ns on one thread and 155 to 177 ns with four threads failing at once on the
  same instance, where they contend for its ring's counter (three runs measured the whole call at 196.2, 207.9 and
  217.4 ns); and the event it keeps (40 B for a `Retrying`). Threads that fail on different instances write to
  different rings. A successful call publishes nothing and pays nothing.
- **Against Resilience4j's buffer**, a failed and retried call with the history costs about a fifth of the time on
  one thread (79.6 against 422.9 ns), about a tenth with four threads on one instance (217.4 against 2,479.8 ns),
  and a tenth of the bytes. Resilience4j's events carry a `ZonedDateTime`, and its buffer is a queue behind a `StampedLock`.

## 1.4.0 against 1.3.0 and Resilience4j 2.4.0 (2026-12-07, AWS Graviton3) :id=release-1-4

Every benchmark, run by `infra/bench.sh v1.3.0 1a27ffe` on 19 `c7g.xlarge` machines (JDK 21; the calibration benchmark spread 0.5 % between them): 488 benchmark and thread-count units, 3 forks each, both versions on the same machine. `1a27ffe` is `main` after #229 plus `ContextPropagationBenchmark`. Two regressions it found were fixed before the release and measured again (below).

**Against 1.3.0**, what changed beyond the error and by 5 % or more:

| | Threads | 1.3.0 | 1.4.0 |
|---|---:|---:|---:|
| Async retry, first attempt already done | 1 | 24.9 ns, 48 B | **8.8 ns**, 24 B |
| Async retry + breaker + timeout + bulkhead | 1 | 88.0 ns, 152 B | **68.0 ns**, 128 B |
| `Mono` retry | 1 | 128.9 ns, 216 B | **111.8 ns**, 176 B |
| `Mono` retry + breaker + timeout + bulkhead | 1 | 197.6 ns, 357 B | **172.3 ns**, 280 B |
| `Flux` retry | 1 | 259.1 ns, 392 B | **226.5 ns**, 288 B |
| `Flux` retry + breaker + timeout + bulkhead | 1 | 756.2 ns, 512 B | **703.7 ns**, 408 B |
| `Flux` bulkhead | 4 | 605.8 ns | **487.2 ns** |

- **A retry with a budget, 3.5 → 4.0 ns** with one and four threads: since call counts, its start read two more fields. Fixed in #230 (4.1 → 3.5 ns against `main`, 8 machines).
- **The rate limiter with four threads, slower since 1.1.0** (1.3.0 had it too): fixed and measured in [the rate limiter under contention](#rate-limiter-clock-first).
- **The breaker failing one call in 100, four threads, 62.5 → 71.7 ns**: measured again with 10 forks each, 67.4 ± 1.8 against 69.4 ± 2.0 ns, within the error; the shared window cursor makes this row noisy (forks from 63 to 79 ns).
- Changes under 0.2 ns (`Pipeline` with a capturing lambda, Micronaut's open breaker, +6 %) are noise: the `baseline` methods, which do not touch the library, moved from −12 % to +19 % at that scale.

**Against Resilience4j 2.4.0**: of 152 pairs (the same scenario and thread count in both libraries), resilience4cata was faster in 147. The five others were the rate limiter with four threads (synchronous, async, `Mono`, `Flux`, Quarkus), the regression above; measured again after its fix, synchronous 184 against 268 ns, async 275 against 352 ns, `Mono` 398 against 689 ns. `Flux` and Quarkus were not measured again. Some rows, ns and bytes per call:

| Scenario | Threads | resilience4cata | Resilience4j 2.4.0 |
|---|---:|---:|---:|
| Retry, first attempt succeeds | 1 | **1.3 ns**, 0 B | 22.9 ns, 0 B |
| Retry, fails once (Resilience4j without its `sleep(0)`) | 1 | **6.7 ns**, 0 B | 62.7 ns, 16 B |
| Circuit breaker, every call succeeds (`SYNCHRONIZED`) | 1 | **1.9 ns**, 0 B | 90.5 ns, 0 B |
| Circuit breaker, every call succeeds (`SYNCHRONIZED`) | 4 | **1.9 ns**, 0 B | 840.9 ns, 2 B |
| Circuit breaker, one call in ten fails (`SYNCHRONIZED`) | 4 | **238.5 ns**, 0 B | 881.2 ns, 2 B |
| Circuit breaker, open | 1 | **2.2 ns**, 0 B | 299.2 ns, 568 B |
| Bulkhead, full | 1 | **2.3 ns**, 0 B | 136.4 ns, 416 B |
| Sync timeout (Resilience4j: `TimeLimiter` + executor) | 1 | **22.6 ns**, 0 B | 8463.1 ns, 176 B |
| Async timeout, stage already done | 1 | **8.7 ns**, 24 B | 589.9 ns, 163 B |
| Hedge, first attempt in time | 1 | **183.3 ns**, 224 B | 3573.6 ns, 1537 B |
| Spring bean, retry + breaker + rate limiter + bulkhead | 1 | **59.3 ns**, 0 B | 6086.9 ns, 6270 B |
| Micronaut bean, the same four | 1 | **59.5 ns**, 0 B | 1079.2 ns, 1243 B |

- The closest: a bulkhead with free slots on one thread (17.3 against 20.0 ns), a rate limiter around a `Flux` on one thread (228.2 against 232.9 ns), and a hedge that fires (1059.6 against 1066.9 µs, where the hedge delay is most of the time).
- Reactive and async paths allocate in both libraries; around a `Flux`, resilience4cata's bulkhead, breaker and rate limiter allocate 16 to 77 B more per stream than Resilience4j's.

**Context propagation** (`ContextPropagationBenchmark`): a thread-local value carried to another thread, without and with a context propagator. Each library moves the work where it does: resilience4cata starts the second attempt of an async retry on a new virtual thread, Resilience4j runs the supplier in a `ThreadPoolBulkhead` of four threads, the policy its `ContextPropagator` applies to. The totals are not comparable; what the propagator adds is.

| | Threads | resilience4cata | Resilience4j 2.4.0 |
|---|---:|---:|---:|
| No propagator | 1 | 6846 ± 526 ns, 1531 B | 8896 ± 123 ns, 472 B |
| With a propagator | 1 | 7184 ± 613 ns, 1614 B | 8917 ± 160 ns, 632 B |
| No propagator | 4 | 8423 ± 240 ns, 1501 B | 10069 ± 118 ns, 449 B |
| With a propagator | 4 | 8813 ± 224 ns, 1581 B | 10683 ± 88 ns, 617 B |

- **What the propagator adds**: with one thread, within the error in both (+338 ± 1139 ns, +21 ± 283 ns); with four, 390 ns in resilience4cata and 614 ns in Resilience4j. In bytes, 80 to 83 B against 160 to 168 B.
- The thread hand-off dominates in both libraries: a propagator is not where the time goes.

## The rate limiter under contention, 1.4.0 (2026-12-07, AWS Graviton3) :id=rate-limiter-clock-first

The full 1.3.0 → 1.4 run timed the rate limiter with four threads at 470 to 550 ns per call, with scattered forks, where [the review fixes](#review-fixes) had measured 183.6 ns. Two runs with `infra/bench.sh` on 4 `c7g.xlarge` machines (calibration spread 0.2 % and 0.4 %), 10 forks, four threads, ns/op.

Before and after `80945d9` (1.1.0), which made the rate limiter read its state (`tat`) before the clock:

| | `189ddfe` | `80945d9` |
|---|---:|---:|
| Permits free | 183.9 (forks 183 to 184) | 592.4 (forks 261 to 1240) |
| Async, permits free | 284.5 | 1456.1 |
| Exhausted, every call rejected | 34.9 | 34.0 |
| Resilience4j 2.4.0, permits free | 275.7 | 267.5 |

`main` (`341f4d6`) against the fix (`a08af38`):

| | `main` | fix | Resilience4j 2.4.0 (`main` / fix run) |
|---|---:|---:|---:|
| Permits free | 513.3 (forks 195 to 2243) | **184.1** (forks 183 to 186) | 269.9 / 268.3 |
| Async, permits free | 1207.7 | **274.8** | 355.1 / 352.2 |
| `Mono`, permits free | 1024.2 | **397.5** | 634.9 / 689.1 |
| Exhausted, every call rejected | 34.0 | 68.1 | — |

- **The cause.** `80945d9` read `tat` before the clock, so that a permit another thread took after the clock read was not judged with that older time, which gave a wait too long and a needless rejection with `maxWait = 0` (found by `RateLimiterLincheckTest`). The clock read, about 34 ns here, then sat between reading `tat` and the compare-and-set, so four threads lost it far more often, and each loss parks. The async path, which retries at once, also read the clock again after every lost race.
- **The fix.** The clock is read first again. A free permit is taken with that time, since an older time can only make a wait look longer. Before a wait or a rejection the clock is read again, after `tat`, so `RateLimiterLincheckTest` keeps its exact specification. An async call that lost the race reads only `tat` again, as in 1.0.
- **What it costs: a rejection reads the clock twice**, 34 → 68 ns with one and with four threads. Resilience4j rejects in 274 ns on one thread and 1623 ns with four (`RateLimiterBenchmark.resilience4jExhausted` in the full 1.3.0 → 1.4 run of the same day, on 19 machines).
- **Tried and dropped:** reading `tat` twice around one clock read (the rejection stays at 34 ns): 354 ns with four threads and permits free, and the async path still at about 1270 ns.
- **Why no one saw it:** the allocation gate checks bytes, not time, and no run between 1.1.0 and 1.4 timed the rate limiter with four threads.
- With one thread, every other row is within 3 %.

## The integrations' context propagators, 1.4.0 (2026-12-12, AWS Graviton3) :id=context-defaults

Whether Spring Boot, Micronaut and Quarkus should register a context propagator on their own (`ContextPropagationBenchmark`). Two cases: an async retry whose first attempt fails, so the second starts on another thread, and one whose first attempt succeeds. The retry captures when the call starts, before it knows which, so the second case is what a propagator costs every asynchronous call. The Micrometer propagator carries one value through a `ContextRegistry` that knows only it; Micronaut's carries one element. AWS `c7g.xlarge` (Graviton3), JDK 21, 3 forks, through `infra/bench.sh` on one commit: each benchmark ran twice, back to back on the same machine, and the table gives the second run; ns/op and B/op:

| Propagator | Retried on another thread, 1 / 4 threads | Succeeds at once, 1 / 4 threads |
|---|---:|---:|
| none | 7153 ± 539 / 8509 ± 172 ns (1549 / 1501 B) | 13.1 ± 0.1 / 14.0 ± 0.5 ns (24 B) |
| Hand-written (one thread-local) | 7383 ± 496 / 8893 ± 211 ns (1642 / 1581 B) | 19.5 ± 1.4 / 20.5 ± 1.6 ns (24 B) |
| Micronaut `PropagatedContext` | 7147 ± 622 / 8724 ± 135 ns (1662 / 1595 B) | 19.0 ± 0.7 / 21.9 ± 1.5 ns (24 B) |
| `MicrometerContextPropagator` | 7935 ± 886 / 9219 ± 381 ns (1994 / 1934 B) | **82.9 ± 4.2 / 78.0 ± 8.4 ns** (**232 / 205 B**) |
| `OpenTelemetryContextPropagator` | 8719 ± 495 / 8960 ± 182 ns (1682 / 1614 B) | 22.2 ± 0.1 / 22.3 ± 2.0 ns (24 B) |

- **Micronaut's** costs what a hand-written one does: about 6 to 8 ns, nothing allocated, since its snapshot stays off the heap. It is on by default.
- **OpenTelemetry's** costs about 9 ns and allocates nothing either: its snapshot stays off the heap. Quarkus registers it by default.
- **Micrometer's** `captureAll()` builds a snapshot on every call: 5.6 to 6.3 times the time and 180 to 210 B more when the first attempt succeeds. That is why Spring Boot registers it only with `resilience4cata.spring.context-propagation.enabled=true` ([async methods](guides/async.md#context-frameworks)).
- Retried on another thread, the hand-off dominates: the hand-written and Micronaut propagators are within the error. Micrometer's and OpenTelemetry's add 0.8 to 1.6 µs on one thread and 5 to 8 % with four, in both runs; their bytes differ too.
- The first run of each benchmark is within 6 % of the second, except Micronaut's on a first attempt that succeeds with four threads (19.5 and 21.9 ns).

## Deadlines, 1.4.0 (2026-12-15, AWS Graviton3) :id=deadlines

What [deadlines](guides/deadlines.md) cost the policies that honor them (`DeadlineBenchmark`): a retry around a timeout, called synchronously and asynchronously, and a hedge, on calls that succeed at once. *No deadline in the JVM*: none was ever created, which is what an application that does not use deadlines pays. *A deadline used elsewhere*: the setup used one once, so the policies look for one on every call and find none. *Inside a deadline*: every call runs in `Deadline.call`, one hour long. AWS `c7g.xlarge` (Graviton3), JDK 21, through `infra/bench.sh`: base `cc618c2` (the first version), new `a310d06` (each thread keeps its deadline in a slot of its own, so installing and restoring one no longer stores into or removes from the thread-local; an asynchronous retry reads the deadline only when its first attempt has not succeeded). ns/op 1 / 4 threads, B/op on one thread; "was" is the base:

| Case | Sync retry + timeout | Async retry + timeout | Hedge |
|---|---:|---:|---:|
| no deadline in the JVM | 22.8 / 27.3 (0 B) | 25.1 / 26.1 (48 B) | 8.5 / 8.8 (24 B) |
| a deadline used elsewhere | 23.3 / 26.0 (0 B), was 34.1 / 31.0 | 31.9 / 33.2 (64 B), was 32.1 / 32.5 | 8.6 / 8.9 (24 B) |
| inside a deadline | 68.1 / 84.1 (16 B), was 131.2 / 191.3 (48 B) | 67.4 / 137.5 (64 B), was 145.9 / 167.4 (120 B) | 22.5 / 26.1 (24 B), was 77.2 / 83.1 (72 B) |
| `Deadline.call` alone | 7.7 / 8.6 (0 B), was 57.9 / 71.3 (32 B) | | |

- **Without deadlines, almost nothing changes.** `main` (`d22aaac`) against `cc618c2`, the existing benchmarks: within the error, except `RetryBenchmark.resilience4cataRetryOnce` 6.7 → 6.9 ns (1 thread) and 6.7 → 7.1 ns (4), and the asynchronous `AsyncBenchmark.resilience4cataTimeout` 8.8 → 9.2 ns and `resilience4cataRetry` 8.8 → 9.0 ns, on one thread. `cc618c2` against `a310d06`: `RetryBenchmark`, `TimeoutBenchmark` and the asynchronous retry, timeout and stack within the error.
- **The asynchronous fallback, `6f29929`.** On `a310d06`, an asynchronous `@Fallback` around a timeout cost 2.6 ns more than on `main` without any deadline, and a `Pipeline` with the same policies allocated 72 B in some forks and 96 B in others even with one thread: the timeout's read of the deadline made its asynchronous method too big for the JIT to inline it where it used to. Since `6f29929`, while no deadline was ever installed, the timeout runs its body from before deadlines behind a dispatcher small enough to be always inlined. Run `20261216-090030`, 6 forks, `main` with the two fallback benchmarks (`96da4c1`) against `6f29929` with them (`338c7d1`), ns/op 1 / 4 threads: `AsyncBenchmark.resilience4cataFallback` 34.2 → 35.0 (+0.8 ns) / 35.1 → 35.8, 72 B in every fork; `resilience4cataTimeout` 8.6 → 8.8 (+0.2 ns) / 8.9 → 9.2; `pipelineFallback` 34.8 → 35.0 / 38.8 → 39.0, at parity; `PipelineBenchmark.pipelineRetryCircuitBreaker` 3.2 / 3.3 on both. With four threads `pipelineFallback` allocates 96 B in two forks of six and 72 B in the others, on `main` as well. The `DeadlineBenchmark` table above was measured on `a310d06` and has not been run again on `6f29929`.
- **A deadline used elsewhere** costs a synchronous call nothing measurable any more (23.3 ns against 22.8 ns). An asynchronous retry around a timeout still pays about 7 ns and 16 B: the timeout must read the thread's deadline before it starts the call, to reject one whose deadline has passed, and with that read the retry's compiled asynchronous path goes over the JIT's size limit for inlining a compiled method (`InlineSmallCode`), so the lambda of the generated method that calls the timeout is allocated (16 B) instead of being scalar replaced. On an Apple M1 laptop, `-XX:InlineSmallCode=2700` brought it back to 48 B. A single asynchronous timeout or retry is not affected (`AsyncBenchmark`, above).
- **Inside a deadline**, the policies read the clock to work out the time left: 45 ns more than without on a synchronous call, 42 ns on an asynchronous one, 14 ns on a hedge, with one thread.

## A policy order for `Pipeline`, 1.4.0 (2026-12-15, AWS Graviton3) :id=pipeline-order

`Pipeline.Builder.order(...)` ([guide](guides/pipeline.md#changing-the-order)), measured with `infra/bench.sh` on 2 `c7g.xlarge` machines (JDK 21, `-prof gc`; the calibration benchmark spread 0.0 % between them), `main` (`d22aaac`) against the change (`e83779b`). `PipelineBenchmark`, success path; `*AllOrdered` has the same six policies as `*All` with the breaker moved outside the retry. ns/op with 1 / 4 threads; every row allocates 0 B/op:

| Benchmark | Threads | `main` | `order(...)` change |
|---|---:|---:|---:|
| `pipelineRetryCircuitBreaker` | 1 / 4 | 3.2 / 3.4 | 3.4 / 3.4 |
| `pipelineFour` | 1 / 4 | 59.8 / 341.0 ± 42.0 | 60.5 / 304.2 ± 20.8 |
| `pipelineAll` | 1 / 4 | 74.4 / 347.2 ± 27.1 | 74.1 / 485.1 ± 69.3 |
| `pipelinePolluted` | 1 / 4 | 8.5 / 8.6 | 8.6 / 8.8 |
| `generatedAll` | 1 / 4 | 74.5 / 423.6 ± 24.2 | 73.4 / 459.3 ± 38.1 |
| `pipelineAllOrdered` | 1 / 4 | — | 89.6 / 406.1 ± 72.6 |
| `generatedAllOrdered` | 1 / 4 | — | 72.9 / 450.8 ± 27.4 |

- **The default order runs the same code as before**: with 1 thread every pipeline row is within 0.2 ns or 2 %. With 4 threads `pipelineAll` measured 347 → 485 ns, with errors of ± 27 and ± 69 ns, while `pipelineFour` moved the other way (341 → 304 ns) and `generatedAll`, whose code the change does not touch, also rose 8 %: contention noise, not a cost of the change.
- **A changed order costs about 15 ns per call in a `Pipeline`** with 1 thread (89.6 ns against 74.1 ns for the same six policies in the default order). The ordered path goes through one general layer method per policy instead of the fixed chain the default order compiles to. Generated code pays nothing for the order: `generatedAllOrdered` 72.9 ns, `generatedAll` 73.4 ns.
- Nothing is allocated in any order.

## HTTP load test (2026-12-18, AWS Graviton3) :id=http-load-test

The sections above time one call through the policies, in nanoseconds. This one asks how much of that shows in an HTTP service, where a request also costs a network round trip, an HTTP server, an HTTP client and a framework. Fourteen services call a downstream stub through a retry, a circuit breaker, a timeout and a bulkhead with the same settings, under the same k6 load, each on its own machines.

**Services** (`loadtest/`, not published). Four ways to write the service, each without resilience (*baseline*), with resilience4cata and with Resilience4j 2.4.0, plus the framework's own fault tolerance where it has one:

| Framework | Server | resilience4cata | Resilience4j | Built in |
|---|---|---|---|---|
| Plain Java | JDK `HttpServer`, a virtual thread per request | `Resilient.of` on an annotated interface | core decorators | – |
| Spring Boot 4.2.0 | MVC on Tomcat, virtual threads | `resilience4cata-spring`, annotated class | `resilience4j-spring-boot4` (aspects) | – |
| Micronaut 4.10.24 | Netty, `@ExecuteOn(VIRTUAL)` | `resilience4cata-micronaut4`, annotated class | `resilience4j-micronaut` (interceptors) | `@CircuitBreaker` (micronaut-retry) |
| Quarkus 4.0.1 | Quarkus REST, `@RunOnVirtualThread` | the extension, annotated class | core decorators in a bean (no extension exists) | SmallRye Fault Tolerance |

Spring Boot 4 is the newest line both libraries support. Micronaut 4.10 rather than 5: `resilience4j-micronaut` is built for Micronaut 4, and Micronaut 5 needs Java 25, while every service here runs on the same JDK 21. Every service answers `GET /work` by calling the stub through the same code (`DownstreamClient`: the JDK `HttpClient`, HTTP/1.1, a 2 s backstop timeout), and answers 200, or 502 when the call failed, 503 when a policy rejected it and 504 when it timed out.

**Settings** (`Settings.java`, the same constants for every library; the Resilience4j properties files are checked against them by a test): retry 3 attempts with a fixed 5 ms delay, only on a failed downstream call or a timeout; circuit breaker with a count window of 50 calls, evaluated once full, opening at 50 % failures, open for 5 s, then 5 probes; timeout 100 ms per attempt; bulkhead of 100 concurrent calls without waiting. Every library nests them in that order (retry, breaker, timeout, bulkhead), its default.

**Fairness adjustments** (also in each service's Javadoc):

- Resilience4j's `TimeLimiter` only times a future. The core-API services submit each attempt to an executor of virtual threads and wait for it (`decorateFutureSupplier`, as its documentation shows); a timeout cancels the future, which interrupts the attempt and so cancels the HTTP exchange, as resilience4cata's interrupt does. The Spring Boot and Micronaut integrations apply `@TimeLimiter` only to a method returning a `CompletionStage` (Micronaut's would otherwise run a synchronous method on the common `ForkJoinPool`), so their method runs the call with `supplyAsync` on a virtual thread and the controller waits; cancelling that future does not interrupt the task, so after a timeout the exchange runs on until the stub answers.
- Resilience4j retries every exception by default and its breaker records a bulkhead rejection as a failure: its retry lists the two exceptions it retries, its breaker ignores `BulkheadFullException`, and its rejections have no stack trace (`writableStackTraceEnabled(false)`), as resilience4cata's.
- SmallRye Fault Tolerance: `skipOn = BulkheadException` for the same reason; in the half-open state it needs 5 consecutive successes and reopens at the first failure, where the others evaluate the rate of their 5 probes.
- Micronaut has only a retry and a circuit breaker, and its breaker has no window: one call that fails after its last retry opens it for 5 s. It has no timeout policy, so its HTTP client's request timeout is set to 100 ms instead, and no bulkhead. Its `throwWrappedException = true` makes an open circuit throw `CircuitOpenException`, so that a rejection can be told from a failed call.
- Observed, not adjusted: in `resilience4j-micronaut` a retried attempt does not pass through the inner interceptors again. With the stub answering in 300 ms, a call's first attempt timed out after 100 ms and its second answered 200 after about 430 ms in all (local check). So in that service only the first attempt of a call is timed, counted by the breaker and held in the bulkhead.
- The JDK HTTP server leaves Nagle's algorithm on, where Tomcat and Netty turn it off: the stub and the plain Java services run with `-Dsun.net.httpserver.nodelay=true`. Without it, a first run measured medians of 46 to 91 ms for every service whose path crossed a JDK server, against 2.5 ms with it; that run was discarded.

**Machines** (`infra/loadtest/`, driven by `infra/loadtest.sh`). One cell per service, three on-demand machines: the server (`c7g.xlarge`, 4 Graviton3 cores), the load generator (`c7g.2xlarge`, k6 2.4.0) and the stub (`c7g.xlarge`, a JDK HTTP server answering in 2 ms). Amazon Linux 2023, Amazon Corretto 21, the same JVM flags for every service: `-Xms2g -Xmx2g -XX:+UseG1GC -XX:+AlwaysPreTouch` and a flight recording with the default settings.

**Load** (`infra/loadtest/loadtest.js`), 10 minutes per cell, at a constant arrival rate of RATE requests per second, switching the stub's mode at each stage: 1 min warm-up; 2 min *healthy*; 2 min *degraded* (20 % of downstream calls fail, so the services retry); 1.5 min *incident* (every downstream call fails: the breakers open and reject); 1.5 min *slow* (the stub answers in 300 ms, beyond the timeout); then 2 min of `ramping-arrival-rate`, 10 s at RATE (for the breakers that the slow stage opened to close) and 8 steps of 13 s, for the highest rate a service sustains.

**Measured** per stage: the latency of every request whatever its status (k6), the rate achieved and the outcomes; the service's CPU time (user + system, sampled every second) per request; its allocation rate (the sum of JFR's allocation samples, which counts virtual threads too) and its GC pauses (JFR). The highest sustainable rate is the highest ramp step served at 95 % of its rate or more, with at most 1 % of non-200 answers and a p99 of at most 100 ms.

**Runs.** The account's On-Demand quota is 64 vCPUs, so 4 cells run at a time (16 vCPUs each) and the 14 cells take 4 batches, about 50 minutes, instead of running all at once: the cells of one run are up to 40 minutes and several machines apart. Two full runs, on the same code (`f1cc31f0`), at RATE 2000 requests per second with ramp steps of 3 000 to 26 000: run A in the order of the tables, run B in the reverse order, so that each cell met different batches. Every batch got its cluster placement group. The tables are run A; the last one puts the two runs side by side. A calibration run and a first full run before them were discarded: that one measured Nagle's algorithm in the JDK server (see the adjustments above).

Healthy stub (2 min, 240 000 requests):

| Service | p50 ms | p99 ms | p99.9 ms | 200 / 502 / 503 / 504 | CPU ms/req | MB/s | GC pause ms |
|---|---:|---:|---:|---:|---:|---:|---:|
| java-baseline | 2.44 | 2.58 | 3.16 | 240000 / 0 / 0 / 0 | 0.247 | 54.3 | 8.6 |
| java-cata | 2.41 | 2.53 | 3.32 | 239957 / 0 / 0 / 0 | 0.223 | 55.9 | 8.2 |
| java-r4j | 2.43 | 2.56 | 2.99 | 240001 / 0 / 0 / 0 | 0.243 | 56.4 | 7.5 |
| spring-baseline | 2.44 | 2.59 | 4.02 | 240000 / 1 / 0 / 0 | 0.274 | 55.4 | 13.3 |
| spring-cata | 2.43 | 2.57 | 3.32 | 240001 / 0 / 0 / 0 | 0.263 | 57.8 | 11.5 |
| spring-r4j | 2.60 | 2.84 | 3.39 | 240002 / 0 / 0 / 0 | 0.438 | 73.0 | 12.9 |
| micronaut-baseline | 2.41 | 2.53 | 3.61 | 239999 / 0 / 0 / 0 | 0.211 | 41.3 | 14.7 |
| micronaut-cata | 2.43 | 2.55 | 3.49 | 240000 / 0 / 0 / 0 | 0.233 | 41.8 | 6.9 |
| micronaut-r4j | 2.48 | 2.65 | 3.37 | 240001 / 1 / 0 / 0 | 0.321 | 49.8 | 11.1 |
| micronaut-builtin | 2.41 | 2.53 | 3.47 | 240001 / 0 / 0 / 0 | 0.216 | 47.7 | 7.4 |
| quarkus-baseline | 2.43 | 2.56 | 3.06 | 240000 / 1 / 0 / 0 | 0.236 | 45.7 | 9.2 |
| quarkus-cata | 2.42 | 2.55 | 3.35 | 240000 / 0 / 0 / 0 | 0.229 | 46.8 | 17.8 |
| quarkus-r4j | 2.43 | 2.55 | 3.50 | 240000 / 0 / 0 / 0 | 0.244 | 48.8 | 13.5 |
| quarkus-smallrye | 2.44 | 2.57 | 3.59 | 240001 / 0 / 0 / 0 | 0.243 | 50.4 | 19.0 |

Degraded stub, 20 % of downstream calls fail:

| Service | p50 ms | p99 ms | p99.9 ms | 200 / 502 / 503 / 504 | CPU ms/req | MB/s | GC pause ms |
|---|---:|---:|---:|---:|---:|---:|---:|
| java-baseline | 2.44 | 2.59 | 3.49 | 191840 / 48161 / 0 / 0 | 0.255 | 54.0 | 9.1 |
| java-cata | 2.40 | 17.09 | 17.22 | 218106 / 1866 / 20030 / 0 | 0.254 | 60.6 | 9.3 |
| java-r4j | 2.44 | 17.18 | 17.33 | 238110 / 1887 / 4 / 0 | 0.298 | 65.7 | 10.6 |
| spring-baseline | 2.44 | 2.59 | 3.42 | 192055 / 47946 / 0 / 0 | 0.274 | 55.6 | 15.8 |
| spring-cata | 2.44 | 17.16 | 17.31 | 237987 / 2009 / 6 / 0 | 0.305 | 65.6 | 10.9 |
| spring-r4j | 2.61 | 17.74 | 18.04 | 238009 / 1983 / 8 / 0 | 0.512 | 85.9 | 20.2 |
| micronaut-baseline | 2.41 | 2.53 | 3.15 | 191989 / 48012 / 0 / 0 | 0.215 | 41.4 | 15.4 |
| micronaut-cata | 2.44 | 17.16 | 17.29 | 238191 / 1803 / 7 / 0 | 0.283 | 49.7 | 7.1 |
| micronaut-r4j | 2.51 | 17.38 | 17.58 | 237937 / 2027 / 0 / 0 | 0.383 | 59.7 | 17.1 |
| micronaut-builtin | 0.13 | 2.43 | 9.89 | 3289 / 42 / 236670 / 0 | 0.064 | 14.4 | 1.9 |
| quarkus-baseline | 2.43 | 2.57 | 3.43 | 191898 / 48044 / 0 / 0 | 0.241 | 45.8 | 7.3 |
| quarkus-cata | 2.43 | 17.13 | 17.26 | 238068 / 1931 / 2 / 0 | 0.272 | 54.7 | 17.9 |
| quarkus-r4j | 2.45 | 17.23 | 17.39 | 238012 / 1984 / 5 / 0 | 0.307 | 57.5 | 21.2 |
| quarkus-smallrye | 2.48 | 17.29 | 17.46 | 238089 / 1908 / 5 / 0 | 0.319 | 59.7 | 23.5 |

Incident, every downstream call fails:

| Service | p50 ms | p99 ms | p99.9 ms | 200 / 502 / 503 / 504 | CPU ms/req | MB/s | GC pause ms |
|---|---:|---:|---:|---:|---:|---:|---:|
| java-baseline | 2.46 | 2.60 | 2.99 | 5 / 179996 / 0 / 0 | 0.257 | 54.1 | 6.5 |
| java-cata | 0.13 | 0.19 | 0.40 | 0 / 0 / 179999 / 0 | 0.052 | 20.9 | 1.4 |
| java-r4j | 0.14 | 0.23 | 0.46 | 0 / 0 / 180000 / 0 | 0.056 | 22.4 | 1.3 |
| spring-baseline | 2.45 | 2.60 | 3.50 | 6 / 179995 / 0 / 0 | 0.276 | 55.4 | 6.5 |
| spring-cata | 0.16 | 0.24 | 0.54 | 0 / 0 / 180001 / 0 | 0.104 | 22.0 | 1.6 |
| spring-r4j | 0.26 | 0.36 | 0.81 | 0 / 0 / 180000 / 0 | 0.204 | 37.7 | 3.3 |
| micronaut-baseline | 2.42 | 2.54 | 3.29 | 4 / 179998 / 0 / 0 | 0.222 | 41.6 | 11.6 |
| micronaut-cata | 0.13 | 0.19 | 0.50 | 0 / 0 / 179900 / 0 | 0.054 | 9.1 | 1.7 |
| micronaut-r4j | 0.15 | 0.22 | 0.87 | 0 / 106 / 179896 / 0 | 0.077 | 22.7 | 5.7 |
| micronaut-builtin | 0.13 | 0.20 | 0.61 | 0 / 122 / 179826 / 0 | 0.058 | 13.8 | 1.6 |
| quarkus-baseline | 2.45 | 2.59 | 3.25 | 5 / 179977 / 0 / 0 | 0.253 | 45.8 | 6.2 |
| quarkus-cata | 0.13 | 0.20 | 0.95 | 0 / 0 / 179981 / 0 | 0.054 | 12.9 | 3.4 |
| quarkus-r4j | 0.13 | 0.18 | 0.56 | 0 / 0 / 180001 / 0 | 0.057 | 14.6 | 1.8 |
| quarkus-smallrye | 0.14 | 0.21 | 0.54 | 0 / 0 / 180000 / 0 | 0.066 | 18.8 | 1.9 |

Slow stub, 300 ms per call:

| Service | p50 ms | p99 ms | p99.9 ms | 200 / 502 / 503 / 504 | CPU ms/req | MB/s | GC pause ms |
|---|---:|---:|---:|---:|---:|---:|---:|
| java-baseline | 300.45 | 300.62 | 305.48 | 178898 / 0 / 0 / 0 | 0.264 | 54.5 | 23.6 |
| java-cata | 0.12 | 0.18 | 0.40 | 0 / 0 / 180000 / 0 | 0.053 | 20.8 | 2.7 |
| java-r4j | 0.14 | 0.22 | 0.44 | 0 / 0 / 180001 / 0 | 0.052 | 22.4 | 3.0 |
| spring-baseline | 300.45 | 300.61 | 304.88 | 178883 / 0 / 0 / 0 | 0.274 | 56.4 | 36.2 |
| spring-cata | 0.16 | 0.24 | 0.49 | 0 / 0 / 180001 / 0 | 0.104 | 22.0 | 3.1 |
| spring-r4j | 0.25 | 0.36 | 0.74 | 0 / 0 / 180001 / 0 | 0.200 | 37.7 | 5.2 |
| micronaut-baseline | 300.43 | 300.58 | 303.13 | 178773 / 0 / 0 / 0 | 0.239 | 41.9 | 17.3 |
| micronaut-cata | 0.13 | 0.18 | 0.39 | 0 / 0 / 180001 / 0 | 0.053 | 9.0 | 0 |
| micronaut-r4j | 0.15 | 0.22 | 0.42 | 90 / 0 / 179910 / 0 | 0.075 | 22.6 | 1.9 |
| micronaut-builtin | 0.14 | 99.77 | 100.37 | 0 / 0 / 176368 / 3229 | 0.070 | 14.6 | 2.0 |
| quarkus-baseline | 300.44 | 300.60 | 304.04 | 178864 / 0 / 0 / 0 | 0.243 | 46.8 | 28.4 |
| quarkus-cata | 0.13 | 0.20 | 0.42 | 0 / 0 / 180000 / 0 | 0.053 | 12.9 | 1.7 |
| quarkus-r4j | 0.13 | 0.18 | 0.37 | 0 / 0 / 179999 / 0 | 0.055 | 14.6 | 2.0 |
| quarkus-smallrye | 0.14 | 0.21 | 0.50 | 0 / 0 / 179999 / 0 | 0.067 | 18.8 | 1.8 |

Ramp, the highest step served at 95 % of its rate or more with at most 1 % of non-200 answers and a p99 of at most 100 ms:

| Service | Sustainable rps | p99 ms at that step |
|---|---:|---:|
| java-baseline | 18000 | 5.01 |
| java-cata | 22000 | 5.29 |
| java-r4j | 18000 | 4.69 |
| spring-baseline | 18000 | 6.06 |
| spring-cata | 18000 | 5.29 |
| spring-r4j | 12000 | 4.69 |
| micronaut-baseline | 18000 | 4.42 |
| micronaut-cata | 18000 | 4.13 |
| micronaut-r4j | 18000 | 6.90 |
| micronaut-builtin | 18000 | 3.80 |
| quarkus-baseline | 18000 | 5.71 |
| quarkus-cata | 22000 | 5.14 |
| quarkus-r4j | 18000 | 4.43 |
| quarkus-smallrye | 18000 | 5.58 |

Run A / run B, the figures that move most between runs:

| Service | CPU ms/req healthy | CPU ms/req degraded | MB/s healthy | MB/s degraded | Sustainable rps |
|---|---:|---:|---:|---:|---:|
| java-baseline | 0.247 / 0.223 | 0.255 / 0.230 | 54.3 / 53.9 | 54.0 / 53.7 | 18000 / 18000 |
| java-cata | 0.223 / 0.258 | 0.254 / 0.309 | 55.9 / 54.8 | 60.6 / 63.0 | 22000 / 18000 |
| java-r4j | 0.243 / 0.256 | 0.298 / 0.313 | 56.4 / 56.8 | 65.7 / 65.0 | 18000 / 18000 |
| spring-baseline | 0.274 / 0.315 | 0.274 / 0.331 | 55.4 / 57.9 | 55.6 / 57.9 | 18000 / 18000 |
| spring-cata | 0.263 / 0.275 | 0.305 / 0.319 | 57.8 / 57.5 | 65.6 / 65.7 | 18000 / 18000 |
| spring-r4j | 0.438 / 0.374 | 0.512 / 0.431 | 73.0 / 69.9 | 85.9 / 82.0 | 12000 / 15000 |
| micronaut-baseline | 0.211 / 0.217 | 0.215 / 0.235 | 41.3 / 41.2 | 41.4 / 41.6 | 18000 / 22000 |
| micronaut-cata | 0.233 / 0.233 | 0.283 / 0.281 | 41.8 / 42.3 | 49.7 / 50.3 | 18000 / 18000 |
| micronaut-r4j | 0.321 / 0.281 | 0.383 / 0.339 | 49.8 / 49.1 | 59.7 / 59.0 | 18000 / 18000 |
| micronaut-builtin | 0.216 / 0.248 | 0.064 / 0.064 | 47.7 / 49.3 | 14.4 / 14.8 | 18000 / 15000 |
| quarkus-baseline | 0.236 / 0.254 | 0.241 / 0.256 | 45.7 / 46.6 | 45.8 / 46.6 | 18000 / 18000 |
| quarkus-cata | 0.229 / 0.230 | 0.272 / 0.289 | 46.8 / 46.6 | 54.7 / 54.8 | 22000 / 22000 |
| quarkus-r4j | 0.244 / 0.246 | 0.307 / 0.303 | 48.8 / 48.9 | 57.5 / 55.9 | 18000 / 22000 |
| quarkus-smallrye | 0.243 / 0.244 | 0.319 / 0.270 | 50.4 / 50.8 | 59.7 / 53.0 | 18000 / 12000 |

**Run C** (2026-12-19), the three Java cells alone and `java-cata` a second time on machines of its own, the same code and load, one batch:

| Service | healthy p50 / p99 ms | healthy CPU ms/req | healthy MB/s | degraded p99 ms | degraded 200 / 502 / 503 | degraded CPU ms/req | degraded MB/s |
|---|---:|---:|---:|---:|---:|---:|---:|
| java-baseline | 2.42 / 2.56 | 0.228 | 54.1 | 2.59 | 192244 / 47756 / 0 | 0.248 | 54.0 |
| java-cata | 2.42 / 2.56 | 0.234 | 55.1 | 17.15 | 238087 / 1907 / 7 | 0.282 | 63.2 |
| java-cata (2) | 2.41 / 2.54 | 0.228 | 54.6 | 17.15 | 238087 / 1901 / 13 | 0.291 | 62.3 |
| java-r4j | 2.45 / 2.59 | 0.266 | 57.1 | 17.27 | 238102 / 1895 / 2 | 0.318 | 66.4 |

No breaker opened in the degraded stage; the two `java-cata` cells differ by 0.006 ms of CPU per request when healthy and 0.009 ms when degraded, less than between runs A and B.

What the runs show:

- **A healthy request costs the same with or without resilience4cata.** The median is 2.4 to 2.5 ms and the p99 2.5 to 2.7 ms for every service but one, in both runs; the stub alone answers in 2 ms. CPU per request moves by up to 16 % between the two runs of the same service (`java-cata` 0.223 / 0.258 ms, `spring-baseline` 0.274 / 0.315 ms), as much as any gap between a service with resilience4cata and its baseline; allocation, steadier (within about 2.5 MB/s between runs), differs from the baseline by −0.4 to +2.4 MB/s, at most 1 200 bytes per request next to the baseline's 21 000 to 29 000. The tens of nanoseconds that the policies differ by in the sections above vanish next to 220 to 320 µs of CPU per request for the HTTP server, the HTTP client and the framework.
- **What does show is how an integration reaches the call.** `spring-r4j` and `micronaut-r4j` give the call a future of its own, the only way their `@TimeLimiter` applies: in both runs `spring-r4j` costs 0.06 to 0.16 ms more CPU per request than `spring-baseline` (+19 to +60 %) and allocates 12 to 18 MB/s more, with a median 0.04 to 0.16 ms higher, and `micronaut-r4j` 0.06 to 0.11 ms more CPU and 8 MB/s more. Resilience4j's core API (`java-r4j`, `quarkus-r4j`) and SmallRye Fault Tolerance stay within the noise of resilience4cata on CPU, with 0.5 to 4 MB/s more allocation.
- **With the stub failing, every service with a window-based breaker behaves alike.** Degraded: about 0.8 % of calls fail all three attempts (502), and the p99 becomes 17 ms (two retries). In run A `java-cata` also answered 20 030 requests with 503: its breaker opened twice for 5 s, which takes 25 failures among 50 attempts, at a 20 % failure rate; run B had 7 rejections, as every other service in both runs. It was chance, not a stall: no request of that stage took more than 23.5 ms, so no attempt timed out, and the flight recording shows no GC pause and no dip in CPU or in failures per second before either opening (at 240 s and 277 s; each closed after its 5 s). With attempts failing independently at 20 %, a count window of 50 sometimes holds 25 failures: fed the same random sequence, resilience4cata's window and Resilience4j 2.4.0's breaker open at the same attempts, 0.14 times per degraded stage on average (2 000 simulated stages of 300 000 attempts), so about 2.6 openings were to be expected over the 18 degraded stages of window-based breakers in runs A and B, and 2 were seen. The cause is the settings, a window of 50 at 50 % against a 20 % failure rate, shared by every library; a larger window would make it rarer. A run of the Java cells alone (run C, below) did not repeat it. Incident and slow: the breakers open within the first attempts and rejections take 0.13 to 0.26 ms. A rejection costs 0.05 to 0.08 ms of CPU everywhere except Spring Boot (0.10 to 0.12 ms with resilience4cata, 0.16 to 0.20 ms with Resilience4j), and allocates from 9 MB/s (`micronaut-cata`) to 38 MB/s (`spring-r4j`).
- **Micronaut's own breaker behaves differently, by design.** With no window, one call that fails three attempts opens it, and under the degraded stub that happens every few milliseconds: it rejected 98.6 % and 99.1 % of requests in the two runs, where the others served 99.2 %. In the slow stage its probes wait for the 100 ms client timeout (3 200 answers of 504, p99 100 ms), since it has no timeout policy to fail them sooner.
- **The ramp does not rank the services.** Every service sustains 12 000 to 22 000 requests per second, about what 4 cores give at 0.22 to 0.32 ms of CPU per request; the same service moved by one or two steps between runs (`quarkus-smallrye` 18 000 / 12 000, `micronaut-baseline` 18 000 / 22 000), and the steps are 3 000 to 4 000 apart. Past their limit, the services with a bulkhead reject the excess quickly (503) and the baselines fall behind the arrival rate, hence peaks near the ramp's 26 000 for the first and near 18 000 for the second; whether 26 000 is also near what one k6 machine can send was not measured.

### The cheap protected call (2026-12-20) :id=http-cheap-call

Behind a 2 ms downstream the policies vanish next to 220 to 320 µs of CPU per request. This run takes the downstream away to see whether they show when the protected call is cheap. The 12 services of the four frameworks (baseline, resilience4cata, Resilience4j; not the built-in ones) ran in two phases, one after the other in each cell, each with a fresh JVM:

- **local**: no downstream at all. With `DOWNSTREAM_URL=local` the protected method looks up one of 1 024 prebuilt strings in a `HashMap` at a random key and allocates nothing, behind the same retry, circuit breaker, timeout and bulkhead, so a request costs the HTTP server, the framework and the policies. The stub is idle.
- **zero**: the existing endpoint, the stub answering with no added latency.

The same machines, JVM flags, settings and code as above. Each phase runs `PROFILE=cheap` of `loadtest.js`: 45 s of warm-up, 90 s at a fixed rate (the table's *healthy* stage) and the 2-minute ramp (10 s at the fixed rate, then 8 steps of 13 s at 6 000, 10 000, 14 000, 18 000, 24 000, 30 000, 38 000 and 46 000 requests per second). The fixed rate is the same for every service of a framework and phase, below where the slowest of the three started to fail in a short calibration (four Resilience4j cells, ramps of 39 s): local 20 000 (plain Java and Spring Boot) and 32 000 (Micronaut and Quarkus); zero 12 000 (plain Java and Micronaut), 8 000 (Spring Boot) and 14 000 (Quarkus). `java-cata`, `java-r4j`, `spring-cata` and `spring-r4j` ran twice in the same run, on machines of their own, to show the noise. The local phase of the plain Java services first ran at 32 000, which proved beyond their limit at full length (p50 5 to 174 ms, tens of thousands of dropped arrivals, for the baseline too); that phase was run again at 20 000 in a separate run, and those are the figures below.

Local phase, no downstream:

| Service | rps | p50 / p99 / p99.9 ms | CPU ms/req | MB/s | GC pause ms | Sustainable rps |
|---|---:|---:|---:|---:|---:|---:|
| java-baseline | 19995 | 0.17 / 0.36 / 1.02 | 0.050 | 358.1 | 33.5 | 46000 |
| java-cata | 19997 | 0.16 / 0.33 / 0.75 | 0.051 | 377.9 | 36.0 | 46000 |
| java-cata (2) | 19997 | 0.16 / 0.35 / 1.01 | 0.052 | 380.8 | 37.8 | 46000 |
| java-r4j | 19986 | 0.18 / 0.48 / 1.87 | 0.077 | 410.1 | 35.9 | 46000 |
| spring-baseline | 19991 | 0.13 / 0.39 / 2.14 | 0.063 | 194.6 | 52.1 | 46000 |
| spring-cata | 19994 | 0.13 / 0.31 / 1.41 | 0.061 | 198.7 | 54.6 | 46000 |
| spring-cata (2) | 19994 | 0.12 / 0.29 / 1.19 | 0.058 | 200.3 | 49.2 | 46000 |
| spring-r4j | 19985 | 0.21 / 0.86 / 3.83 | 0.128 | 384.3 | 120.7 | 30000 |
| spring-r4j (2) | 19984 | 0.21 / 0.76 / 3.73 | 0.126 | 366.9 | 117.7 | 30000 |
| micronaut-baseline | 31986 | 0.12 / 0.28 / 2.29 | 0.040 | 143.2 | 38.2 | 46000 |
| micronaut-cata | 31987 | 0.12 / 0.28 / 1.98 | 0.041 | 148.3 | 18.5 | 46000 |
| micronaut-r4j | 31988 | 0.16 / 0.38 / 2.37 | 0.077 | 263.7 | 35.4 | 46000 |
| quarkus-baseline | 31987 | 0.13 / 0.34 / 1.86 | 0.041 | 205.4 | 30.5 | 46000 |
| quarkus-cata | 31991 | 0.13 / 0.31 / 2.28 | 0.044 | 212.7 | 31.8 | 46000 |
| quarkus-r4j | 31991 | 0.14 / 0.33 / 2.15 | 0.064 | 252.4 | 23.7 | 46000 |

Zero phase, the stub with no added latency:

| Service | rps | p50 / p99 / p99.9 ms | CPU ms/req | MB/s | GC pause ms | Sustainable rps |
|---|---:|---:|---:|---:|---:|---:|
| java-baseline | 11924 | 0.64 / 3.62 / 94.16 | 0.246 | 557.3 | 224.8 | 18000 |
| java-cata | 11998 | 0.48 / 1.55 / 3.53 | 0.223 | 437.3 | 57.9 | 18000 |
| java-cata (2) | 11997 | 0.44 / 1.29 / 3.70 | 0.220 | 426.9 | 63.5 | 18000 |
| java-r4j | 11995 | 0.49 / 1.99 / 7.18 | 0.232 | 462.2 | 68.0 | 18000 |
| java-r4j (2) | 11996 | 0.46 / 1.70 / 5.72 | 0.233 | 442.8 | 57.2 | 18000 |
| spring-baseline | 7997 | 0.48 / 1.51 / 5.31 | 0.286 | 229.0 | 70.3 | 18000 |
| spring-cata | 7997 | 0.41 / 0.66 / 2.35 | 0.257 | 223.8 | 38.7 | 18000 |
| spring-cata (2) | 7999 | 0.39 / 0.64 / 2.05 | 0.257 | 224.4 | 37.9 | 18000 |
| spring-r4j | 7998 | 0.56 / 1.18 / 4.30 | 0.342 | 281.3 | 73.0 | 14000 |
| spring-r4j (2) | 7998 | 0.52 / 1.02 / 3.61 | 0.333 | 293.7 | 61.0 | 14000 |
| micronaut-baseline | 11975 | 0.47 / 2.01 / 12.57 | 0.217 | 253.3 | 112.1 | 18000 |
| micronaut-cata | 11996 | 0.42 / 0.74 / 1.93 | 0.204 | 254.9 | 34.0 | 18000 |
| micronaut-r4j | 11999 | 0.50 / 1.01 / 2.61 | 0.242 | 290.1 | 43.1 | 18000 |
| quarkus-baseline | 13883 | 0.54 / 6.74 / 146.82 | 0.209 | 327.2 | 283.9 | 18000 |
| quarkus-cata | 13997 | 0.48 / 1.06 / 2.46 | 0.204 | 332.7 | 40.7 | 18000 |
| quarkus-r4j | 13995 | 0.45 / 0.92 / 2.51 | 0.203 | 346.2 | 45.1 | 24000 |

Every request of both fixed stages answered 200, except 16 and 64 rejections (503) in the two `spring-r4j` cells of the local phase and 94 in `java-r4j` of the zero phase.

What the cheap call shows:

- **With no downstream, resilience4cata still costs no CPU that can be told from noise.** A request costs 0.040 to 0.063 ms of CPU, five times less than behind the 2 ms stub, and the service with resilience4cata stays within −0.005 to +0.003 ms of its baseline; the two cells of the same service differ by 0.001 to 0.003 ms. Allocation rises by 0.15 to 0.3 KB per request in the frameworks and 1.0 to 1.1 KB in plain Java, p50 and p99 do not move.
- **Resilience4j now shows, in every framework.** It costs 0.023 to 0.027 ms more CPU per request than the baseline through its core API (`java-r4j`, `quarkus-r4j`, +54 to +56 %), 0.037 ms in Micronaut (+93 %) and 0.063 to 0.065 ms in Spring Boot (+100 to +103 %, both cells), against 0.003 ms between two cells of the same service, and below the 16 % that CPU moved between runs A and B above (0.008 ms at this cost); behind the 2 ms stub the core API stayed within the noise. It allocates 1.5 KB (Quarkus) to 8.6 to 9.5 KB (Spring Boot) more per request, and its p99 is higher in plain Java (0.48 against 0.33 to 0.36 ms), Spring Boot (0.76 to 0.86 against 0.29 to 0.39 ms) and Micronaut (0.38 against 0.28 ms), not in Quarkus. Tens of microseconds is far more than the tens of nanoseconds by which the policies differ in the sections above: the likeliest cause, not isolated by this run, is how Resilience4j applies a timeout, a future on another (virtual) thread for every call, which resilience4cata does not need.
- **Throughput separates only Spring Boot.** Every local service but `spring-r4j` sustained the ramp's last step, 46 000 requests per second (a peak of about 45 600 achieved): that is the load generator's limit, not the services'. `spring-r4j` sustained 30 000 in both cells, the others at least 46 000.
- **With a downstream call, even at 0 ms, the HTTP client dominates.** CPU rises to 0.20 to 0.34 ms per request. resilience4cata against Resilience4j: plain Java 0.220 to 0.223 against 0.232 to 0.233 ms (both repeated, about 5 %), Spring Boot 0.257 against 0.333 to 0.342 ms, Micronaut 0.204 against 0.242 ms, Quarkus 0.204 against 0.203 ms. Every service sustained 18 000 requests per second except `spring-r4j` (14 000, both cells) and `quarkus-r4j` (24 000, one cell; the steps are 4 000 to 6 000 apart).
- **The baselines of the zero phase had worse tails, unexplained.** `java-baseline`, `micronaut-baseline` and `quarkus-baseline` had p99.9 of 13 to 147 ms and 112 to 284 ms of GC pauses, where the services with resilience4cata had 2 to 4 ms and 34 to 64 ms; `java-baseline` also allocated about 10 KB more per request than `java-cata`, and dropped 6 885 arrivals; `spring-baseline` was milder (p99 1.51 against 0.64 to 0.66 ms). Each baseline ran once and the cause was not investigated, so this run does not show that the services with resilience are faster than without; their 0.005 to 0.03 ms less CPU there is within what that difference could explain.

## 1.4.0 against 1.3.0, before the release (2026-12-21, AWS Graviton3) :id=release-1-4-final

Every benchmark again, run by `infra/bench.sh v1.3.0 636d2a41` on 19 `c7g.xlarge` machines (JDK 21; the calibration benchmark spread 0.6 % between them): 536 benchmark and thread-count units, 3 forks each, both versions on the same machine. `636d2a41` is `main` with everything 1.4.0 adds since [the first full run](#release-1-4): deadlines, `@Timeout(total)`, attempt counts and the `Pipeline` order.

**Faster than 1.3.0**, beyond the error and by 5 % or more:

| | Threads | 1.3.0 | 1.4.0 |
|---|---:|---:|---:|
| Async retry, first attempt already done | 1 | 24.8 ns | **8.6 ns** |
| Async retry + breaker + timeout + bulkhead | 1 | 87.9 ns | **68.3 ns** |
| Async rate limiter | 4 | 1093.8 ns | **267.6 ns** |
| `Mono` retry | 1 | 140.7 ns | **115.9 ns** |
| `Mono` retry + breaker + timeout + bulkhead | 1 | 201.0 ns | **172.2 ns** |
| `Mono` rate limiter | 4 | 1128.2 ns | **381.9 ns** |
| `Flux` retry + breaker + timeout + bulkhead | 1 | 755.3 ns | **704.9 ns** |
| `Flux` rate limiter | 4 | 896.6 ns | **409.9 ns** |

**Slower than 1.3.0**, beyond the error:

- **A rejection by an exhausted rate limiter, 34 → 68 ns**, with one and four threads: the second clock read of [its fix](#rate-limiter-clock-first), as planned.
- **A call that fails once and is retried, 0.2 to 0.7 ns more**: 6.9 → 7.6 ns (`RetryBenchmark`, one thread), 6.0 → 6.3 ns in the subclass style, 6.1 → 6.3 ns in Spring Boot, 10.2 → 10.7 ns in Micronaut. The loop now carries the attempt's start, and `onFailure` and `pause` check whether attempts are counted ([attempt counts](#attempt-metrics)). The first attempt that succeeds costs what it did. On an Apple M1, Quarkus's bean measured 6.8 → 7.2 ns, the same 0.35 ns.
- **Quarkus's retried call, 6.2 → 9.5 ns on one thread**: on these machines only. The same generated code costs 0.2 ns more in Spring Boot, and 0.35 ns more in Quarkus on an Apple M1 (two runs of 2 forks, alternating the versions). Quarkus also moved from 4.0.0 to 4.0.2 between the two builds.
- **`Pipeline` with six policies (`pipelineAll`), 73.7 → 80.7 ns on one thread**: the inlining race described in [attempt counts](#attempt-metrics), which started with that change (74.2 → 81.3 ns between `e496dbc` and `a73cb014` on 2026-12-16). Generated code with the same policies is within the error (73.6 → 75.7 ± 3.5 ns), and on an Apple M1 `pipelineAll` measured 50.4 ns before that change and 50.3 ns after it (two runs of 2 forks each). Not fixed for 1.4.0: without a machine that reproduces it, a change would only move the race elsewhere.
- **An async timeout in the framework beans, 3.7 → 3.9 to 4.0 ns** (4.2 → 4.5 ns in Micronaut), and the sync timeout 22.2 → 23.0 ns on one thread. The timeout now also checks for a deadline, one static field read while none was ever opened; this run does not isolate whether that is the cause.
- With four threads, `pipelineFour`, `pipelineAll` and `generatedAll` rose 26 to 31 % with errors of up to ± 95 ns, while the same rows with one thread did not move: the contention noise already seen in [the pipeline order](#pipeline-order).

**Against Resilience4j 2.4.0**: every pair matched by name (the same class and thread count, `resilience4cataX` against `resilience4jX`), 142, was faster in resilience4cata. The closest: a waiting bulkhead with free slots on one thread (18.6 against 20.1 ns), a rate limiter around a `Flux` on one thread (227.0 against 234.2 ns), and a hedge that fires (1060.3 against 1067.5 µs, where the hedge delay is most of the time).

## Allocation gate

Timing on shared CI runners is noise, but bytes allocated per operation are not, so CI gates on them. `./gradlew :benchmark:allocationCheck` runs every benchmark listed in `benchmark/allocation-budgets.properties` with short settings in three forks (`-f 3 -wi 3 -w 200ms -i 3 -r 200ms -t 1 -prof gc`) and fails if the fork that allocates least reaches its budget + 1 B/op, or if a benchmark is missing from the results. Three forks because C2 decides once per JVM whether it scalar-replaces an object: a fork keeps the same bytes in every iteration, and the next one can allocate an object or two more. On the CI runner (x86), 21 runs of the one-fork gate measured `FluxBenchmark.resilience4cataPipelineStack` at 696, 728, 752 and 776 B and `resilience4cataTimeout` at 384 to 440 B, so the gate failed now and then on changes that allocate nothing; a longer warm-up put every fork on the higher value instead (Apple M1). An allocation the code starts making shows in every fork, so the lowest fork still catches it. The table shows every fork's bytes. It prints a table and writes `benchmark/build/jmh/allocation-report.md`; the `alloc-gate` workflow runs it on every PR. Adding a benchmark is one line: `<BenchmarkClass>.<method> = <bytes per op>`. A benchmark whose forks often split between two values can run in more: a line `extraForks.<BenchmarkClass>.<method> = <forks>` runs it again in that many forks (`allocationExtraForks`), and its lowest fork is taken from all of them. `AsyncBenchmark.pipelineFallback` runs in five: it measures 72 or 96 B, on 1.3.0's code too, and on the CI runner about four forks in ten land on 96 B, so the three forks once all did.

Budgets: 0 B/op for every sync success and rejection path (retry, circuit breaker count/time/open, rate limiter free/exhausted, bulkhead free/full/waiting, timeout, classifiers, generated code and `Pipeline` including `run` and a capturing lambda, subclass and wrapper). Async paths allocate their futures: 48 B for the retry; since 0.11.0, 24 B (a completed copy) for the circuit breaker, bulkhead, rate limiter, adaptive limit and timeout on a completed stage ([above](#flux-and-done-stages)), and 152 B for the four-policy stack (200 B before); and 200 B for a timeout on a pending stage (measured 191–192 B; the timer thread's shared work varies by a few bytes, and 8 B of slack is still less than one object per call). Measured locally on JDK 21 (Apple M1), 2026-10-24. `CircuitBreakerBenchmark.*Open` (breaker forced open, every call rejected) was added for the gate; Resilience4j gets `writableStackTraceEnabled(false)` there, for fairness.

## Soak test

A leak of a few bytes per call, or of one object per thread that ever made a call, does not show in a test that runs for seconds. `./gradlew :examples:soakTest -Psoak.duration=2h` (default 2 minutes) runs every policy, sync, async, `Mono` and `Flux`, plus a `Pipeline`, on real clocks. The load comes from platform threads and from new virtual threads. The backends answer, fail, answer too late or never answer, and one second in four is a storm of failures, so the breakers open and close all along. Some callers cancel. The heap is fixed at 512 MB, and about 60 times during the run the test samples:

- the heap after a full GC;
- the library's threads;
- the threads the timeout watchdog keeps scopes for;
- the timer tasks;
- the Micrometer meters, the OpenTelemetry series (both modules listen on the registry; OpenTelemetry exports every second through a periodic reader) and the registry instances.

It fails if:

- the lowest heap after GC in the last quarter of the run is more than 16 MB (`-Psoak.heapBudgetMb`) above the lowest one between 20% and 45% of it;
- a library thread or a registry instance appears after the warm-up, or a meter or an OpenTelemetry series belongs to no instance;
- once the load stops, OpenTelemetry and Micrometer have not counted the same events;
- once the load stops, a call, a timer task, a bulkhead or adaptive-limit slot, or the watchdog scope of a dead thread is left;
- a failure is unexpected, or Reactor drops an error. One case is counted but allowed: the caller's own `timeout` operator dropping an error that raced its cancel, which the Reactive Streams rules allow.

The report goes to `examples/build/soak/report.md`, with a heap dump when the heap grew. The `soak` workflow runs the test weekly for 2 hours on JDK 21 and 25, or by hand with a chosen duration, and copies the report into the job summary.

The test was checked by mutation, locally on JDK 21 (Apple M1, 8 CPUs), 2026-10-31:

- With a watchdog that never forgets dead threads, the test failed after one minute: the watchdog check failed (89,576 threads registered), and so did the heap check (22.7 → 46.5 MB).
- When every delayed async task was kept, the heap check failed after two minutes (50.8 → 158.0 MB).

### In the framework applications :id=soak-frameworks

A framework adds state of its own around the policies: request-scoped beans, its meter registry, its context propagation and its endpoints. `./gradlew :spring:soakTest`, `:micronaut:soakTest` and `:quarkus:it:soakTest` (`-Psoak.duration`, default 2 minutes) run a Spring Boot application (MVC on Tomcat, with virtual threads), a Micronaut one (Netty) and a Quarkus one (Quarkus REST) under HTTP load from 16 threads. Each serves the same operations: a retry around a breaker, a timeout inside a bulkhead, an async retry around a timeout, a rate limiter, and a request-scoped bean with an unnamed retry and a named breaker, so every request creates an instance. They all call a backend that answers, fails or answers too late, with a storm of failures one second in four.

Two requests in three carry a mark, which the application puts in its context: Micrometer's context propagation in Spring, the propagated context in Micronaut, OpenTelemetry's context in Quarkus. The backend checks that every attempt finds its own request's mark, including a retry on the library's thread, and finds none when the request carried none. Once a second the test also reads the health, `resilience4cata` and events endpoints (in Quarkus, health and metrics). The heap is fixed at 512 MB, and the test fails if:

- the heap after GC grows more than 32 MB (`-Psoak.heapBudgetMb`), compared as in the test above;
- a library thread or a policy instance appears after the warm-up, the `r4c.*` meters in the framework's registry grow by more than 8 (a meter appears with the first event of its kind), or the platform threads grow by more than 32;
- a call finds another request's mark, or a call is still in the backend once the load stops;
- an operation never answered or never failed, no breaker opened, no timeout fired, or an endpoint answered something other than 200 or 503.

The reports go to `build/soak/report.md` in each project. The `soak` workflow runs each application for an hour, weekly, next to the test above. Ten minutes per application, locally on JDK 21 (Micronaut on JDK 25), Apple M1 (8 CPUs), 2026-12-12:

| | Spring Boot 4.2.0 | Micronaut 5.2.25 | Quarkus 4.0.0 |
|---|---:|---:|---:|
| Calls | 3,739,880 | 3,635,082 | 3,609,919 |
| Marks compared | 3,355,262 | 3,275,023 | 3,241,335 |
| Heap after GC, 20–45% → last quarter | 29.4 → 26.5 MB | 19.7 → 19.3 MB | 83.3 → 81.7 MB |
| `r4c.*` meters, at most | 48 | 47 | 46 |
| Policy instances | 9 | 9 | 9 |
| Checks passed | all | all | all |

The test was checked by mutation on the Spring Boot application, two minutes each:

- With a backend that keeps 100 bytes of every call, the heap check failed (44.4 → 90.5 MB).
- With Spring's context propagation turned off, the mark check failed: 119,212 calls found no mark.
