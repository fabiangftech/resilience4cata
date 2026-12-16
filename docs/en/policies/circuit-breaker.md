# Circuit breaker

`@CircuitBreaker` stops calling a dependency that keeps failing, and lets a few probe calls through later to see whether it has recovered.

<div class="r4c-facts">

| Annotation | Position | Return types | Defaults |
|---|---|---|---|
| `@CircuitBreaker` | layer 3 of 7, inside Retry | sync, `CompletionStage`, `Mono`, `Flux` | window of 100 calls, opens at 50% failures after 100 calls, 60 s open, 10 probes, slow-call detection off |

</div>

**Use it when** a dependency can be down or overloaded for a while, and failing fast is better than piling up waiting calls, threads and retries on it.

**Don't use it when** failures are independent of each other (one bad input does not predict the next call), or when there is nothing useful to do while it is open. A breaker on rare calls (a few per hour) never sees enough calls to decide; lower `minimumCalls` or use a [time window](#attributes).

## Minimal example

<!-- compare:start -->
<!-- snippet: circuit-breaker-minimal -->
```java
import dev.resilience4cata.annotation.CircuitBreaker;

public interface PaymentGateway {

    @CircuitBreaker(name = "payments", windowSize = 10, minimumCalls = 10, failureRateThreshold = 50,
            waitInOpen = "30s", halfOpenCalls = 2)
    String charge(String orderId);
}
```
<!-- not-compiled: generated code, abridged -->
```java
public final class PaymentGateway$Resilient implements PaymentGateway {
    // …
    public PaymentGateway$Resilient(PaymentGateway delegate, dev.resilience4cata.ResilienceRegistry registry) {
        // …
        this.circuitBreaker0 = dev.resilience4cata.generated.Policies.circuitBreaker(registry, "dev.resilience4cata.examples.docs.circuitbreaker.PaymentGateway#charge(java.lang.String)", "payments", "", r4c$b -> {
            r4c$b.windowSize(10);
            r4c$b.minimumCalls(10);
            r4c$b.failureRateThreshold(50.0);
            r4c$b.waitInOpen(java.time.Duration.ofNanos(30000000000L));
            r4c$b.halfOpenCalls(2);
        }, false);
    }

    @Override
    public java.lang.String charge(java.lang.String p0) {
        final dev.resilience4cata.generated.CircuitBreakerPolicy r4c$cb = this.circuitBreaker0;
        final long r4c$token = r4c$cb.acquire();
        if (r4c$token < 0) {
            throw r4c$cb.rejection();
        }
        final long r4c$started = r4c$cb.startTimer();
        try {
            final java.lang.String r4c$result = this.delegate.charge(p0);
            r4c$cb.onSuccess(r4c$token, r4c$started);
            return r4c$result;
        } catch (java.lang.Throwable r4c$e) {
            r4c$cb.onFailure(r4c$token, r4c$started, r4c$e);
            throw r4c$e;
        }
    }
}
```
<!-- compare:end -->

Abridged: the real file uses fully qualified names.

This breaker looks at the last 10 calls. Once it has seen 10, it opens when 50% or more of them failed, rejects every call for 30 s, then lets 2 probe calls through: if fewer than 50% of them fail it closes, otherwise it opens again.

## From simple to complete :id=simple-to-complete

Three steps, each one building on the last: the defaults, values tuned for a real case, and the policy together with the ones it is usually combined with.

### 1. The defaults :id=step-defaults

A profile service is called on every page view. A bare annotation is enough to start:

<!-- snippet: circuit-breaker-step-1 -->
```java
@CircuitBreaker
String profile(String userId);
```

- **Its own breaker.** Without a `name`, each method gets a breaker of its own.
- **The last 100 calls**, and all 100 are needed before it judges: 99 failures in a row leave it closed.
- **It opens at 50% failures**, rejects every call for 60 s, then lets 10 probe calls through: if they go well, it closes.

### 2. Tuned for a real case :id=step-tuned

A recommendation service gets a few calls per second, sometimes slows down before it fails, and answers `IllegalArgumentException` for an unknown user, which says nothing about its health:

<!-- snippet: circuit-breaker-step-2 -->
```java
@CircuitBreaker(name = "recommendations", windowSize = 20, minimumCalls = 10, failureRateThreshold = 50,
        slowCallDuration = "2s", slowCallRateThreshold = 80, waitInOpen = "15s",
        ignoreOn = IllegalArgumentException.class)
List<String> recommendations(String userId);
```

- **Judged sooner.** The last 20 calls, from the 10th on: 5 failures out of 10 open it.
- **Slow calls count.** When 80% of the calls take 2 s or more it opens too, even though they all answered.
- **Bad input is ignored.** An `IllegalArgumentException` counts neither as a failure nor as a success.
- **A shorter pause.** It stays open 15 s before probing. The `name` gives it a short id for [configuration](../guides/configuration.md) and metrics.

### 3. With other policies :id=step-combined

A pricing service that sometimes hangs gets a timeout inside the breaker and a retry outside it:

<!-- snippet: circuit-breaker-step-3 -->
```java
@Retry(maxAttempts = 2, delay = "100ms")
@CircuitBreaker(name = "pricing", windowSize = 20, minimumCalls = 10, waitInOpen = "30s")
@Timeout("800ms")
long price(String sku);
```

- **A timeout is a failure.** The timeout is inside the breaker, so every attempt that hangs past 800 ms is recorded as one.
- **Every attempt counts.** The retry is outside, so the breaker records each attempt, not each call.
- **An open breaker stops the retry.** When an attempt opens the breaker, the next one is rejected with `CallNotPermittedException`, which a retry never retries: the call ends at once instead of waiting for nothing.

Add a fallback for a degraded answer ([With a fallback](#with-a-fallback)), and see [Combining policies](../guides/combining.md#circuit-breaker) for the same stack built step by step.

## How it behaves

<figure class="r4c-states" role="img" aria-label="CLOSED → OPEN: failure rate or slow-call rate ≥ threshold (after minimumCalls); OPEN → HALF_OPEN: first call after waitInOpen; HALF_OPEN → CLOSED: all probes done, rates below the thresholds; HALF_OPEN → OPEN: all probes done, rate ≥ threshold, or maxWaitInHalfOpen passed; from any state: forceOpen() → FORCED_OPEN, disable() → DISABLED; reset() → CLOSED">
<div class="cb-main">
<div class="cb-loop cb-loop--up"><span>all probes done, rate ≥ threshold,<br>or maxWaitInHalfOpen passed</span></div>
<div class="cb-state cb-closed"><i></i><b>CLOSED</b></div>
<div class="cb-edge"><span>failure rate or slow-call rate ≥ threshold<br>(after minimumCalls)</span></div>
<div class="cb-state cb-open"><i></i><b>OPEN</b></div>
<div class="cb-edge"><span>first call after waitInOpen</span></div>
<div class="cb-state cb-half"><i></i><b>HALF_OPEN</b></div>
<div class="cb-loop cb-loop--down"><span>all probes done,<br>rates below the thresholds</span></div>
</div>
<div class="cb-manual">
<div class="cb-state cb-forced"><i></i><b>FORCED_OPEN</b><small><code>forceOpen()</code> from any state</small></div>
<div class="cb-state cb-disabled"><i></i><b>DISABLED</b><small><code>disable()</code> from any state</small></div>
<p class="cb-reset"><code>reset()</code> → CLOSED</p>
</div>
</figure>

- **Closed.** Calls go through and their outcomes go into a sliding window. With `COUNT` (the default) the window holds the last `windowSize` calls; with `TIME` it holds the calls of the last `windowDuration`, in one-second buckets.
- **What counts as a failure.** A throwable that is an instance of a `recordOn` type (default: `Throwable`, so `Error`s included, as in Resilience4j) and of no `ignoreOn` type. `ignoreOn` wins: those calls count neither way. Any other throwable counts as a **success**: with `recordOn = IOException.class`, an `IllegalArgumentException` does not open the breaker. A rejection by a local limit (`BulkheadFullException`, `RateLimitExceededException`, `AdaptiveLimitFullException`) is never recorded, whatever `recordOn`, `ignoreOn` or a classifier say (see [With other policies](#with-other-policies)). With slow-call detection on (`slowCallDuration` > 0), a call that takes `slowCallDuration` or longer also counts as slow, whether it succeeded or failed.
- **Opening.** Rates are evaluated once the window holds `minimumCalls` calls (for a count window, `minimumCalls` is capped at `windowSize`). The breaker opens when the failure rate is at or above `failureRateThreshold`, or the slow-call rate at or above `slowCallRateThreshold`.
- **Open.** Every call is rejected at once with `CallNotPermittedException`, without reaching the method. The breaker does not move by itself: the first call that arrives after `waitInOpen` moves it to half-open and becomes a probe. With [`autoHalfOpen`](#auto-half-open) it moves when `waitInOpen` ends, with no call. Each time it opens again from half-open, the wait can grow: with `waitInOpenMultiplier = 2` and `maxWaitInOpen = "5m"`, `waitInOpen = "10s"` gives 10 s, 20 s, 40 s… up to 5 min, and 10 s again once it has closed.
- **Half-open.** `halfOpenCalls` probe calls are let through; further calls are rejected until the probes finish. When the last probe completes, the same thresholds are applied to the probes: below them the breaker closes with an empty window, otherwise it opens again. If `maxWaitInHalfOpen` is set and the probes have not all finished in that time, the next call opens it again. An ignored probe (an `ignoreOn` exception, or `IGNORE` from a classifier) gives its permit back.
- **Forced open and disabled** are set by hand, through the [handle](#handle): `forceOpen()` rejects everything, `disable()` lets everything through and records nothing, both until `reset()`. `enabled = false` starts the breaker in `DISABLED`, and `reset()` then goes back to `DISABLED`.
- A call's outcome is dropped if the breaker changed state while it ran, so a slow call that started while closed cannot decide a half-open probe.

The rejection, `dev.resilience4cata.CallNotPermittedException`, is a `RuntimeException` with `id()`. It is created once per breaker and has no stack trace, so a rejection costs nothing; its message names the breaker.

### Automatic half-open :id=auto-half-open

*Since 1.4.0.*

With no calls, an open breaker stays `OPEN` in its snapshot, health checks and metrics long after `waitInOpen` has passed. `autoHalfOpen` moves it to half-open when the wait ends, as Resilience4j's `automaticTransitionFromOpenToHalfOpenEnabled` does. It is a configuration key, off by default, also on the builder (`CircuitBreakerConfig.builder().autoHalfOpen(true)`):

```properties
instances.payments.circuitBreaker.autoHalfOpen=true
```

- **One task per opening,** on the library's delay timer, never one per call. It holds the breaker weakly: a breaker dropped while open is collected, and its task then does nothing.
- **A call and the task never both move it:** they make the same compare-and-set, and the one that loses finds the breaker half-open. A task whose opening is over (the breaker was reset, forced open or opened again since) does nothing.
- **The probes start with the first call.** The breaker waits half-open for as long as no call comes, and `maxWaitInHalfOpen` counts from the first probe, as without `autoHalfOpen`.
- **Listeners** see `OPEN → HALF_OPEN` on the task's thread: a new virtual thread, or the thread that advances a `ManualClock` past the wait.

## Attributes

| Attribute | Type | Default | Config key | Meaning |
|---|---|---|---|---|
| `windowType` | `WindowType` | `COUNT` | `defaults.circuitBreaker.windowType` | `COUNT`: the last `windowSize` calls. `TIME`: the calls of the last `windowDuration`. |
| `windowSize` | `int` | `100` | `defaults.circuitBreaker.windowSize` | Calls in a `COUNT` window. At least 1. |
| `windowDuration` | duration | `60s` | `defaults.circuitBreaker.windowDuration` | Length of a `TIME` window, a whole number of seconds (at least `1s`). |
| `minimumCalls` | `int` | `100` | `defaults.circuitBreaker.minimumCalls` | Calls needed before the rates are evaluated. At least 1. |
| `failureRateThreshold` | `double` | `50` | `defaults.circuitBreaker.failureRateThreshold` | Failure rate, in percent (0 < x ≤ 100), that opens the breaker. |
| `slowCallRateThreshold` | `double` | `100` | `defaults.circuitBreaker.slowCallRateThreshold` | Slow-call rate, in percent (0 < x ≤ 100), that opens the breaker. |
| `slowCallDuration` | duration | `0` (off) | `defaults.circuitBreaker.slowCallDuration` | Duration from which a call is slow. `0` turns slow-call detection off: calls are not timed at all. |
| `waitInOpen` | duration | `60s` | `defaults.circuitBreaker.waitInOpen` | How long the breaker stays open before the next call may probe. |
| `halfOpenCalls` | `int` | `10` | `defaults.circuitBreaker.halfOpenCalls` | Probe calls allowed in half-open. At least 1. |
| `maxWaitInHalfOpen` | duration | `0` (no limit) | `defaults.circuitBreaker.maxWaitInHalfOpen` | Longest time in half-open before opening again if the probes have not finished. |
| `waitInOpenMultiplier` | `double` | `1` (fixed) | `defaults.circuitBreaker.waitInOpenMultiplier` | Each time the breaker opens again from half-open, it waits the previous wait times this, up to `maxWaitInOpen`; back to `waitInOpen` once it closes. Finite, at least 1. *Since 1.4.0.* |
| `maxWaitInOpen` | duration | `0` (no limit) | `defaults.circuitBreaker.maxWaitInOpen` | Longest wait `waitInOpenMultiplier` can reach. Not shorter than `waitInOpen`; set one when the multiplier is above 1. *Since 1.4.0.* |
| `recordOn` | `Class<? extends Throwable>[]` | `{Throwable.class}` | `defaults.circuitBreaker.recordOn` | Exceptions recorded as failures. Other throwables count as successes. Local rejections are never recorded. |
| `ignoreOn` | `Class<? extends Throwable>[]` | `{}` | `defaults.circuitBreaker.ignoreOn` | Exceptions that count neither way; wins over `recordOn` and the classifier. |
| `classifier` | `Class<?>` | none | annotation only | A `Classifier<T>` that records results and exceptions as it says. Replaces `recordOn`. See [Classifiers](../guides/classifiers.md). |
| `name` | `String` | one breaker per method | annotation only | Instance id; methods with the same `name` share one breaker. |
| `config` | `String` | `default` | annotation only | Named configuration to start from. |
| `locked` | `boolean` | `false` | annotation only | Keeps the values set in the annotation: `instances.<id>.*` keys cannot change them. See [Locking an instance](../guides/configuration.md#locking-an-instance). |
| `enabled` | `boolean` | `true` | `defaults.circuitBreaker.enabled` | `false` lets every call through (starts `DISABLED`); not set inherits. |

The defaults are Resilience4j's, except that slow-call detection is off. Config keys also accept kebab-case (`circuit-breaker.wait-in-open`) and exist under `configs.<name>.` and `instances.<id>.`; see [Configuration](../guides/configuration.md). `autoHalfOpen` is a configuration key, not an attribute: see [Automatic half-open](#auto-half-open).

A breaker that looks at the last minute, treats calls of 2 s or more as slow, and ignores bad input:

<!-- snippet: circuit-breaker-tuned -->
```java
@CircuitBreaker(windowType = WindowType.TIME, windowDuration = "60s", minimumCalls = 5,
        slowCallDuration = "2s", slowCallRateThreshold = 80,
        ignoreOn = IllegalArgumentException.class)
long balance(String account);
```

It opens once it has seen 5 calls in the last 60 s and 80% or more of them were slow (or 50% or more failed). An `IllegalArgumentException` is the caller's fault, not the dependency's, so it is not recorded at all.

## Sharing and instance ids

A breaker has state, so sharing matters. Without `name`, each method has its own breaker, with the id `<type>#<method>(<parameter types>)`. With the same `name` on several methods (or on several interfaces wrapped with the same registry), they share one breaker: failures of one method open it for all. They must resolve to the same configuration, or wrapping fails with [`R4C-REG-008`](../errors.md#r4c-reg-008). A [`Pipeline`](#same-thing-with-pipeline) whose id equals the `name` shares it too.

### Handle

`registry.circuitBreaker(id)` returns a `CircuitBreakerHandle` to inspect the breaker and force its state, for operations and tests:

<!-- snippet: circuit-breaker-handle -->
```java
CircuitBreakerHandle breaker = registry.circuitBreaker("payments");
CircuitBreakerSnapshot snapshot = breaker.snapshot();
System.out.printf("%s is %s, %d calls, failure rate %.0f%%%n",
        snapshot.id(), snapshot.state(), snapshot.bufferedCalls(), snapshot.failureRate());

breaker.forceOpen();   // maintenance window: every call is rejected
breaker.disable();     // or let every call through, recording nothing
breaker.reset();       // back to CLOSED with an empty window
```

| Method | What it does |
|---|---|
| `id()` | The `name`, or the derived id |
| `state()` | `CLOSED`, `OPEN`, `HALF_OPEN`, `FORCED_OPEN` or `DISABLED` |
| `config()` | The resolved `CircuitBreakerConfig` |
| `snapshot()` | A `CircuitBreakerSnapshot`: state, rates and counts of the current window |
| `forceOpen()` | Rejects every call until `reset()`, whatever the outcomes |
| `disable()` | Lets every call through and records nothing until `reset()` |
| `reset()` | Back to the initial state (`CLOSED`, or `DISABLED` if `enabled = false`) with an empty window |

`registry.circuitBreakers()` lists every breaker created so far, sorted by id. A breaker exists once its interface has been wrapped (`Resilient.of`/`create`) or its pipeline built; an unknown id throws `IllegalArgumentException` [`R4C-REG-009`](../errors.md#r4c-reg-009), with a "did you mean" suggestion.

## With other policies

The breaker is the third layer: inside Retry, around RateLimiter, Timeout and Bulkhead.

- **It stops retries.** Every attempt of a `@Retry` goes through the breaker and is recorded. Once it opens, the next attempt gets `CallNotPermittedException`, which a retry never retries, whatever its `abortOn`, `retryOn` or classifier say, so the retry stops without waiting (see [Retry](retry.md#attributes) and the [overview](README.md#an-open-breaker-stops-the-retries)).
- **It never records a local limit's rejection.** `BulkheadFullException`, `RateLimitExceededException` and `AdaptiveLimitFullException` say that this application is busy, not that the dependency is failing, so the breaker counts them neither way (a half-open probe gets its permit back), whatever `recordOn`, `ignoreOn` or a classifier say. Without that rule, a burst that fills your own bulkhead, with no failure from the dependency, would open the breaker and send every call to the fallback. A slow dependency still opens it: through its timeouts and slow calls.
- **It records timeouts.** `CallTimeoutException` is a failure of the dependency, and counts as one by default; list it in `ignoreOn` if it should not. So does `CallNotPermittedException` from another breaker further in. A timeout cannot tell a slow dependency from a slow process: when the service itself has no CPU, typically a cold start under a tight container CPU limit while the JIT compiles, calls really time out and can open the breaker until `waitInOpen` passes. Give the service CPU headroom at startup, or warm it up before it takes traffic ([Troubleshooting](../guides/troubleshooting.md#breaker-opens-at-startup)).
- Rejected calls never reach the rate limiter, so they do not use up its permits.
- A `@Fallback` on the method sees `CallNotPermittedException` like any other failure; a sibling method can take it as its parameter to answer differently while the breaker is open.

### With a fallback :id=with-a-fallback

A `@Fallback` is always the outermost layer, so it sees `CallNotPermittedException` like any other failure. A sibling method that takes that exception as its parameter answers only while the breaker is open; failures of the dependency itself are still thrown, and still counted by the breaker:

<!-- snippet: circuit-breaker-fallback -->
```java
@Fallback(method = "quoteWhileOpen")
@CircuitBreaker(name = "quotes", windowSize = 4, minimumCalls = 4)
String quote(String sku);

default String quoteWhileOpen(String sku, CallNotPermittedException open) {
    return "quotes are paused, try again shortly";   // the quote service is not called
}
```

Take `Throwable`, or no exception parameter, to answer every failure; add overloads to answer each one differently ([Fallback](fallback.md#sibling-methods)).

## Async

For a method that returns `CompletionStage<T>` or `CompletableFuture<T>`, the breaker asks for a permit before calling, records the outcome when the stage completes, and turns a rejection into a failed future (no exception is thrown from the call):

<!-- snippet: circuit-breaker-async -->
```java
@CircuitBreaker(name = "ledger-async", windowSize = 4, minimumCalls = 4)
CompletableFuture<Long> balanceAsync(String account);
```

Slow calls are timed until the stage completes. A call whose future the caller cancels is not recorded, like an ignored call: a half-open permit is given back ([cancellation](../guides/async.md#cancellation)). The exception is a `Flux` cancelled after its first element, which is a success ([Flux methods](../guides/reactor.md#flux)). See [Async methods](../guides/async.md).

## Same thing with `Pipeline`

<!-- snippet: circuit-breaker-pipeline -->
```java
Pipeline<String> charge = Pipeline.builder(registry, "payments", String.class)
        .circuitBreaker(cb -> cb.windowSize(10).minimumCalls(10).waitInOpen(Duration.ofSeconds(30)))
        .build();

String receipt = charge.execute(() -> backend.charge("order-1"));
```

The id `"payments"` is the breaker's instance id: `registry.circuitBreaker("payments")` returns it, and an annotated method with `name = "payments"` and the same configuration shares it. See [Pipeline API](../guides/pipeline.md).

## Events and snapshot

| Event | When | Fields |
|---|---|---|
| `CircuitBreakerEvent.StateTransition` | Every state change, published once, by the thread that made it | `id`, `nanoTime`, `from`, `to` |
| `CircuitBreakerEvent.Rejected` | A call was rejected (open, forced open, or no probes left) | `id`, `nanoTime`, `state` |

`CircuitBreakerSnapshot(id, state, failureRate, slowCallRate, bufferedCalls, failedCalls, slowCalls)`: rates are percentages, or `-1` until the window holds `minimumCalls` calls (the slow-call rate is also `-1` while detection is off). In half-open the counts are the probes'. See [Observability](../guides/observability.md).

## Testing it with `ManualClock`

<!-- snippet: circuit-breaker-testing -->
```java
PaymentGateway payments = Resilient.of(PaymentGateway.class, backend, registry);
CircuitBreakerHandle breaker = registry.circuitBreaker("payments");

for (int i = 0; i < 5; i++) {
    payments.charge("ok-" + i);                       // 5 successes
}
down.set(true);
for (int i = 0; i < 5; i++) {
    assertThatThrownBy(() -> payments.charge("ko")).isInstanceOf(IllegalStateException.class);
}
assertThat(breaker.state()).isEqualTo(CircuitBreakerState.OPEN);   // 10 calls, 50% failed

assertThatThrownBy(() -> payments.charge("rejected")).isInstanceOf(CallNotPermittedException.class);

down.set(false);
ResilienceTesting.elapseWaitInOpen(breaker, clock);  // 30 s later, on the test's clock
payments.charge("probe-1");                          // half-open: 2 probes
payments.charge("probe-2");
assertThat(breaker.state()).isEqualTo(CircuitBreakerState.CLOSED);
```

On a [`ManualClock`](../guides/testing.md), `waitInOpen`, slow calls and time windows are measured on the clock. `ResilienceTesting.elapseWaitInOpen(breaker, clock)` advances it by the breaker's `waitInOpen`; the breaker still reports `OPEN` until the next call arrives. To put a breaker in a state directly, use `forceOpen()`, `disable()` and `reset()` on its handle.

## Small print

- `minimumCalls` larger than a count window's `windowSize` is capped at `windowSize`. A time window has no such cap.
- `windowSize` is for a count window and `windowDuration` for a time window; each window ignores the other one, so defaults and named configs may set both. On one annotation, which decides for one method, a size with `windowType = TIME`, a duration with `windowType = COUNT`, or both together is a compile error ([`R4C-ATR-010`](../errors.md#r4c-atr-010)).
- A time window reads the clock on every call. A count window reads it only when slow-call detection is on.
- With the defaults, the breaker needs 100 calls before it can open. For a low-traffic dependency, lower `minimumCalls` (and `windowSize`), or use a time window.
- Thresholds are inclusive: 5 failures out of 10 opens a breaker with `failureRateThreshold = 50`.
- Under concurrency the count window is close to exact, not exact, in exchange for no lock: a success that ends just as another thread's failure is counted may go unrecorded, and when two calls a whole window apart race on the same slot, the slot keeps whichever lands last. Either moves the rate by one call at most per race.
- `CallNotPermittedException` has no stack trace by design. Log the message or `id()`.
- Related errors: [`R4C-ATR-001`](../errors.md#r4c-atr-001) (duration syntax), [`R4C-ATR-003`](../errors.md#r4c-atr-003) (`windowSize`, `minimumCalls`, `halfOpenCalls` below 1), [`R4C-ATR-004`](../errors.md#r4c-atr-004) (`waitInOpenMultiplier` below 1), [`R4C-ATR-005`](../errors.md#r4c-atr-005) (rates outside (0, 100]), [`R4C-ATR-010`](../errors.md#r4c-atr-010) (window size or duration for the other window type), [`R4C-ATR-006`](../errors.md#r4c-atr-006) (`enabled`), [`R4C-CLS-011`](../errors.md#r4c-cls-011) (`classifier` with `recordOn`), [`R4C-REG-004`](../errors.md#r4c-reg-004) (unknown `config`), [`R4C-REG-008`](../errors.md#r4c-reg-008) (shared `name`, different config), [`R4C-REG-009`](../errors.md#r4c-reg-009) (unknown id for `registry.circuitBreaker`).

## What it costs

> [!MEASURED]
> On AWS Graviton3 (`c7g.xlarge`, JDK 21), a successful call through `@CircuitBreaker` costs 1.9 ns and allocates nothing, on 1 thread and on 4; Resilience4j 2.4.0 (count window, default `SYNCHRONIZED` strategy) takes 89.2 ns on 1 thread and 832 ns on 4. With one call in ten failing, on 4 threads: 274 ns against 910 ns. [Benchmarks: MVP completion](../benchmarks.md#mvp-completion-classifier-pipeline-events-testkit-2026-10-24-aws-graviton3)
