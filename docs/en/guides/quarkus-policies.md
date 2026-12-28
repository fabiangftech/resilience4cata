# Quarkus: every policy

Each policy on a realistic Quarkus bean, with the values operators tune in the configuration.

One bean per policy, as a Quarkus application writes it: an annotated class served by a Quarkus REST resource, its
settings in `application.properties`, and its rejections turned into HTTP statuses. The attributes are on each
policy's page; this section is about what changes in Quarkus. Every bean below runs in the project's tests, over HTTP. Each policy goes the same way: the annotation, its configuration, then a combined step with the policies it is usually used with.

### Retry :id=feature-retry

<!-- snippet: quarkus-feature-retry -->
```java
@ApplicationScoped
public class ExchangeRates {

    @Inject
    PartnerApi partner;

    @Retry(name = "feature-rates", maxAttempts = 3, delay = "200ms", abortOn = IllegalArgumentException.class)
    public String rate(String currency) {
        return partner.get("/rates/" + currency);
    }
}
```

Quarkus REST runs a method that returns a plain value on a worker thread, so the pause between attempts blocks that
thread, never the event loop; a method that returns a `CompletionStage` retries without blocking at all. `abortOn`
lists the failures that another attempt cannot fix, such as a bad currency code. Tune the attempts per environment in `application.properties` (a `%prod.` or `%dev.` prefix works too):

<!-- snippet: quarkus-feature-retry-properties -->
```properties
resilience4cata.instances.feature-rates.retry.max-attempts=4
```

`maxAttempts` counts the first call, unlike SmallRye's `maxRetries` ([comparison](quarkus.md#smallrye)). A retried method of an
annotated class cannot also be `@Transactional` ([R4C-QK-002](../errors.md#r4c-qk-002)): put `@Transactional` on the
repository bean it calls, so that each attempt gets its own transaction ([annotated classes](quarkus-beans.md#classes)). Attributes:
[Retry](../policies/retry.md).

**Combined.** An exchange quote that sometimes hangs instead of failing.

<!-- snippet: quarkus-feature-retry-combined -->
```java
@ApplicationScoped
public class FxQuotes {

    @Inject
    PartnerApi partner;

    @Retry(name = "feature-fx", maxAttempts = 3, delay = "100ms", abortOn = IllegalArgumentException.class)
    @Timeout("1s")                          // per attempt: a hung attempt is interrupted, then retried
    public String quote(String pair) {
        return partner.get("/fx/" + pair);
    }
}
```

The timeout is inside the retry, so each attempt gets its own second: a hung attempt is interrupted on its worker thread, and the next one starts. The default `retryOn` (`Exception`) includes the `CallTimeoutException`; `abortOn` still ends the call at once for a bad currency pair.

From the defaults up: [Retry](../policies/retry.md#simple-to-complete). Step by step: [Combining policies](combining.md#retry).

### Circuit breaker :id=feature-circuit-breaker

<!-- snippet: quarkus-feature-circuit-breaker -->
```java
@Singleton // no client proxy: constructor injection needs no constructor without parameters
public class ShippingQuotes {

    private final PartnerApi partner;

    public ShippingQuotes(PartnerApi partner) {
        this.partner = partner;
    }

    @CircuitBreaker(name = "feature-shipping", windowSize = 10, minimumCalls = 5, failureRateThreshold = 50,
            waitInOpen = "30s")
    public String quote(String zip) {
        return partner.get("/shipping/" + zip);
    }
}
```

A `@Singleton` bean has no client proxy, so constructor injection works without the constructor without parameters
that an `@ApplicationScoped` annotated class needs ([R4C-QK-005](../errors.md#r4c-qk-005)). While the breaker is
open, calls fail at once with `CallNotPermittedException`, which [a mapper](#feature-rejections) turns into a 503.
The readiness check on `/q/health/ready` shows each breaker's state and stays UP; add the breaker's id to
`quarkus.resilience4cata.health.down-when-open` only if the instance is useless without that dependency
([metrics and health](quarkus-observability.md#observability)). Attributes: [Circuit breaker](../policies/circuit-breaker.md).

**Combined.** A delivery estimate, where the usual answer is better than a 503 while the carrier is down.

<!-- snippet: quarkus-feature-circuit-breaker-combined -->
```java
@ApplicationScoped
public class DeliveryEstimates {

    @Inject
    PartnerApi partner;

    @CircuitBreaker(name = "feature-delivery", windowSize = 10, minimumCalls = 5, waitInOpen = "30s")
    @Fallback(method = "usualEstimate")
    public String estimate(String zip) {
        return partner.get("/delivery/" + zip);
    }

    String usualEstimate(String zip, CallNotPermittedException open) { // only while the breaker is open
        return zip + ": 3 to 5 days";
    }
}
```

Failures still reach the caller, as a 500 here, and count toward the breaker. Once it is open, the fallback answers instead of the mapper's 503, without calling the carrier: it takes `CallNotPermittedException` only.

From the defaults up: [Circuit breaker](../policies/circuit-breaker.md#simple-to-complete). Step by step: [Combining policies](combining.md#circuit-breaker).

### Rate limiter :id=feature-rate-limiter

<!-- snippet: quarkus-feature-rate-limiter -->
```java
@ApplicationScoped
public class SmsGateway {

    @Inject
    PartnerApi partner;

    @RateLimiter(name = "feature-sms", permits = 5, period = "1s") // the provider's quota
    public String send(String phone) {
        return partner.get("/sms/" + phone);
    }
}
```

The limiter caps the calls this application instance makes, for example to stay within a provider's quota; with
several replicas, each has its own permits. Past the permits, the call fails with `RateLimitExceededException`,
mapped to a 429 [below](#feature-rejections). A `maxWait` makes the call wait for its permit instead: on a worker
thread that blocks the thread, so for an endpoint on the event loop return a `CompletionStage`, whose wait blocks
nothing. Attributes: [Rate limiter](../policies/rate-limiter.md).

**Combined.** Push notifications to a provider with a quota, where a message over the quota can wait in a queue.

<!-- snippet: quarkus-feature-rate-limiter-combined -->
```java
@ApplicationScoped
public class PushNotifications {

    @Inject
    PartnerApi partner;

    @CircuitBreaker(name = "feature-push")
    @RateLimiter(name = "feature-push", permits = 2, period = "1s")
    @Fallback(method = "queued")
    public String push(String device) {
        return partner.get("/push/" + device);
    }

    String queued(String device, RateLimitExceededException limited) { // over the quota: no 429
        return device + ": queued";
    }
}
```

Past the permits, the fallback queues the message instead of the 429. The breaker is outside the limiter, so a call it rejects spends no permit; the fallback takes `RateLimitExceededException` only, so an open breaker still answers 503.

From the defaults up: [Rate limiter](../policies/rate-limiter.md#simple-to-complete). Step by step: [Combining policies](combining.md#rate-limiter).

### Bulkhead :id=feature-bulkhead

<!-- snippet: quarkus-feature-bulkhead -->
```java
@ApplicationScoped
public class ReportRenderer {

    @Inject
    PartnerApi partner;

    @Bulkhead(name = "feature-reports", maxConcurrent = 2) // at most 2 worker threads in slow reports
    public String render(String id) {
        return partner.get("/reports/" + id);
    }
}
```

Blocking endpoints share Quarkus's worker pool (`quarkus.thread-pool.max-threads`): a bulkhead keeps one slow
dependency from taking all of its threads, and the call past the limit fails at once with `BulkheadFullException`
(a 503 with the [mapper](#feature-rejections)). With a `maxWait`, a sync call waits on its worker thread. It replaces
SmallRye's `@Bulkhead(10)`, without `@Asynchronous` ([comparison](quarkus.md#smallrye)). Attributes:
[Bulkhead](../policies/bulkhead.md).

**Combined.** Exports that hold a worker thread while a slow service builds the file.

<!-- snippet: quarkus-feature-bulkhead-combined -->
```java
@ApplicationScoped
public class ExportJobs {

    @Inject
    PartnerApi partner;

    @Bulkhead(name = "feature-exports", maxConcurrent = 1) // one export at a time
    @Timeout("5s")                                         // and never longer than 5 s in the slot
    public String export(String id) {
        return partner.get("/exports/" + id);
    }
}
```

One export runs at a time, and another one gets a 503 at once. The timeout is outside the bulkhead (the default order), so it bounds the time in the slot: after five seconds it interrupts the worker thread, the export answers 504, and the slot is free for the next one.

From the defaults up: [Bulkhead](../policies/bulkhead.md#simple-to-complete). Step by step: [Combining policies](combining.md#bulkhead).

### Adaptive limit :id=feature-adaptive-limit

<!-- snippet: quarkus-feature-adaptive-limit -->
```java
@ApplicationScoped
public class ProductSearch {

    @Inject
    PartnerApi partner;

    @AdaptiveLimit(name = "feature-search", maxLimit = 50) // learns how many concurrent searches the engine takes
    public String search(String query) {
        return partner.get("/search/" + query);
    }
}
```

Instead of a fixed `maxConcurrent`, the limit follows the dependency's latency between `minLimit` and `maxLimit`; a
call past it fails with `AdaptiveLimitFullException` (a 503 with the [mapper](#feature-rejections)). A test that
fills the limit needs to know it, so pin it in the `%test` profile:

<!-- snippet: quarkus-feature-adaptive-limit-properties -->
```properties
%test.resilience4cata.instances.feature-search.adaptive-limit.initial-limit=2
%test.resilience4cata.instances.feature-search.adaptive-limit.min-limit=2
%test.resilience4cata.instances.feature-search.adaptive-limit.max-limit=2
```

The Dev UI card shows the current limit while you load the application in dev mode ([Dev UI](quarkus-observability.md#dev-ui)). Attributes:
[Adaptive limit](../policies/adaptive-limit.md).

**Combined.** A geocoding service whose capacity changes, called with retries.

<!-- snippet: quarkus-feature-adaptive-limit-combined -->
```java
@ApplicationScoped
public class GeoLookup {

    @Inject
    PartnerApi partner;

    @Retry(name = "feature-geo", maxAttempts = 3, delay = "100ms", abortOn = AdaptiveLimitFullException.class)
    @AdaptiveLimit(name = "feature-geo", maxLimit = 50)
    public String locate(String address) {
        return partner.get("/geo/" + address);
    }
}
```

A failure of the service is retried; a rejection by the limit is not, because `abortOn` lists `AdaptiveLimitFullException`: retrying a call the limit has just shed would add the load it is shedding. The rejection becomes a 503 with the mapper.

From the defaults up: [Adaptive limit](../policies/adaptive-limit.md#simple-to-complete). Step by step: [Combining policies](combining.md#adaptive-limit).

### Timeout :id=feature-timeout

<!-- snippet: quarkus-feature-timeout -->
```java
@ApplicationScoped
public class Forecasts {

    @Inject
    PartnerApi partner;

    @Timeout("2s")                          // interrupts the worker thread
    @Fallback(method = "unavailable")
    public String today(String city) {
        return partner.get("/forecast/" + city);
    }

    String unavailable(String city, CallTimeoutException timeout) { // timeouts only: other failures propagate
        return city + ": no forecast right now";
    }

    @Timeout("2s")                          // fails the stage: nothing blocks
    public CompletionStage<String> week(String city) {
        return partner.getAsync("/forecast/" + city + "/week");
    }
}
```

A sync timeout interrupts the thread that runs the call, so keep sync `@Timeout` methods on worker threads (blocking
endpoints, the default for a plain return type), never on the event loop. The fallback takes a
`CallTimeoutException`, so it answers timeouts only and other failures still reach the caller. A method that returns a
`CompletionStage` or `CompletableFuture` is not interrupted: its stage fails with `CallTimeoutException`, which suits
an endpoint on the event loop:

<!-- snippet: quarkus-feature-timeout-endpoints -->
```java
@GET
@Path("/forecast/{city}")
public String today(@PathParam("city") String city) {               // blocking: a worker thread
    return forecasts.today(city);
}

@GET
@Path("/forecast/{city}/week")
public CompletionStage<String> week(@PathParam("city") String city) { // a stage: the event loop
    return forecasts.week(city);
}
```

Without a fallback, the [mapper](#feature-rejections) turns the timeout into a 504. Attributes:
[Timeout](../policies/timeout.md).

**Combined.** Parcel tracking, where an error is worth another attempt but a slow answer is not.

<!-- snippet: quarkus-feature-timeout-combined -->
```java
@ApplicationScoped
public class ParcelTracking {

    @Inject
    PartnerApi partner;

    @Retry(name = "feature-tracking", maxAttempts = 3, delay = "100ms", abortOn = CallTimeoutException.class)
    @Timeout("2s")
    public String track(String parcel) {
        return partner.get("/tracking/" + parcel);
    }
}
```

Failures are retried. A timeout ends the call at once, a 504 with the mapper, because the retry is around the timeout and `abortOn` lists `CallTimeoutException`. The combined retry above does the opposite and retries its timeouts.

From the defaults up: [Timeout](../policies/timeout.md#simple-to-complete). Step by step: [Combining policies](combining.md#timeout).

### Hedge :id=feature-hedge

<!-- snippet: quarkus-feature-hedge -->
```java
@ApplicationScoped
public class ProductCatalog {

    @Inject
    PartnerApi partner;

    @Hedge(name = "feature-catalog", delay = "100ms") // a read: safe to send twice
    public CompletableFuture<String> product(String sku) {
        return partner.getAsync("/products/" + sku);
    }
}
```

A hedge needs an async method (`CompletionStage`, `CompletableFuture` or `Mono`): if the first attempt has no answer
after `delay`, a second one starts and the first answer wins. Hedge reads only, since the dependency gets the
request twice. Later attempts start on a new virtual thread, without the caller's `ThreadLocal`s, so do not rely on
`@RequestScoped` beans inside the method; a [`ContextPropagator`](async.md#context) bean carries the MDC and other
thread-locals there. SmallRye Fault Tolerance has no hedging. Attributes:
[Hedge](../policies/hedge.md).

**Combined.** A price read from replicas, with a list price when none of them answers.

<!-- snippet: quarkus-feature-hedge-combined -->
```java
@ApplicationScoped
public class PriceQuotes {

    @Inject
    PartnerApi partner;

    @Hedge(name = "feature-prices", delay = "100ms")
    @Timeout("1s")                          // per attempt: fails the stage, blocks nothing
    @Fallback(method = "listPrice")
    public CompletableFuture<String> price(String sku) {
        return partner.getAsync("/prices/" + sku);
    }

    String listPrice(String sku, Exception failure) {
        return sku + ": list price";
    }
}
```

The timeout is inside the hedge, so each attempt gets its own second, and an attempt that never completes fails its stage without blocking anything. When every attempt has failed, the fallback answers with the list price: for a method that returns a `CompletableFuture`, the fallback may return the plain value.

From the defaults up: [Hedge](../policies/hedge.md#simple-to-complete). Step by step: [Combining policies](combining.md#hedge).

### Fallback :id=feature-fallback

<!-- snippet: quarkus-feature-fallback -->
```java
@ApplicationScoped
public class Recommendations {

    @Inject
    PartnerApi partner;

    @Fallback(method = "bestSellers")
    public String forUser(String user) {
        return partner.get("/recommendations/" + user);
    }

    String bestSellers(String user, Exception failure) { // not private: the generated subclass calls it
        return "best-sellers";
    }
}
```

The fallback method is checked at compile time: its name, parameters and return type. It must not be `private`,
because the generated subclass calls it; its exception parameter chooses the failures it answers (`Exception` here,
so `Error`s propagate). It also answers rejections, such as an open breaker, which is usually what you want for a
page fragment. It replaces SmallRye's `@Fallback(fallbackMethod = …)` ([comparison](quarkus.md#smallrye)). Attributes:
[Fallback](../policies/fallback.md).

**Combined.** Product reviews, where an empty section is better than an error, but only once another attempt has not helped.

<!-- snippet: quarkus-feature-fallback-combined -->
```java
@ApplicationScoped
public class Reviews {

    @Inject
    PartnerApi partner;

    @Fallback(method = "noReviewsYet")       // after the last attempt, not after the first failure
    @Retry(name = "feature-reviews", maxAttempts = 2, delay = "100ms")
    public String forProduct(String sku) {
        return partner.get("/reviews/" + sku);
    }

    String noReviewsYet(String sku, Exception failure) {
        return sku + ": no reviews yet";
    }
}
```

The fallback is outermost, so it answers after the retry's last attempt: one failure is retried and the real reviews come back; two failures give the fallback's answer.

From the defaults up: [Fallback](../policies/fallback.md#simple-to-complete). Step by step: [Combining policies](combining.md#fallback).

### Combining and ordering :id=feature-combining

<!-- snippet: quarkus-feature-combining -->
```java
@ApplicationScoped
public class Inventory {

    @Inject
    PartnerApi partner;

    // Fallback → Retry → CircuitBreaker → Timeout → Bulkhead → method
    @Fallback(method = "unknown")
    @Retry(name = "feature-inventory", maxAttempts = 3, delay = "100ms")
    @CircuitBreaker(name = "feature-inventory", windowSize = 20, minimumCalls = 10)
    @Timeout("1s")
    @Bulkhead(name = "feature-inventory", maxConcurrent = 10)
    public String stock(String sku) {
        return partner.get("/stock/" + sku);
    }

    String unknown(String sku) {
        return sku + ": unknown";
    }

    // one 2 s timeout for every attempt and pause together, instead of 2 s per attempt
    @PolicyOrder({Layer.TIMEOUT, Layer.RETRY})
    @Timeout("2s")
    @Retry(name = "feature-reservations", maxAttempts = 5, delay = "1s", jitter = Jitter.NONE)
    public String reserve(String sku) {
        return partner.get("/reservations/" + sku);
    }
}
```

The policies nest in a fixed order, whatever the order of the annotations: Fallback → Retry → CircuitBreaker →
RateLimiter → AdaptiveLimit → Timeout → Bulkhead → method. So each attempt goes through the breaker (which records
every failed attempt) and gets its own timeout. `@PolicyOrder` moves the listed layers to the place of the outermost
of them: `{TIMEOUT, RETRY}` gives one deadline for all the attempts and pauses together. When the same stack repeats
across beans, give it a name with a [bundle](bundles.md). Instance settings still come from `application.properties`
([configuration](quarkus-configuration.md#configuration)).

### Pipeline :id=feature-pipeline

<!-- snippet: quarkus-feature-pipeline -->
```java
@Singleton
public class TaxRates {

    private final PartnerApi partner;
    private final Pipeline<String> pipeline;

    public TaxRates(ResilienceRegistry registry, PartnerApi partner) { // the extension's registry
        this.partner = partner;
        this.pipeline = Pipeline.builder(registry, "feature-taxes", String.class)
                .retry(retry -> retry.maxAttempts(3).delay(Duration.ofMillis(100)))
                .circuitBreaker(breaker -> breaker.windowSize(20).minimumCalls(10))
                .fallback(failure -> "standard rate")
                .build();
    }

    public String rate(String country) {
        return pipeline.execute(() -> partner.get("/taxes/" + country));
    }
}
```

For code you cannot annotate (a third-party client, a lambda), inject the extension's `ResilienceRegistry` and build a
`Pipeline` once, in the constructor: it is immutable and thread-safe. The registry is the one the annotated beans
use, with the application's configuration, listeners, metrics and, in tests, the `ManualClock` ([tests](quarkus-testing.md#testing)).
`execute` declares the call's checked exception, and the pipeline's id names its instances. See
[Pipeline API](pipeline.md).

### Rejections as HTTP statuses :id=feature-rejections

<!-- snippet: quarkus-feature-rejections -->
```java
public class ResilienceExceptionMappers { // outside a resource: for every resource

    @ServerExceptionMapper
    public Response rateLimited(RateLimitExceededException e) {
        return Response.status(429).header("Retry-After", "1").entity("too many requests").build();
    }

    @ServerExceptionMapper // the other rejections: open breaker, full bulkhead, full adaptive limit
    public Response rejected(CallRejectedException e) {
        return Response.status(503).entity("temporarily unavailable").build();
    }

    @ServerExceptionMapper
    public Response timedOut(CallTimeoutException e) {
        return Response.status(504).entity("timed out").build();
    }
}
```

Without a mapper, every rejection is a 500. `@ServerExceptionMapper` methods outside a resource class apply to every
resource, and the most specific type wins: `RateLimitExceededException` gets its 429 with `Retry-After`, and the other
`CallRejectedException`s (open breaker, full bulkhead or adaptive limit) a 503. `CallTimeoutException` is not a
rejection (the call ran): map it to a 504. Rejections are preallocated and have no stack trace, so they cost little
to throw and there is nothing to log. A failed `Uni` goes through the same mappers ([reactive beans](quarkus-beans.md#reactive)).

### Request deadlines :id=feature-deadlines

*Since 1.4.0.*

A [deadline](deadlines.md) opened where the request arrives reaches every annotated bean the request calls, so a
nested call gets only the time the caller has left. A deadline belongs to the thread that opens it, and a
`ContainerRequestFilter` or a `@ServerRequestFilter` runs before the resource method and returns: it cannot wrap the
call. A CDI interceptor can, on the thread that runs the method. The binding:

<!-- snippet: quarkus-request-deadline-binding -->
```java
@InterceptorBinding
@Retention(RUNTIME)
@Target({TYPE, METHOD})
public @interface RequestDeadline {
}
```

The interceptor reads the header in which the client says how long it will wait:

<!-- snippet: quarkus-request-deadline-interceptor -->
```java
@RequestDeadline
@Interceptor
@Priority(Interceptor.Priority.APPLICATION)
public class RequestDeadlineInterceptor {

    @Inject
    HttpHeaders headers;   // the current request's

    @AroundInvoke
    Object withinDeadline(InvocationContext context) throws Exception {
        String header = headers.getHeaderString("X-Request-Timeout");   // milliseconds, sent by the caller
        Duration allowed = header != null ? Duration.ofMillis(Long.parseLong(header)) : Duration.ofSeconds(2);
        return Deadline.after(allowed).call(context::proceed);   // on the thread that runs the resource method
    }
}
```

And the resource carries it:

<!-- snippet: quarkus-request-deadline-resource -->
```java
@Path("/deadline-quotes")
@Produces(MediaType.TEXT_PLAIN)
@RequestDeadline   // every method runs inside the request's deadline
public class QuoteResource {

    @Inject
    QuoteService quotes;

    @GET
    @Path("/{sku}")
    public String quote(@PathParam("sku") String sku) {                   // blocking: a worker thread
        return quotes.quote(sku);
    }

    @GET
    @Path("/{sku}/async")
    public CompletionStage<String> quoteAsync(@PathParam("sku") String sku) { // later attempts keep the deadline
        return quotes.quoteAsync(sku);
    }
}
```

Inside the deadline, a `@Timeout` waits at most the time left, a `@Retry` starts no attempt once no time is left after its delay (it
gives up with `reason=deadline` on `r4c.retry.gave.up`), and a call that starts with no time left fails with
`DeadlineExceededException` without reaching the method. The attempts an asynchronous retry starts later, after the
resource method has returned, keep the deadline. The time counts from when the method starts, not from when the
request arrived. `DeadlineExceededException` is a `CallRejectedException`, which the mappers
[above](#feature-rejections) answer with 503; a more specific mapper answers 504:

<!-- snippet: quarkus-request-deadline-status -->
```java
@ServerExceptionMapper // a subclass of CallRejectedException: closer than its 503 mapper
public Response outOfTime(DeadlineExceededException e) {
    return Response.status(504).entity("out of time").build();
}
```

**Not for `Mono` and `Flux` methods:** their policies run when the stream is subscribed, after the interceptor has
returned, and do not read deadlines yet ([deadlines](deadlines.md#small-print)).
