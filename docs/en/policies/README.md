# Policies

resilience4cata has eight policies, one annotation each; put them on a method or a whole interface, alone or stacked, and the processor nests them in one default order, which `@PolicyOrder` can change.

| Policy | Annotation | What it does | Thrown when it rejects |
|---|---|---|---|
| [Fallback](fallback.md) | `@Fallback` | Answers with an alternative result when the call fails or is rejected | — |
| [Retry](retry.md) | `@Retry` | Calls again after a failure, with backoff and jitter | — (rethrows the last failure) |
| [Hedge](hedge.md) | `@Hedge` | Starts the same call again while the first is slow, and keeps the first success (async, idempotent calls only) | — (rethrows the last failure) |
| [Circuit breaker](circuit-breaker.md) | `@CircuitBreaker` | Stops calling a dependency that keeps failing, then probes it | `CallNotPermittedException` |
| [Rate limiter](rate-limiter.md) | `@RateLimiter` | Lets through at most N calls per period | `RateLimitExceededException` |
| [Adaptive limit](adaptive-limit.md) | `@AdaptiveLimit` | Limits how many calls run at the same time, with a limit it adjusts from their latency | `AdaptiveLimitFullException` |
| [Timeout](timeout.md) | `@Timeout` | Interrupts a sync call, or fails an async one, that takes too long | `CallTimeoutException` |
| [Bulkhead](bulkhead.md) | `@Bulkhead` | Limits how many calls run at the same time | `BulkheadFullException` |

Every policy except Hedge works on synchronous methods and on methods that return `CompletionStage<T>` or `CompletableFuture<T>` (see [Async methods](../guides/async.md)); Hedge needs an asynchronous method, and takes Retry's place (the two cannot be combined on one method). The exceptions are in package `dev.resilience4cata`, extend `RuntimeException`, have no stack trace, and carry the policy's `id()`. The four rejections (`CallNotPermittedException`, `RateLimitExceededException`, `AdaptiveLimitFullException`, `BulkheadFullException`) share the superclass `CallRejectedException`: catch it to answer every rejection the same way, for example with `503 Service Unavailable`. Each policy throws one shared instance, so do not compare them by identity.

## Which policy do I need?

| Problem | Policy | Start with |
|---|---|---|
| Calls fail now and then, and trying again usually works | Retry | `@Retry(maxAttempts = 3, delay = "200ms")` |
| A dependency goes down for minutes, and calls pile up waiting for it | Circuit breaker (inside a retry) | `@CircuitBreaker(name = "…")` |
| A dependency hangs, and your threads hang with it | Timeout | `@Timeout("2s")` |
| An API allows 10 requests per second | Rate limiter | `@RateLimiter(permits = 10, period = "1s")` |
| A slow dependency uses up all your threads or connections | Bulkhead | `@Bulkhead(maxConcurrent = 10)` |
| Same, but you cannot tell how many concurrent calls it can take, or it changes | Adaptive limit | `@AdaptiveLimit` with a `@Timeout` inside |
| p99 is far above p50 on an idempotent read from replicated backends | Hedge | `@Hedge(delay = "50ms")` on a `CompletableFuture` method |
| There is a sensible degraded answer (cache, default, "try later") | Fallback | `@Fallback(method = "…")` |
| The failure is in the result, not an exception (HTTP `503`) | Retry / circuit breaker with a [classifier](../guides/classifiers.md) | `@Retry(classifier = …)` |

A common stack for a remote call is a timeout, a circuit breaker and a retry, plus a fallback where a degraded answer exists.

## The default order :id=default-order

Outermost first:

```mermaid
flowchart LR
    caller(["caller"]) --> F["Fallback"] --> R["Retry | Hedge"] --> C["CircuitBreaker"] --> L["RateLimiter"] --> A["AdaptiveLimit"] --> T["Timeout"] --> B["Bulkhead"] --> M(["your method"])
```

The order you write the annotations in does not matter. The default order is chosen so that each policy sees what it should:

- **Fallback is outermost**, so it sees the final outcome: the last failure once the retries give up, and every rejection from the policies inside.
- **Retry is outside the circuit breaker**, so every attempt is recorded by the breaker, and an open breaker stops the retries (below). **Hedge** sits in the same place, for the same reasons: each hedged attempt goes through the breaker, limiter, timeout and bulkhead on its own.
- **The circuit breaker is outside the rate limiter**, so calls it rejects do not use up permits.
- **The adaptive limit is inside the rate limiter and outside the timeout and the bulkhead**, so a timeout or a full bulkhead inside it is the overload signal that lowers its limit.
- **The timeout is inside the retry**, so it applies per attempt; `@Retry(maxDuration = …)` bounds the whole operation.
- **The bulkhead is innermost**, so a slot is held only while the method actually runs: not during a retry's backoff, not while waiting for a permit.

## Changing the order :id=changing-the-order

`@PolicyOrder` lists layers to move, outermost first. They move together, in that order, to the place of the outermost
of them; the layers you do not list keep their default order around them, and layers the method does not have are
ignored. Here the timeout goes around the whole retry loop, so one second bounds every attempt together:

<!-- snippet: policies-order -->
```java
import static dev.resilience4cata.annotation.Layer.RETRY;
import static dev.resilience4cata.annotation.Layer.TIMEOUT;

import dev.resilience4cata.annotation.Jitter;
import dev.resilience4cata.annotation.PolicyOrder;
import dev.resilience4cata.annotation.Retry;
import dev.resilience4cata.annotation.Timeout;

public interface ReportApi {

    @PolicyOrder({TIMEOUT, RETRY})                // Fallback -> Timeout -> Retry -> ...: one deadline for every attempt
    @Timeout("1s")
    @Retry(maxAttempts = 10, delay = "300ms", jitter = Jitter.NONE)
    String report(String id);
}
```

The usual changes:

- **`{TIMEOUT, RETRY}`**: one deadline for the whole operation, as above. With the default order each attempt gets its own
  timeout (a `@Retry(maxDuration = …)` also bounds the whole operation, without reordering).
- **`{CIRCUIT_BREAKER, RETRY}`**: the breaker records the whole operation once, not every attempt, and an open breaker
  rejects the call before the retry starts.
- **`{BULKHEAD, RETRY}`**: the bulkhead holds a slot for the whole operation, backoff pauses included, so it limits
  operations in progress rather than calls in flight.

What else to know:

- **The fallback is always outermost**, so it still sees the final outcome. `FallbackContext.attempts()` counts the
  retry's attempts only while the retry is the layer right inside the fallback, as by default; with another layer in
  between it reports `1`.
- **Any order compiles.** Some change semantics in ways worth checking: a rate limiter outside the breaker spends permits
  on calls the breaker rejects, and a bulkhead outside a timeout holds its slot until the timeout fires.
- **Where it goes:** on a method, on a type (for every method) or in a [bundle](../guides/bundles.md); the method's wins
  over the type's, and a direct annotation over a bundle's. Listing a layer twice is
  [`R4C-ORD-001`](../errors.md#r4c-ord-001).
- **It is decided at compile time**, like the rest of the generated code, so it cannot come from configuration. A
  [`Pipeline`](../guides/pipeline.md#changing-the-order) takes the same order with `order(...)`.

## Time budget :id=time-budget

*Since 1.4.0.*

A retry of three attempts, each with a one-second timeout, can take 3.6 seconds with its backoff, longer than a
caller that waits three. `@TimeBudget` says how long a call may take, all its policies included, and the processor
adds up the longest a call can take from their values:

<!-- snippet: policies-time-budget -->
```java
import dev.resilience4cata.annotation.Retry;
import dev.resilience4cata.annotation.TimeBudget;
import dev.resilience4cata.annotation.Timeout;

public interface QuoteApi {

    @TimeBudget("3s")                             // 3 × 800ms + waits 200ms + 400ms = 3s: fits
    @Retry(maxAttempts = 3, delay = "200ms")
    @Timeout("800ms")
    String quote(String symbol);
}
```

With `@Timeout("1s")` the same method does not compile, and the error shows the sum term by term, from the method
outwards:

```text
error: [R4C-BUD-001] quote has @TimeBudget("3s"), but with the annotations' values (and the built-in defaults for those left unset) a call can take 3.6s:
    the method: no bound of its own
    Timeout: at most 1s = 1s
    Retry: 3 attempts × 1s + waits 200ms + 400ms = 3.6s
  Lower the attempts, delays, timeouts or waits in the annotations, or raise the budget. The check runs again with the configured values when the instance is created.
```

How each layer counts, from the method outwards:

| Layer | Adds |
|---|---|
| The method | No bound: only a timeout bounds it. |
| `@Timeout` | Bounds everything inside it: per attempt by default, the whole retry with `@PolicyOrder({TIMEOUT, RETRY})`. |
| `@Bulkhead`, `@RateLimiter` | Their `maxWait`. |
| `@CircuitBreaker`, `@AdaptiveLimit` | Nothing: they reject at once. |
| `@Retry` | Every attempt, and the backoff delays between them before jitter, which only shortens them (`maxDelay` caps each). With `maxDuration`, at most `maxDuration` plus one attempt. |
| `@Hedge` | The delays before the last attempt starts, plus that attempt. |

A disabled policy adds nothing, and a disabled timeout bounds nothing.

- **Checked twice.** At compile time with the annotations' values, and the built-in defaults for the attributes they
  leave unset (a named config or external configuration may set others). When the instance is created, with the
  values resolved from configuration: a worst case above the budget fails `Resilient.of` or `Resilient.create` with
  [`R4C-REG-010`](../errors.md#r4c-reg-010), before any call. Nothing is added to a call.
- **A method that no timeout bounds** cannot have a budget ([`R4C-BUD-002`](../errors.md#r4c-bud-002)), nor can a
  method that returns a `Flux`, whose timeout restarts on every element ([`R4C-BUD-003`](../errors.md#r4c-bud-003)).
- **Not counted:** the fallback's own time, a timeout firing late (at most about two ticks of the timeout's timer),
  and synchronous code that ignores the timeout's interrupt.
- **Where it goes:** on a method, on a type (for every protected method) or in a [bundle](../guides/bundles.md); the
  method's wins over the type's. With `-Ar4c.manifest=true`, the [manifest](../guides/configuration.md#manifest)
  shows each method's budget and worst case.

## Combining them

The full stack below shows every policy at once. To build one up step by step, with the reason for each policy, see [Combining policies](../guides/combining.md).

<!-- compare:start -->
<!-- snippet: policies-stack -->
```java
import dev.resilience4cata.annotation.Bulkhead;
import dev.resilience4cata.annotation.CircuitBreaker;
import dev.resilience4cata.annotation.Fallback;
import dev.resilience4cata.annotation.RateLimiter;
import dev.resilience4cata.annotation.Retry;
import dev.resilience4cata.annotation.Timeout;

public interface CheckoutApi {

    @Bulkhead(maxConcurrent = 20)                       // the order you write them in does not matter:
    @Timeout("2s")                                      // they always nest as
    @RateLimiter(permits = 50, period = "1s")           // Fallback → Retry → CircuitBreaker
    @CircuitBreaker(name = "checkout")                  //   → RateLimiter → Timeout → Bulkhead → method
    @Retry(maxAttempts = 3, delay = "200ms")
    @Fallback(method = "later")
    String placeOrder(String cartId);

    default String later(String cartId, Exception failure) {
        return "queued " + cartId;
    }
}
```
<!-- not-compiled: generated code, abridged -->
```java
public final class CheckoutApi$Resilient implements CheckoutApi {
    // … one final field per policy, created from the registry in the constructor

    @Override
    public java.lang.String placeOrder(java.lang.String p0) {           // Fallback + Retry
        final dev.resilience4cata.generated.RetryPolicy r4c$retry = this.retry0;
        final long r4c$start = r4c$retry.start();
        long r4c$attemptStart = r4c$start;
        int r4c$attempts = 0;
        while (true) {
            try {
                final java.lang.String r4c$value = this.r4c$circuitBreaker0(p0);
                if (r4c$start != 0L) {
                    r4c$retry.onSuccess(r4c$attempts, r4c$start, r4c$attemptStart);
                }
                return r4c$value;
            } catch (java.lang.Throwable r4c$e) {
                final long r4c$delay = r4c$retry.onFailure(++r4c$attempts, r4c$e, r4c$start, r4c$attemptStart);
                if (r4c$delay < 0 || (r4c$attemptStart = r4c$retry.pause(r4c$delay, r4c$attempts, r4c$start)) == 0L) {
                    if (!this.fallback0.handles(r4c$e)) {
                        throw r4c$e;
                    }
                    if (r4c$e instanceof java.lang.Exception r4c$f0) {
                        return this.delegate.later(p0, r4c$f0);
                    }
                    throw r4c$e;
                }
            }
        }
    }

    private java.lang.String r4c$circuitBreaker0(java.lang.String p0) {
        // … acquire a permit, then:
            final java.lang.String r4c$result = this.r4c$rateLimiter0(p0);
        // …
    }

    private java.lang.String r4c$rateLimiter0(java.lang.String p0) {
        // … take a permit, then:
        return this.r4c$timeout0(p0);
    }

    private java.lang.String r4c$timeout0(java.lang.String p0) {
        // … start timing, then:
            r4c$result = this.r4c$bulkhead0(p0);
        // …
    }

    private java.lang.String r4c$bulkhead0(java.lang.String p0) {
        // … take a slot, then:
            return this.delegate.placeOrder(p0);
        // …
    }
}
```
<!-- compare:end -->

Each policy becomes one layer of straight-line code: the public method holds the outermost layer, and each inner layer is a private method that calls the next one, down to your implementation. Nothing is shared between methods except what you share by `name`.

- Annotations can also go on the interface itself, for every method, and be bundled into your own annotations; see [Bundles](../guides/bundles.md).
- Each policy reads its configuration once, when you wrap the interface, from built-in defaults, `defaults.*`, named configs and the annotation, in that order; see [Configuration](../guides/configuration.md).
- Breakers, rate limiters and bulkheads with the same `name` share one instance, and so do pipelines with that id. Retries and timeouts keep no state between calls, except a retry with a [retry budget](retry.md#retry-budget), which shares its budget the same way.

### An open breaker stops the retries

A retry never retries `CallNotPermittedException`, the exception an open circuit breaker throws, whatever its `abortOn` says. So once the breaker opens, the retry gives up at the next attempt instead of waiting through its backoff, and the fallback answers:

<!-- snippet: policies-open-breaker -->
```java
CheckoutApi checkout = Resilient.of(CheckoutApi.class, cartId -> {
    calls.incrementAndGet();
    return "placed " + cartId;
}, registry);
registry.circuitBreaker("checkout").forceOpen();

assertThat(checkout.placeOrder("cart-1")).isEqualTo("queued cart-1");  // the fallback answered
assertThat(calls).hasValue(0);                  // the breaker rejected the first attempt...
assertThat(clock.elapsed()).isZero();           // ...and the retry did not wait to try again
```

### Rejections and the outer layers

A rejection by an inner policy is an `Exception` like any other to the layers outside it, by default, with one exception:

- `RateLimitExceededException`, `AdaptiveLimitFullException`, `CallTimeoutException` and `BulkheadFullException` are **retried** by an outer `@Retry` (after its delay). List them in the retry's `abortOn` when that is not what you want.
- An outer `@CircuitBreaker` **records** `CallTimeoutException` as a failure, but **never** the rejection of a local limit (`BulkheadFullException`, `RateLimitExceededException`, `AdaptiveLimitFullException`), whatever its `recordOn`, `ignoreOn` or classifier say: a full bulkhead is this application's own load, and must not open the breaker when the dependency is fine.
- `Error`s are not retried (`retryOn` defaults to `Exception`), but the breaker records them as failures (`recordOn` defaults to `Throwable`), and the fallback's default `applyOn = Throwable` does catch them, unless its exception parameter is narrower.

## Programmatic use

Code that cannot be annotated gets the same policies, in the same order, from a [`Pipeline`](../guides/pipeline.md). Each policy page shows its pipeline equivalent.

## What it costs

> [!MEASURED]
> On AWS Graviton3 (`c7g.xlarge`, JDK 21), a successful call through retry, circuit breaker, rate limiter and bulkhead costs 61.6 ns with generated code, against 261 ns and 328 B for Resilience4j 2.4.0; all six policies cost 76.3 ns (Resilience4j has no caller-thread timeout to compare). Generated code allocates nothing on those paths. [Benchmarks: MVP completion](../benchmarks.md#mvp-completion-classifier-pipeline-events-testkit-2026-10-24-aws-graviton3)

## Glossary :id=glossary

- **Backoff and jitter.** The backoff is how the wait between retries grows (fixed or exponential). Jitter makes each wait random so that many callers do not retry at the same moment; *full jitter*, the default, picks the wait uniformly between zero and the backoff's value.
- **Bulkhead.** A limit on how many calls run at the same time, so one slow dependency cannot take every thread. Calls over the limit wait (`maxWait`) or are rejected.
- **Circuit breaker states.** *Closed*: calls go through and their outcomes are counted. *Open*: calls are rejected at once, for `waitInOpen`. *Half-open*: a few probe calls (`halfOpenCalls`) go through, and their outcome decides whether the breaker closes or opens again.
- **Derived id.** The id of a method's policy instance when its annotation has no `name`: `<type>#<method>(<parameter types>)`, for example `com.acme.CatalogClient#price(java.lang.String,int)`. Used in configuration keys, events, metrics and handles.
- **Hedge.** Starting the same call again while the first attempt is slow, and keeping whichever succeeds first.
- **Instance.** One policy object with its own state (a breaker's window, a bulkhead's slots). Methods share an instance when they use the same `name`; otherwise each method has its own.
- **Registry.** The `ResilienceRegistry`: it holds the configurations and creates the instances, once each. Every generated class and `Pipeline` gets its policies from one.
- **Rejection.** A call a policy refuses before running it: an open breaker, a full bulkhead or adaptive limit, an exhausted rate limiter. It throws a `CallRejectedException`.
- **Stackless exception.** An exception created without a stack trace. Rejections are stackless and preallocated, so rejecting a call costs almost nothing; log their message or `id()`.
- **Straight-line code.** Generated code that calls each policy directly, in order, in the method itself, rather than through a chain of shared lambdas. It is what keeps a call cheap.
- **ABI check (`Abi.require`).** A call at the start of every generated constructor: it checks that the `resilience4cata-core` on the class path is at least as new as the processor that generated the class, and fails with [`R4C-RT-021`](../errors.md#r4c-rt-021) if not.
