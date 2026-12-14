# Combining policies

One policy rarely solves a problem alone. This guide grows one method a policy at a time, from a plain retry to a
stack with a timeout, a circuit breaker and a fallback, and says at each step what problem the new policy solves and
what it changes for the others. Then come the stacks for other problems (a slow dependency, a partner's quota, an
unknown capacity) and, last, how to write the whole stack once and reuse it.

The examples are plain Java interfaces wrapped with `Resilient.of`. The same annotations work on
[Spring](spring-policies.md), [Micronaut](micronaut-policies.md) and [Quarkus](quarkus-policies.md) beans. Every
example compiles, and what the text says about it runs in a test.

## At a glance :id=at-a-glance

| Step | Adds | Because |
|---|---|---|
| [1](#retry) | `@Retry` | Some failures go away if you try again |
| [2](#timeout) | `@Timeout` | An attempt that hangs never fails, so it is never retried |
| [3](#circuit-breaker) | `@CircuitBreaker` | When the dependency is down, retries only add load |
| [4](#fallback) | `@Fallback` | The caller is better served by a degraded answer than by an exception |

Whatever order you write them in, they nest as `Fallback → Retry → CircuitBreaker → Timeout → method`, the
[default order](../policies/README.md#default-order).

## 1. Retry: try again :id=retry

A stock lookup fails now and then with a dropped connection, and the next attempt usually works. Retry the I/O
errors, and only those: an `IllegalArgumentException` for an unknown SKU would fail the same way three times.

<!-- snippet: combining-retry -->
```java
@Retry(maxAttempts = 3, delay = "200ms", retryOn = IOException.class)
String availability(String sku) throws IOException;
```

Two `IOException`s and then an answer: the caller gets the answer, after three calls. An
`IllegalArgumentException` reaches the caller after one. The waits grow (200 ms, then 400 ms) and are randomized
(`jitter = FULL` by default), so that callers that failed together do not retry together.

Retry only what is safe to repeat: a read, or a write with an idempotency key
([HTTP calls](http-calls.md#idempotency)).

## 2. Timeout on each attempt :id=timeout

A retry handles failures, but an attempt that hangs never fails: the caller waits as long as the dependency does. A
timeout turns the hang into a failure.

<!-- snippet: combining-timeout -->
```java
@Retry(maxAttempts = 3, delay = "200ms", retryOn = {IOException.class, CallTimeoutException.class})
@Timeout("1s")
String availability(String sku) throws IOException;
```

- **Per attempt.** The timeout is inside the retry, so each attempt gets its own second. An attempt that hangs is
  interrupted after one second and fails with `CallTimeoutException`, and the next attempt starts.
- **List it in `retryOn`.** `CallTimeoutException` is not an `IOException`. With `retryOn = IOException.class` alone,
  the first timeout would end the call. The default `retryOn` (`Exception`) includes it.
- **The whole call** can take up to 3 × 1 s plus the waits. To bound it, use
  [`@TimeBudget`](../policies/README.md#time-budget), which checks the sum when you compile, or one deadline around
  every attempt with [`@PolicyOrder({TIMEOUT, RETRY})`](../policies/README.md#changing-the-order).

## 3. Circuit breaker: stop hammering :id=circuit-breaker

When the inventory service is down for minutes, every call still makes three attempts and waits between them. That
is three times the load on a service that is trying to recover, and slow failures for your callers. A circuit
breaker notices the failure rate and, while it is open, fails calls at once.

<!-- snippet: combining-breaker -->
```java
@Retry(maxAttempts = 3, delay = "200ms", retryOn = {IOException.class, CallTimeoutException.class})
@CircuitBreaker(name = "inventory", windowSize = 20, minimumCalls = 4)
@Timeout("1s")
String availability(String sku) throws IOException;
```

The breaker is inside the retry, so it records every attempt. With the service down:

1. The first call makes three attempts. Three failures are recorded, and the caller gets the `IOException`.
2. The second call's first attempt is the fourth failure: with `minimumCalls = 4` reached and a 100% failure rate,
   the breaker opens. The next attempt is rejected with `CallNotPermittedException`, which a retry never retries,
   so the call ends there instead of waiting through its backoff.
3. Later calls fail at once with `CallNotPermittedException`, without reaching the service, until `waitInOpen`
   (60 s by default) has passed and a few probe calls check whether it has recovered.

`minimumCalls = 4` makes the example short. In production, let the breaker see enough calls to judge: the defaults
are a window of 100 calls, all of them needed. For a method called a few times a minute, use a
[time window](../policies/circuit-breaker.md#attributes). With `@PolicyOrder({CIRCUIT_BREAKER, RETRY})` the breaker
records each call once instead of each attempt ([changing the order](../policies/README.md#changing-the-order)).

## 4. Fallback: answer anyway :id=fallback

The caller now gets an `IOException`, a `CallTimeoutException` or a `CallNotPermittedException`. If the page can show
"unknown" instead of an error, say so with a fallback.

<!-- snippet: combining-fallback -->
```java
@Fallback(method = "availabilityUnknown")
@Retry(maxAttempts = 3, delay = "200ms", retryOn = {IOException.class, CallTimeoutException.class})
@CircuitBreaker(name = "inventory", windowSize = 20, minimumCalls = 4)
@Timeout("1s")
String availability(String sku) throws IOException;

default String availabilityUnknown(String sku, Exception failure) {
    return "unknown, check again later";
}
```

The fallback is always outermost, so it sees the final outcome: the last failure once the retries give up, and the
rejection of an open breaker. With the service down, the first call answers "unknown" after its three attempts, and
once the breaker has opened, calls answer "unknown" at once, without reaching the service.

- **It takes `Exception`**, so an `Error` (`OutOfMemoryError`, `StackOverflowError`) still reaches the caller.
- **To answer differently while the breaker is open**, add an overload that takes `CallNotPermittedException`
  ([with a fallback](../policies/circuit-breaker.md#with-a-fallback)). The most specific overload wins.
- **To handle only some failures**, narrow the parameter or set `applyOn` and `skipOn`
  ([Fallback](../policies/fallback.md#sibling-methods)).

## Other problems, other stacks :id=other-stacks

### A slow dependency: bulkhead and timeout :id=bulkhead

A report service that slows down does not fail: it keeps your threads waiting, until none are left for anything
else. A bulkhead caps how many calls run at once, and a timeout caps how long each one holds its slot.

<!-- snippet: combining-bulkhead -->
```java
@Bulkhead(name = "reports", maxConcurrent = 10)
@Timeout("5s")
@Fallback(method = "reportLater")
String report(String id);

default String reportLater(String id, BulkheadFullException full) {
    return "report " + id + " is queued";
}
```

- **Ten at a time.** The eleventh concurrent call is rejected at once (`maxWait` is 0 by default) with
  `BulkheadFullException`, and the fallback answers.
- **The timeout is outside the bulkhead**, so a slot is held only while the method runs, never longer than five
  seconds. A bulkhead outside the timeout would hold its slot until the timeout fired.
- **The fallback takes only `BulkheadFullException`.** A timeout still reaches the caller as `CallTimeoutException`.
- **A circuit breaker never counts a full bulkhead** as a failure: it is your own load, not a failing dependency.

### A partner's quota: rate limiter :id=rate-limiter

An SMS provider accepts 10 messages per second and answers 429 above that. Stay under the quota on your side.

<!-- snippet: combining-rate-limiter -->
```java
@RateLimiter(name = "sms", permits = 10, period = "1s", maxWait = "500ms")
@Fallback(method = "sendLater")
String send(String phone, String text);

default String sendLater(String phone, String text, RateLimitExceededException limited) {
    return "queued for " + phone;
}
```

- **A burst of 10, then one permit every 100 ms.** The eleventh message in the same instant waits 100 ms for its
  permit and is sent.
- **`maxWait` bounds the wait.** A call whose permit is more than 500 ms away is rejected with
  `RateLimitExceededException`, and the fallback queues the message.
- **Share the quota with `name`.** Every method with `name = "sms"` takes permits from the same limiter.
- **Do not retry a rejection by accident.** An outer `@Retry` retries `RateLimitExceededException` after its delay.
  List it in the retry's `abortOn` when the quota is the reason.

### Unknown capacity: adaptive limit :id=adaptive-limit

A search backend can take 30 concurrent queries on a quiet day and 8 during a reindex, and nobody can tell you which.
An adaptive limit measures latency and moves the limit by itself.

<!-- snippet: combining-adaptive-limit -->
```java
@AdaptiveLimit(name = "search", maxLimit = 100)
@Timeout("500ms")
@Fallback(method = "noResultsYet")
List<String> search(String query);

default List<String> noResultsYet(String query, AdaptiveLimitFullException overloaded) {
    return List.of();
}
```

- **It starts at `initialLimit`** (20) and moves between `minLimit` and `maxLimit` as latency changes.
- **The timeout feeds it.** It is inside the limit, so a `CallTimeoutException` counts as a drop, a sign of overload
  that lowers the limit.
- **Calls above the current limit** are rejected at once with `AdaptiveLimitFullException`, and the fallback returns no
  results instead of an error.

### Tail latency: hedge :id=hedge

When p99 is far above p50 on an idempotent read from replicated backends, a second attempt started after a short
delay often finishes first. `@Hedge` takes the place of `@Retry` in the stack and works on methods that return a
`CompletableFuture`. [Hedge](../policies/hedge.md#with-other-policies) has a complete stack with a breaker, a timeout
and a fallback.

## The whole stack, once: a bundle :id=bundle

Every client of a partner needs the same stack, and copying four annotations onto each method drifts. Write them once
as a [bundle](bundles.md):

<!-- snippet: combining-bundle -->
```java
import dev.resilience4cata.annotation.CircuitBreaker;
import dev.resilience4cata.annotation.ResiliencePolicy;
import dev.resilience4cata.annotation.Retry;
import dev.resilience4cata.annotation.TimeBudget;
import dev.resilience4cata.annotation.Timeout;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

@ResiliencePolicy
@Retention(RetentionPolicy.CLASS)
@Target({ElementType.METHOD, ElementType.TYPE})
@Retry(maxAttempts = 3, delay = "200ms")
@CircuitBreaker(name = "partner", windowSize = 20, minimumCalls = 4)
@Timeout("1s")
@TimeBudget("4s")          // 3 × 1s + waits 200ms + 400ms = 3.6s: checked when you compile
public @interface PartnerCall {
}
```

Then put it on the interface, and change per method only what differs:

<!-- snippet: combining-bundle-usage -->
```java
@PartnerCall
public interface PaymentsApi {

    @Fallback(method = "pending")
    String status(String paymentId);

    @Retry(maxAttempts = 1)                  // never repeat a charge: the bundle's retry, one attempt
    String charge(String orderId);

    @PolicyOrder({CIRCUIT_BREAKER, RETRY})   // the breaker counts each refund once, not each attempt
    String refund(String paymentId);

    default String pending(String paymentId, CallNotPermittedException open) {
        return "pending";                    // only while the breaker is open
    }
}
```

- **Every method gets the bundle.** An annotation written on a method beats the bundle's, attribute by attribute:
  `charge` keeps the breaker and the timeout, but makes one attempt.
- **One breaker for the partner.** The three methods share the breaker named `partner`: when the partner is down,
  all of them fail fast.
- **The order can differ per method**, as for `refund`. The fallback stays outermost.
- **Change the numbers without recompiling.** Each named instance reads its values from
  [configuration](configuration.md): the key `instances.partner.circuitBreaker.waitInOpen`, for example. The time
  budget is checked again with the configured values when the interface is wrapped.

## Mistakes to avoid :id=mistakes

- **Retrying what is not safe to repeat.** A payment, an email or an insert without an idempotency key may happen
  twice. Use `maxAttempts = 1` on those, as `charge` does above.
- **Narrowing `retryOn` and forgetting the timeout.** `CallTimeoutException` is not an `IOException` (step 2).
- **A rate limiter outside the breaker.** It would spend permits on calls the breaker then rejects. The default order
  puts it inside.
- **A bulkhead outside the timeout.** It would hold its slot until the timeout fired. The default order puts it
  inside.
- **A fallback that hides bugs.** A fallback that takes `Throwable` also answers for an `OutOfMemoryError` or a
  `NullPointerException` in your own code. Take the narrowest exception that means "the dependency failed".
- **Retries without a total bound.** Three attempts with a timeout each can take longer than your caller waits. Add
  `@TimeBudget` and let the compiler do the sum.
