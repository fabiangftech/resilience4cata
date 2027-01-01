# Timeout

`@Timeout` bounds how long one call may take: a synchronous call is interrupted, an asynchronous one fails its future.

<div class="r4c-facts">

| Annotation | Position | Return types | Defaults |
|---|---|---|---|
| `@Timeout` | layer 6 of 7, inside AdaptiveLimit | sync, `CompletionStage`, `Mono`, `Flux` | 1 s per attempt |

</div>

**Use it when** a dependency can hang, and a caller waiting forever (holding a thread, a connection, a bulkhead slot) is worse than an error.

**Don't use it when** the code you call cannot be interrupted and you need it stopped: a synchronous timeout *asks* the call to stop by interrupting its thread, it cannot kill it (see [below](#sync-the-call-is-interrupted)). Prefer the client's own timeouts (connect and read timeouts of your HTTP client or JDBC driver) where they exist, and keep `@Timeout` as the upper bound.

## Minimal example

<!-- compare:start -->
<!-- snippet: timeout-minimal -->
```java
import dev.resilience4cata.annotation.Timeout;

public interface ReportApi {

    @Timeout("2s")
    String build(String reportId);
}
```
<!-- not-compiled: generated code, abridged -->
```java
public final class ReportApi$Resilient implements ReportApi {
    // …
    public ReportApi$Resilient(ReportApi delegate, dev.resilience4cata.ResilienceRegistry registry) {
        // …
        this.timeout0 = dev.resilience4cata.generated.Policies.timeout(registry, "dev.resilience4cata.examples.docs.timeout.ReportApi#build(java.lang.String)", "", "", r4c$b -> {
            r4c$b.timeout(java.time.Duration.ofNanos(2000000000L));
        }, false);
    }

    @Override
    public java.lang.String build(java.lang.String p0) {
        final dev.resilience4cata.generated.TimeoutPolicy r4c$timeout = this.timeout0;
        final dev.resilience4cata.generated.TimeoutPolicy.Scope r4c$scope = r4c$timeout.enter();
        final java.lang.String r4c$result;
        try {
            r4c$result = this.delegate.build(p0);
        } catch (java.lang.Throwable r4c$e) {
            r4c$timeout.failed(r4c$scope, r4c$e);
            throw r4c$e;
        }
        r4c$timeout.succeeded(r4c$scope);
        return r4c$result;
    }
}
```
<!-- compare:end -->

Abridged: the real file uses fully qualified names.

## From simple to complete :id=simple-to-complete

Three steps, each one building on the last: the defaults, values tuned for a real case, and the policy together with the ones it is usually combined with.

### 1. The defaults :id=step-defaults

A health check of a dependency should answer quickly or not at all.

<!-- snippet: timeout-step-1 -->
```java
@Timeout
boolean ping();
```

Without a value, the timeout is one second. A `ping` that takes longer is interrupted and fails with `CallTimeoutException`, whose `timeout()` is one second.

### 2. Tuned for a real case :id=step-tuned

An export takes tens of seconds, and how long is acceptable differs between environments. Keep the number out of the code with a named configuration:

<!-- snippet: timeout-step-2 -->
```java
@Timeout(config = "exports")   // the duration lives in the named config "exports"
String export(String exportId);
```

- **The duration comes from `exports`**, defined in the registry (`.timeout("exports", t -> t.timeout(Duration.ofSeconds(30)))`) or in external configuration (`configs.exports.timeout.value=30s`). With 30 seconds, an export that takes 20 returns, and one that takes 40 fails with `CallTimeoutException`.
- **Every method with `config = "exports"`** starts from the same values. A timeout has no `name`, so each method still gets its own policy ([Attributes](#attributes)).

### 3. With other policies :id=step-combined

A report that took more than two seconds once will take as long on the next attempt, while a dropped connection is worth another try. Retry the I/O errors, not the timeout, and answer the timeout with a promise:

<!-- snippet: timeout-step-3 -->
```java
@Fallback(method = "renderLater")
@Retry(maxAttempts = 3, delay = "200ms", abortOn = CallTimeoutException.class)
@Timeout("2s")
String render(String reportId) throws IOException;

default String renderLater(String reportId, CallTimeoutException slow) {
    return "report " + reportId + " will be emailed when ready";
}
```

- **The timeout is inside the retry**, so each attempt gets its own two seconds.
- **`abortOn = CallTimeoutException.class`** ends the retries at the first timeout, and the fallback answers. An `IOException` is retried, up to three attempts.
- **The fallback takes only `CallTimeoutException`.** An `IOException` that is still there after three attempts reaches the caller.

More stacks in [Combining policies](../guides/combining.md#timeout).

## How it behaves

### Sync: the call is interrupted

The call runs on the caller's thread, as if there were no timeout; there is no extra thread and no executor. One shared daemon thread, the watchdog, checks the running calls and **interrupts** the caller's thread when its call runs past the timeout.

```mermaid
sequenceDiagram
    participant C as Caller thread
    participant M as Your method
    participant W as Watchdog
    C->>M: call (start time noted)
    W-->>W: every tick: any call past its timeout?
    W->>C: interrupt()
    alt the method reacts to the interrupt
        M-->>C: throws (InterruptedException, InterruptedIOException…)
    else the method ignores it
        M-->>C: returns later, normally
    end
    C-->>C: clear the interrupt flag
    Note over C: throw CallTimeoutException<br/>(cause: what the method threw, or none)
```

- What happens next depends on your code. Blocking calls that respond to interrupts (`Thread.sleep`, `Object.wait`, `BlockingQueue.take`, `java.net.http.HttpClient.send`, most I/O on virtual threads, NIO interruptible channels) stop and throw; the timeout then throws `CallTimeoutException` with that exception as its cause.
- **Code that ignores interrupts runs to completion first**: a busy loop, classic blocking `java.net.Socket` I/O on a platform thread, a library that swallows `InterruptedException`. The call keeps going until it returns; only then does the caller get `CallTimeoutException` (with no cause), and the result is discarded.
- The watchdog's interrupt is cleared before `CallTimeoutException` is thrown, so it never leaks into later work on that thread. An interrupt the thread already had before the timeout passed is the caller's, so it is kept.
- **Interrupting I/O can cost a connection.** A thread blocked on an interruptible channel (`InterruptibleChannel`, or socket I/O on a virtual thread) has that channel closed by the interrupt, so a pooled connection it was using is lost and the pool has to open a new one. Set the client's own timeouts shorter than `@Timeout` when that matters.
- **Precision.** A call is never interrupted early, and at most about two watchdog ticks late. A tick is a sixteenth of the shortest timeout in use, between 1 ms and 50 ms: with `@Timeout("2s")` alone, about 100 ms late at most. When the timeouts that needed a short tick are gone (their registry dropped, their application reloaded), it grows back within about a second. On a machine whose sleeps last longer than a tick (about 2 ms on GitHub's Windows runners and 4 ms on its macOS virtual machines, for 0.75 ms asked), a tick counts as that long, so a timeout is late by a few of those sleeps. That needs the process to get CPU: under a container CPU limit (a cgroup quota, which is what a Kubernetes `limits.cpu` sets), a throttled JVM freezes the watchdog and the caller together, and the interrupt comes when the process runs again.
- A call that finishes in time is untouched. Timed calls read no clock: the watchdog keeps a coarse clock for them.

> [!MEASURED]
> AWS Graviton3, JDK 25, services under 1500 calls per second with a 200 ms `@Timeout`: without a limit, the latest interrupt came at 221.6–225.1 ms. Limited to half a core, interrupts came up to 4.8 s late, all in the first minute while the JIT compiled and the service was throttled in most periods; none later than 250 ms after that. None came early. [Benchmarks: services under a CPU limit](../benchmarks.md#cpu-limit)

### Async: the future fails

For a method that returns `CompletionStage<T>` or `CompletableFuture<T>`, nothing is interrupted. If the stage has not completed when the timeout passes, the future you got back fails with `CallTimeoutException`, and the method's stage is cancelled if it is a `Future` (a `CompletableFuture` is). The deadline is kept by a shared, lock-free timer, never early and at most about two ticks late (its tick, too, grows back once the short timeouts are gone); the timeout is completed on a new virtual thread, never on the timer's. A stage that is already complete when the method returns needs no timer at all.

<!-- snippet: timeout-async -->
```java
@Timeout("2s")
CompletableFuture<String> build(String reportId);
```

The timeout covers the stage, not the method call that returns it: a method that blocks for 5 s *before* returning its stage is not timed out. The cancel goes through the policies inside the timeout, so a bulkhead inside frees its slot at once. Cancelling the future you got back cancels the deadline and the stage, with no `CallTimeoutException` and no event ([cancellation](../guides/async.md#cancellation)). See [Async methods](../guides/async.md).

### The exception

`dev.resilience4cata.CallTimeoutException` is a `RuntimeException` with `id()` and `timeout()` (the `Duration` that was exceeded). It has no stack trace; the message names the instance and the timeout.

## The whole call: `total` :id=total

*Since 1.4.0.*

`value` bounds one attempt. `total` bounds the whole call, every attempt and the waits between them included:

<!-- snippet: timeout-total -->
```java
import dev.resilience4cata.annotation.Backoff;
import dev.resilience4cata.annotation.Fallback;
import dev.resilience4cata.annotation.Jitter;
import dev.resilience4cata.annotation.Retry;
import dev.resilience4cata.annotation.Timeout;

public interface TotalQuoteClient {

    @Fallback(method = "lastKnownPrice")
    @Retry(maxAttempts = 3, delay = "150ms", backoff = Backoff.FIXED, jitter = Jitter.NONE)
    @Timeout(value = "200ms", total = "500ms")   // 200 ms per attempt, 500 ms for the whole call
    String quotePrice(String sku);

    default String lastKnownPrice(String sku, Throwable failure) {
        return "9.99";
    }
}
```

The call runs inside a [deadline](../guides/deadlines.md) of 500 ms, opened inside the fallback and outside the retry. Against a service that never answers, attempt 1 times out at 200 ms, attempt 2 starts at 350 ms and gets the 150 ms left, and no attempt 3 starts: the retry gives up with `Reason.DEADLINE` at 500 ms, and the fallback answers (`TimeoutTotalEndToEndTest`). Without `total` the same call takes 900 ms.

- Protected calls made inside it get only what is left, and a caller's deadline that passes first applies instead.
- A call whose caller's deadline has already passed fails with `DeadlineExceededException` before any attempt, and the fallback sees it.
- The fallback runs outside the total, with the caller's deadline.
- With `total` and no `value`, each attempt may take up to `total` too.
- `Pipeline`: `.timeout(t -> t.timeout(Duration.ofMillis(200)).total(Duration.ofMillis(500)))` (`PipelineTotalEquivalenceTest`).
- Not on a `Mono` or `Flux` method ([`R4C-ASY-005`](../errors.md#r4c-asy-005)).

## Attributes

| Attribute | Type | Default | Config key | Meaning |
|---|---|---|---|---|
| `value` | duration | `1s` | `defaults.timeout.value` | Longest time one attempt may take. Greater than 0. With `total` and no `value`, `total`. |
| `total` | duration | none | `defaults.timeout.total` | Longest time the whole call may take, attempts and waits included: it opens a [deadline](../guides/deadlines.md) (see [above](#total)). Greater than 0. *Since 1.4.0.* |
| `config` | `String` | `default` | annotation only | Named configuration to start from. |
| `locked` | `boolean` | `false` | annotation only | Keeps the values set in the annotation: `instances.<id>.*` keys cannot change them. See [Locking an instance](../guides/configuration.md#locking-an-instance). |
| `enabled` | `boolean` | `true` | `defaults.timeout.enabled` | `false` lets every call through; not set inherits. |

`@Timeout` has **no `name`**: a timeout keeps no state worth sharing, so every annotated method gets its own policy, with the id `<type>#<method>(<parameter types>)`. In external configuration the attribute is `value` (`configs.slow.timeout.value=10s`, `instances."com.acme.ReportApi#build(java.lang.String)".timeout.value=5s`); in code the builder method is `TimeoutConfig.Builder.timeout(Duration)`. See [Configuration](../guides/configuration.md).

`registry.timeout(id)` returns a [`TimeoutHandle`](../guides/observability.md#handles) with `id()`, `config()` and `snapshot()`, once the interface has been wrapped or the pipeline built; an unknown id throws [`R4C-REG-009`](../errors.md#r4c-reg-009). `registry.snapshot().timeouts()` lists a `TimeoutSnapshot(id, config)` per method.

## With other policies

The timeout is layer 6 of 7: inside AdaptiveLimit, around Bulkhead.

- **Per attempt.** Inside `@Retry`, each attempt gets the full timeout. To bound the whole operation, attempts and delays included, set [`total`](#total) (or `@Retry(maxDuration = …)`, which does not cut a running attempt).
- **Around the retry.** `@PolicyOrder({TIMEOUT, RETRY})` moves the timeout outside the retry: one deadline for every attempt and the waits between them. With `@Timeout("1s")` and `@Retry(maxAttempts = 10, delay = "300ms")` on an operation that always fails, the attempts start at 0, 300 and 900 ms and the call fails with `CallTimeoutException` at one second, with seven attempts left (`PolicyOrderTest`). See [Changing the order](README.md#changing-the-order).
- `CallTimeoutException` is an `Exception`: an outer `@Retry` retries it and an outer `@CircuitBreaker` records it as a failure, by default.
- Time spent waiting for a rate-limiter permit is not counted (the limiter is outside); time spent waiting for a bulkhead slot is (the bulkhead is inside). An interrupted bulkhead wait becomes `CallTimeoutException`.
- `@Fallback` sees `CallTimeoutException` like any other failure.

## Same thing with `Pipeline`

<!-- snippet: timeout-pipeline -->
```java
Pipeline<String> build = Pipeline.builder(registry, "reports", String.class)
        .timeout(t -> t.timeout(Duration.ofSeconds(2)))
        .build();

String report = build.execute(() -> backend.build("r-1"));
```

Here the timeout's id is the pipeline's id, `"reports"`. See [Pipeline API](../guides/pipeline.md).

## Events and snapshot

| Event | When | Fields |
|---|---|---|
| `TimeoutEvent.TimedOut` | A call ran past its timeout | `id`, `nanoTime`, `timeout` |

Calls that finish in time publish nothing. See [Observability](../guides/observability.md).

## Testing it with `ManualClock`

<!-- snippet: timeout-testing -->
```java
ReportApi slow = id -> {
    try {
        clock.sleep(Duration.ofSeconds(5));          // a slow dependency, on the test's clock
    } catch (InterruptedException e) {
        throw new IllegalStateException("interrupted", e);   // how the timeout reaches the call
    }
    return "report " + id;
};
ReportApi reports = Resilient.of(ReportApi.class, slow, registry);

assertThatThrownBy(() -> reports.build("r-1"))
        .isInstanceOf(CallTimeoutException.class)
        .hasCauseInstanceOf(IllegalStateException.class);   // what the call threw once interrupted
assertThat(Thread.currentThread().isInterrupted()).isFalse(); // the interrupt is cleared
```

On a [`ManualClock`](../guides/testing.md), sync timeouts fire exactly when the clock passes the deadline, with no tick of slack, and async timeouts fire on the thread that advances the clock. A stub that simulates a slow dependency with `clock.sleep(…)` is interrupted like real blocking code; a stub that calls `clock.advance(…)` instead behaves like code that ignores the interrupt.

## Small print

- A sync timeout is cooperative: it relies on interrupts. It cannot stop code that ignores them, and it should not be used to bound CPU-bound work that never checks `Thread.interrupted()`.
- If your code catches `InterruptedException` and carries on, the call is not cut short; restore the flag (`Thread.currentThread().interrupt()`) or rethrow.
- A call that ends right at the deadline, while the watchdog is interrupting it, still gets `CallTimeoutException`: the outcome is decided once, and the interrupt is then cleared.
- On a platform thread, a call blocked in classic socket I/O keeps the thread until the socket's own timeout. Virtual threads make most blocking I/O interruptible.
- Inside a [deadline](../guides/deadlines.md), a timeout waits the smaller of its value and the time left, and a call that starts with no time left fails at once with `DeadlineExceededException`, without calling the method.
- With `total`, the fallback is no longer part of the retry, so a fallback handler's `FallbackContext.attempts()` is `1` whatever the retry did; the retry's `GaveUp` event still has the count. A `total` set in configuration changes the value of a method whose `@Timeout` declares one. For a method whose annotation declares none, creating the instance fails with [`R4C-REG-011`](../errors.md#r4c-reg-011), through a named config it shares with methods that declare one too; a `Pipeline` uses it as configured.
- Related errors: [`R4C-ATR-001`](../errors.md#r4c-atr-001) (duration syntax), [`R4C-ATR-002`](../errors.md#r4c-atr-002) (`@Timeout("0")`), [`R4C-ATR-006`](../errors.md#r4c-atr-006) (`enabled`), [`R4C-REG-004`](../errors.md#r4c-reg-004) (unknown `config`).

## What it costs

> [!MEASURED]
> On AWS Graviton3 (`c7g.xlarge`, JDK 21), a sync call through `@Timeout` that finishes in time costs 22.2 ns on 1 thread and allocates nothing (a later run measured 23.7 ns, an open question); Resilience4j 2.4.0 has no caller-thread timeout, and its `TimeLimiter` with an executor takes 8842 ns and 176 B. An async call whose stage is still pending costs 152 ns and 192 B, against 598 ns and 240 B. [Benchmarks: MVP completion](../benchmarks.md#mvp-completion-classifier-pipeline-events-testkit-2026-10-24-aws-graviton3), [later run](../benchmarks.md#annotated-classes-generics-config-overrides-ticker-bulkhead-2026-10-24-aws-graviton3)

> [!MEASURED]
> With one new virtual thread per request, every timed call is its thread's first and registers the thread with the watchdog: about 270 B more per thread, and with four threads starting at once about 0.8 µs on top of the 9.3 µs a virtual thread takes to start and join. Later timed calls on the same thread do not pay it. [Benchmarks: a timeout per new virtual thread](../benchmarks.md#review-fixes)
