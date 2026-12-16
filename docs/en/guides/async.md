# Async methods

A method that returns `CompletionStage<T>` or `CompletableFuture<T>` gets the non-blocking form of every policy: no thread sleeps, waits or is parked on its behalf.

There is no `@Asynchronous` annotation: the return type decides. The same annotations, attributes and configuration keys apply.

## An asynchronous interface

<!-- snippet: async-interface -->
```java
public interface TrackingClient {

    @Retry(maxAttempts = 3, delay = "50ms")
    @Fallback(method = "unknown")
    CompletableFuture<String> track(String parcel);

    default CompletionStage<String> unknown(String parcel, IOException failure) {
        return CompletableFuture.completedFuture("unknown (" + failure.getMessage() + ")");
    }

    @Timeout("100ms")
    CompletionStage<String> eta(String parcel);
}
```

<!-- snippet: async-call -->
```java
ResilienceRegistry registry = ResilienceRegistry.builder().build();
TrackingClient tracking = Resilient.of(TrackingClient.class, http, registry);

CompletableFuture<String> status = tracking.track("p-1");   // returns at once: no thread sleeps between attempts
// status completes with "in transit" after two failed attempts
```

The call returns a future at once. The first attempt runs on the caller's thread; when it fails, the retry schedules the next attempt after its delay on a timer, and the attempt then starts on a new virtual thread. No thread is blocked during the delay.

## What changes compared with a synchronous method

| Policy | Synchronous method | Asynchronous method |
|---|---|---|
| Retry | Sleeps on the caller's thread between attempts | Schedules the next attempt; the returned future completes when an attempt succeeds or the retry gives up |
| [Hedge](../policies/hedge.md) | Not supported (compile error [`R4C-HDG-001`](../errors.md#r4c-hdg-001)) | Starts the call again after `delay` without a result, or at once after a failure; the first success completes the future and the other attempts are cancelled |
| Circuit breaker | Records the call when it returns or throws | Records the call when its stage completes |
| Rate limiter with `maxWait` | Sleeps until the permit is due | Starts the call when the permit is due, without blocking the caller |
| [Adaptive limit](../policies/adaptive-limit.md) | Holds the slot while the method runs, and measures its latency | Holds the slot until the stage completes, and measures the latency to that completion |
| Timeout | Interrupts the caller's thread at the deadline | Fails the returned future with `CallTimeoutException` at the deadline, and cancels the late stage if it is a `Future` (through the policies inside, which let go at once: see [cancellation](#cancellation)) |
| Bulkhead | Holds the slot while the method runs; with `maxWait`, waits on a semaphore | Holds the slot until the stage completes; with `maxWait`, queues the call without blocking a thread |
| Fallback | Returns a value | Returns a value or a stage |

Rules that hold for every policy:

- **A method that throws instead of returning a stage** is treated like a failed stage: the policies see the exception, and if nothing recovers, the returned future fails with it. A method that returns `null` instead of a stage fails with a `NullPointerException` the same way.
- **Failures are unwrapped.** A stage that fails with `CompletionException` or `ExecutionException` is judged by its cause, so `retryOn`, `recordOn`, classifiers and fallback signatures see your exception (`IOException` in the example), not the wrapper.
- **Rejections fail the future.** An open breaker, a full bulkhead, a full adaptive limit or an exhausted rate limiter fails the returned future with `CallNotPermittedException`, `BulkheadFullException`, `AdaptiveLimitFullException` or `RateLimitExceededException`.
- **Callbacks don't run on the timer.** Delayed retries, hedges, rate-limiter waits and timeouts fire on a library timer, which hands the work to a new virtual thread; so does a queued bulkhead call when it gets its slot. That thread has the caller's context class loader (the one of the thread that made the call) and no `ThreadLocal`s, MDC or inherited thread-local values: never those of another request. To carry MDC, tracing or other thread-locals there, register a [context propagator](#context) (for `Mono` and `Flux` methods, the Reactor context reaches every attempt).

A timed-out call, from the same test:

<!-- snippet: async-timeout -->
```java
CompletableFuture<String> eta = tracking.eta("p-1").toCompletableFuture();

assertThatThrownBy(() -> eta.get(5, TimeUnit.SECONDS))
        .isInstanceOf(ExecutionException.class)
        .hasCauseInstanceOf(CallTimeoutException.class);   // after 100 ms; no thread was blocked
```

When you `join()` or `get()` the future yourself, the JDK wraps the failure: `join()` throws `CompletionException` and `get()` throws `ExecutionException`, with the policy's exception as the cause.

## Context: MDC, tracing and other thread-locals :id=context

*Since 1.4.0.*

The work a policy starts later runs on a new virtual thread, which has none of the caller's thread-locals. Without anything more, a retry's second attempt logs without the request's MDC, and a span started there has no parent. Register a `ContextPropagator`, and the library captures the caller's values when an asynchronous call starts and restores them around that work: a retry's next attempt, a hedge, a rate limiter's delayed start, a queued bulkhead call that gets its slot, an asynchronous timeout that fires. The fallback, and your dependent stages that complete on that thread, see them too.

An MDC propagator, from `examples/src/test`:

<!-- snippet: context-mdc -->
```java
public final class MdcPropagator implements ContextPropagator {

    @Override
    public Snapshot capture() {
        Map<String, String> captured = MDC.getCopyOfContextMap();     // on the caller's thread
        return () -> {
            Map<String, String> previous = MDC.getCopyOfContextMap(); // on the thread that runs the work
            set(captured);
            return () -> set(previous);                               // after the work, on the same thread
        };
    }

    private static void set(Map<String, String> values) {
        if (values == null) {
            MDC.clear();
        } else {
            MDC.setContextMap(values);
        }
    }
}
```

Registered on the registry:

<!-- snippet: context-register -->
```java
ResilienceRegistry registry = ResilienceRegistry.builder()
        .contextPropagator(new MdcPropagator())
        .build();
TrackingClient tracking = Resilient.of(TrackingClient.class, http, registry);

MDC.put("requestId", "r-42");
CompletableFuture<String> status = tracking.track("p-1");
// every attempt, the retries on new virtual threads included, logs with requestId=r-42
```

- **`capture()`** runs on the caller's thread, once per asynchronous call and per policy that may start work later. Synchronous calls capture nothing: their retries and timeouts stay on the caller's thread.
- **`restore()`** runs on the thread that runs the work, and the scope it returns is closed after the work, on the same thread. On a `ManualClock` that thread is the one advancing the clock ([testing](testing.md)), so `close()` must put back what it had, as `MdcPropagator` does.
- **A snapshot may never be restored** (the first attempt succeeds, or the call is cancelled), so it must not hold anything that needs releasing.
- **Several propagators** restore in the order they were registered, and close in reverse.
- **Failures.** `capture()` throws: the call fails with that exception, as if the method had thrown it. `restore()` throws: no attempt starts without its context, and the call fails with that exception; a timeout that fires or a bulkhead wait that expires still ends the call, and the exception goes to the thread's uncaught exception handler. `close()` throws: the exception goes to that handler.
- **`Mono` and `Flux` methods** do not need it: the Reactor context reaches every attempt, and Reactor's automatic context propagation covers thread-locals.
- **Cost.** Without a propagator, nothing. With one, `capture()` runs when every asynchronous call starts, also the calls that never start work later; `MDC.getCopyOfContextMap()` copies the map each time.

### Micrometer's context propagation :id=context-micrometer

With `io.micrometer:context-propagation` on the class path (Micrometer Tracing brings it; on Spring Boot the integration can register this propagator itself, see [below](#context-frameworks)), one propagator from `resilience4cata-micrometer` carries every value that library knows: the values of the accessors it finds through `ServiceLoader`, such as Micrometer Observation's, and the MDC once its accessor is registered:

<!-- snippet: context-micrometer -->
```java
ContextRegistry.getInstance().registerThreadLocalAccessor(new Slf4jThreadLocalAccessor()); // the MDC

ResilienceRegistry registry = ResilienceRegistry.builder()
        .contextPropagator(MicrometerContextPropagator.create())
        .build();
```

`MicrometerContextPropagator.create(ContextSnapshotFactory)` takes a factory of your own: another `ContextRegistry`, or `clearMissing(true)` so that the work sees no value the caller did not have.

### Spring Boot, Micronaut and Quarkus :id=context-frameworks

*Since 1.4.0.*

Declare `ContextPropagator` beans. The integration registers each one on the registry it builds, in `@Order` order on Spring Boot and Micronaut, and in `@Priority` order, highest first, on Quarkus.

Micronaut also registers one of its own, and Spring Boot does when you turn it on, so that the caller's trace reaches the attempts with no code:

- **Spring Boot:** with `resilience4cata.spring.context-propagation.enabled=true`, a `MicrometerContextPropagator`, when `resilience4cata-micrometer` and `io.micrometer:context-propagation` are on the class path (Micrometer Tracing brings the latter). A `MicrometerContextPropagator` bean of your own replaces it. It is off by default because Micrometer's `captureAll()` allocates on every asynchronous call, also those whose first attempt succeeds and that never start work on another thread ([benchmarks](../benchmarks.md#context-defaults)).
- **Micronaut:** a propagator of Micronaut's `PropagatedContext`, which holds its tracing, its MDC propagation and the elements you add. It needs no dependency, and a caller without a context captures nothing. `resilience4cata.micronaut.context-propagation.enabled=false` turns it off. With `micronaut.propagation=scoped-value` it is not registered: Micronaut restores a scoped value only around code it runs itself, not before and after work that another thread starts.
- **Quarkus:** an [`OpenTelemetryContextPropagator`](opentelemetry.md#context), when `quarkus-opentelemetry`, with its tracing on, and `resilience4cata-opentelemetry` are present: the current span reaches the attempts, and Quarkus puts its trace and span ids in their MDC. `quarkus.resilience4cata.context-propagation.enabled=false` (build time) turns it off. For anything else, declare a `ContextPropagator` bean.
- **OpenTelemetry without Micrometer** (the Java agent, or the SDK set up by hand) on Spring Boot: declare `OpenTelemetryContextPropagator.create()` as a `ContextPropagator` bean ([OpenTelemetry](opentelemetry.md#context)). On Micronaut, `micronaut-tracing-opentelemetry` keeps OpenTelemetry's context in `PropagatedContext`, so the propagator above already carries the span.

If you also declared an MDC propagator of your own and registered the MDC's accessor with Micrometer, the MDC is restored twice with the same values: keep one of them.

## Cancellation

Cancelling the future that an async method returns (with `cancel(...)`, or `completeExceptionally` with a `CancellationException`) cancels the call inside it, through every layer: each policy passes the cancel to the stage it is waiting for, down to the stage your method returned, which is cancelled if it is a `Future`. What each policy does:

| Policy | On cancel |
|---|---|
| Retry | Starts no further attempt: a pending backoff is cancelled, and the attempt in flight is cancelled |
| Hedge | Starts no further attempt: the pending delay is cancelled, and every attempt in flight is cancelled. A hedge also cancels its own losers the same way, with a `HedgeCancelledException` |
| Circuit breaker | Records nothing, like an ignored call: a half-open permit is given back |
| Rate limiter with `maxWait` | A call still waiting for its permit never starts, and the permit is given back (as when a synchronous wait is interrupted). A call that already started keeps its permit |
| Adaptive limit | Frees the slot as soon as the stage ends, without a sample: a cancelled call says nothing about the dependency |
| Timeout | Cancels its deadline: no `CallTimeoutException`, no `TimedOut` event |
| Bulkhead | Frees the slot as soon as the stage ends, which for a `CompletableFuture` is at once. A call still queued (`maxWait`) leaves the queue and never starts |
| Fallback | Does not run: nobody waits for an alternative result |

A cancel publishes no event: no `GaveUp`, no `Retry`, no failure, no rejection. The inner layers have let go before the callbacks you attached to the future run, so a callback can start a new call in the slot that was freed.

Things to know:

- **The cancel reaches the stage, not the work behind it.** Cancelling a `CompletableFuture` completes it; it does not interrupt the code that would have completed it. The bulkhead frees its slot when the stage ends, so if your stage is not a `Future`, or ignores `cancel`, the slot stays taken (and the breaker records the late outcome) until the stage completes.
- **Cancel the future the method returned.** A future derived from it (`thenApply`, `whenComplete`, `copy()` and the like) is a new `CompletableFuture`: cancelling it does not reach the call, as in the JDK.
- **Cancel and completion race safely.** If the call completes at the same moment, whichever comes first wins; slots and permits are released exactly once either way.
- `Pipeline.executeAsync` behaves the same.

## Fallbacks

A sibling fallback of an asynchronous method returns either the value type `T` or a `CompletionStage<T>` (in the example, `unknown` returns a stage). A handler class implements `FallbackHandler<T>` or `FallbackHandler<CompletionStage<T>>`. The fallback runs after the retry gives up, and also for rejections and timeouts, like its synchronous form. See [fallback](../policies/fallback.md).

## Wildcard stages

The return type may be `CompletionStage<? extends X>` or `CompletableFuture<? extends X>`; `?` alone means `? extends Object`. The policies then work with `X`: fallbacks return an `X` (or a stage of one), and classifiers must accept `X`.

<!-- snippet: async-wildcard -->
```java
public interface ParcelClient {

    @Retry(maxAttempts = 2, delay = "10ms")
    @Fallback(method = "noWeight")
    CompletionStage<? extends Number> weight(String parcel);

    default Integer noWeight(String parcel, Exception failure) {
        return 0;
    }
}
```

## What is not supported

- **Other stage types are compile errors** ([`R4C-ASY-001`](../errors.md#r4c-asy-001)): raw `CompletionStage`, `? super X`, and subtypes of `CompletionStage` other than `CompletableFuture`.
- **Reactor's `Mono` and `Flux` are supported** with `resilience4cata-reactor`: see [Project Reactor](reactor.md). **Other reactive types are compile errors** ([`R4C-ASY-002`](../errors.md#r4c-asy-002)): `Flow.Publisher` and other Reactive Streams `Publisher`s (RxJava's `Flowable`), Mutiny's `Uni` and `Multi`, and RxJava's types. They only build a pipeline that runs when subscribed, so the policies would protect building it, not the work. Convert to a `CompletionStage` in the implementation (`uni.subscribeAsCompletionStage()`), or to a `Mono` or a `Flux`.
- **Other asynchronous types are treated as synchronous.** A method returning `java.util.concurrent.Future` or anything else is protected like any synchronous method: the policies see only the call that *returns* the object, not the work it represents.

> [!WARNING]
> If a method returns a `Future`, a timeout or a retry does not apply to the result. Return a `CompletableFuture` instead, or wrap the work in one.

## Cost

Asynchronous calls allocate: each layer creates futures and goes through `CompletableFuture` callbacks, which is the price of not blocking threads. Synchronous calls are unaffected.

> [!MEASURED]
> An asynchronous timeout with a pending stage costs 152 ns and 192 B on one thread, against 598 ns and 240 B for Resilience4j 2.4.0 (AWS Graviton3 `c7g.xlarge`). [Benchmarks](../benchmarks.md#mvp-completion-classifier-pipeline-events-testkit-2026-10-24-aws-graviton3)

## See also

- `Pipeline.executeAsync(...)` gives the same behaviour without annotations ([Pipeline](pipeline.md)).
- On a `ManualClock`, async delays and timeouts run on the thread that advances the clock ([testing](testing.md)).
- Why context is captured when the call starts, and the failure rules in detail ([design](../design.md#context)).
