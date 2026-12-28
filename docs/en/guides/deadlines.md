# Deadlines

A protected method that calls another one gives it the whole of its own budget: a retry starts an attempt when the caller has no time left for it, and a timeout waits its full value while the caller has already given up. A `Deadline` is a point in time that every protected call made inside it respects, so a nested call gets only the time that is left.

*Since 1.4.0.*

## A call inside a deadline

The client of this example has a timeout per attempt and three attempts:

<!-- snippet: deadline-client -->
```java
public interface PricingClient {

    @Retry(maxAttempts = 3, delay = "150ms", backoff = Backoff.FIXED, jitter = Jitter.NONE)
    @Timeout("200ms")                     // per attempt
    String quotePrice(String sku);
}
```

Called inside a deadline of 500 ms:

<!-- snippet: deadline-run -->
```java
String price = Deadline.after(Duration.ofMillis(500)).call(() -> pricing.quotePrice("sku-1"));
```

If the price service never answers:

```text
  0 ms  attempt 1, timeout = min(200, 500) = 200   -> fails at 200
200 ms  waits 150
350 ms  attempt 2, timeout = min(200, 150) = 150   -> the deadline cuts it at 500
500 ms  0 ms left: attempt 3 does not start
        the retry gives up (Reason.DEADLINE) and throws attempt 2's CallTimeoutException
```

The caller waits at most 500 ms; without the deadline, 200 + 150 + 200 + 150 + 200 = 900 ms. When the service fails fast instead, say in 10 ms, the three attempts start at 0, 160 and 320 ms: the deadline leaves them time, and cuts nothing.

`run(Runnable)` does the same for work that returns nothing. `call` lets a checked exception through unchanged. Work that throws two, such as a servlet filter's `chain.doFilter(request, response)` with its `IOException` and `ServletException`, makes `call` declare their common supertype, `Exception` ([Spring Boot](spring-policies.md#feature-deadlines) shows the filter).

## Nested calls get what is left

<!-- snippet: deadline-nested-clients -->
```java
public interface InventoryClient {
    @Timeout("1s")
    String reserve(String sku);
}

public interface PaymentsClient {
    @Retry(maxAttempts = 3, delay = "100ms", backoff = Backoff.FIXED, jitter = Jitter.NONE)
    @Timeout("500ms")
    String charge(String card);
}
```

With a deadline of 1 s around both calls, and `reserve` taking 600 ms:

```text
   0 ms  reserve(...) takes 600 ms
 600 ms  charge: attempt 1, timeout = min(500, 400) = 400   -> fails at 1000
1000 ms  0 ms left: charge does not retry, and gives up
```

Without the deadline, `charge` alone could take 500 + 100 + 500 + 100 + 500 = 1700 ms, long after the caller has gone.

## What each policy does

| Policy | Inside a deadline |
|---|---|
| Timeout | Waits the smaller of its value and the time left. A call that starts with no time left fails at once with `DeadlineExceededException`, without calling the method. When the deadline cut the time, `CallTimeoutException.cutByDeadline()` is `true` and `timeout()` is what was left |
| Retry | Starts no further attempt when no time would be left once the delay has passed: it gives up with the last failure, and `RetryEvent.GaveUp` has `Reason.DEADLINE` |
| Hedge | Starts no further attempt once the deadline has passed: `HedgeEvent.Skipped` has `SkipReason.DEADLINE` |
| Rate limiter, bulkhead | Wait at most the time left, then reject the call as they would after `maxWait` |
| Circuit breaker, adaptive limit | Nothing of their own. A `DeadlineExceededException` is never recorded by a breaker: the caller ran out of time, the dependency did not fail |
| Fallback | Runs with the caller's deadline (see [small print](#small-print)) |

A deadline stops nothing by itself: a method with no timeout runs on past it, and only the retry, the hedge and the waits see it. Put a `@Timeout` on the calls whose time it should cut.

`DeadlineExceededException` is a `CallRejectedException`, like the rejections of an open breaker or a full bulkhead, so code that handles every rejection the same way handles it too.

## A deadline on the method :id=on-the-method

`@Timeout(total = "500ms")` opens a deadline of 500 ms around each call of the method, inside its fallback and outside its retry, so a method bounds its whole call without its callers doing anything: see [the whole call](../policies/timeout.md#total). Inside a caller's deadline, the one that passes first applies. A call that arrives after its caller's deadline has passed is rejected before any attempt, and the method's fallback runs with that `DeadlineExceededException`.

## A deadline from a request header :id=header

The deadline usually comes from the caller: a header such as `X-Request-Timeout` or gRPC's `grpc-timeout`. Open it where the request arrives, and every protected call that serves the request respects it. With the JDK's HTTP server:

<!-- snippet: deadline-header -->
```java
server.createContext("/price", exchange -> {
    String header = exchange.getRequestHeaders().getFirst("X-Request-Timeout"); // milliseconds
    Duration allowed = header != null ? Duration.ofMillis(Long.parseLong(header)) : Duration.ofSeconds(2);
    int status;
    String body;
    try {
        body = Deadline.after(allowed).call(() -> pricing.quotePrice("sku-1"));
        status = 200;
    } catch (CallTimeoutException | DeadlineExceededException outOfTime) {
        body = "out of time";
        status = 504;
    }
    byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
    exchange.sendResponseHeaders(status, bytes.length);
    try (OutputStream out = exchange.getResponseBody()) {
        out.write(bytes);
    }
});
```

A request that arrives with no time left (`X-Request-Timeout: 0`) gets its 504 without reaching the price service. In a framework, the same `Deadline.after(...).call(...)` goes where it wraps the thread that runs the endpoint: a servlet filter in [Spring Boot](spring-policies.md#feature-deadlines), an around advice on the controller in [Micronaut](micronaut-policies.md#feature-deadlines), a CDI interceptor on the resource in [Quarkus](quarkus-policies.md#feature-deadlines).

## Asynchronous methods

The deadline goes with the call into the work the library starts on other threads: asynchronous retries, hedges, delayed rate-limiter starts and queued bulkhead calls see it, with or without a [context propagator](async.md#context). Open the deadline around the call that returns the future; the future may complete long after `call` has returned, and its later attempts still have the deadline.

Work that the method hands to an executor of its own does not get it. Pass the time left along instead, as the timeout of the client that makes the request:

<!-- snippet: deadline-remaining -->
```java
Deadline deadline = Deadline.current();
Duration timeout = deadline != null ? deadline.remaining() : Duration.ofSeconds(2);
```

`Mono` and `Flux` methods do not see deadlines yet: Reactor's context is the place for them, planned separately.

## Testing with a `ManualClock`

A deadline reads its own clock, `System.nanoTime()` by default. In a test, give it the registry's clock, so that the deadline and the policies move together:

<!-- not-compiled: the same call as above, with the clock of the testing guide -->
```java
Deadline.after(Duration.ofMillis(500), clock).call(() -> pricing.quotePrice("sku-1"));
```

The [testing guide](testing.md) shows how to build the registry on a `ManualClock`.

## Small print :id=small-print

- **Deadlines nest.** Inside another deadline, the one that passes first applies: `Deadline.after(5s)` inside a deadline with 200 ms left keeps 200 ms.
- **The fallback runs with the caller's deadline.** A protected call made in the fallback after the deadline has passed fails at once with `DeadlineExceededException`. A fallback that must reach another service anyway should not depend on a protected call.
- **A timeout cut by a deadline is still a timeout** for the policies around it: a breaker records it like any `CallTimeoutException` in its `recordOn`, and an adaptive limit counts it as a drop. A caller that sends very short deadlines can therefore open a breaker; leave `CallTimeoutException` out of `recordOn` if your callers' deadlines vary a lot.
- **Lateness.** A timeout cut by a deadline fires as late as the timeout's own would: at most about two watchdog ticks for a synchronous call, a sixteenth of the shortest timeout each.
- **`Pipeline`** honors deadlines like generated code: it uses the same policies.
- **Not yet:** `Mono` and `Flux` methods.

## What it costs :id=cost

> [!MEASURED]
> On AWS Graviton3 (`c7g.xlarge`, JDK 21), with a retry around a timeout: an application that never creates a deadline pays almost nothing (an asynchronous fallback around a timeout 0.8 ns, an asynchronous timeout 0.2 ns). Once deadlines are in use, a synchronous call without one costs what it did (23.3 ns against 22.8 ns); an asynchronous one costs about 7 ns and 16 B more (31.9 ns, 64 B), for a reason given in the benchmark notes. Inside a deadline the policies read the clock: 68 ns synchronous, 67 ns asynchronous, and `Deadline.call` itself 7.7 ns. [Benchmarks: deadlines](../benchmarks.md#deadlines)
