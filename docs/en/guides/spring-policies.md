# Spring Boot: every policy

Each policy on a realistic Spring Boot bean, with the values operators tune in the configuration.

Each policy below sits on a realistic Spring bean: an [annotated class](spring-beans.md#classes), with the values operators tune in
`application.yml` under `resilience4cata.instances.<name>`. A key there beats the annotation's value (unless the
annotation says `locked = true`), so the annotation keeps sensible defaults and the YAML what changes per environment;
[configuration](spring-configuration.md#configuration) covers the keys, ids and precedence, and each policy page lists every attribute. All
of this code runs in the module's tests, in one Spring MVC application with the YAML shown. In each section the policy goes from the annotation, to its YAML, to combined with the policies it is usually used with.

### Retry :id=feature-retry

Retry what can succeed next time. With Spring's `RestClient` or `RestTemplate` that is a `ResourceAccessException`
(an I/O error) or an `HttpServerErrorException` (a 5xx), not an `HttpClientErrorException` (a 4xx), which would only
fail again; and only operations that are safe to repeat. A retried method of an annotated class must not be
`@Transactional`: every attempt would share one transaction, so the startup fails with
[`R4C-SPR-004`](../errors.md#r4c-spr-004) ([annotated classes](spring-beans.md#classes) shows the fixes). With Micrometer, retries
are counted by `r4c.retry.retries` and calls that give up by `r4c.retry.gave.up`, both tagged with the `name`
([Retry](../policies/retry.md) has every attribute).

<!-- snippet: spring-feature-retry -->
```java
@Service
public class ShippingService {

    private final CarrierClient carrier;

    public ShippingService(CarrierClient carrier) {
        this.carrier = carrier;
    }

    // I/O errors and 5xx are retried; a 4xx (HttpClientErrorException) would only fail again
    @Retry(name = "shipping", maxAttempts = 3, delay = "200ms",
            retryOn = {ResourceAccessException.class, HttpServerErrorException.class})
    public String quote(String parcelId) {
        return carrier.quote(parcelId);
    }
}
```

<!-- snippet: spring-feature-retry-yaml -->
```yaml
resilience4cata:
  instances:
    shipping:
      retry:
        max-attempts: 4      # beats the annotation's 3
        delay: 500ms
```

**Combined.** A carrier's tracking endpoint that sometimes hangs instead of failing.

<!-- snippet: spring-feature-retry-combined -->
```java
@Retry(name = "tracking", maxAttempts = 3, delay = "200ms",
        retryOn = {ResourceAccessException.class, HttpServerErrorException.class, CallTimeoutException.class})
@Timeout("1s")   // per attempt: a hung attempt is cut and the next one starts
public String track(String parcelId) {
    return carrier.track(parcelId);
}
```

The timeout is inside the retry, so each attempt gets its own second: a hung attempt is interrupted, fails with `CallTimeoutException` and, since that is in `retryOn`, the next attempt starts. A 4xx is still not retried.

From the defaults up: [Retry](../policies/retry.md#simple-to-complete). Step by step: [Combining policies](combining.md#timeout).

### Circuit breaker :id=feature-circuit-breaker

Give the breaker a `name`: its settings get one short YAML key, and the actuator shows it under that id
(`GET /actuator/resilience4cata/inventory` returns its state and rates). While it is open, calls fail at once with
`CallNotPermittedException` without reaching the client: map it to 503 ([below](#feature-rejections)) or add a
fallback. The health indicator lists it but stays UP while it is open, unless you name it in
`resilience4cata.spring.health.down-when-open` ([actuator](spring-observability.md#actuator)). The defaults (a window of 100 calls, all
needed before the rates count) suit busy endpoints; for less traffic lower `window-size` and `minimum-calls`
([Circuit breaker](../policies/circuit-breaker.md)).

<!-- snippet: spring-feature-circuit-breaker -->
```java
@Service
public class InventoryService {

    private final InventoryClient inventory;

    public InventoryService(InventoryClient inventory) {
        this.inventory = inventory;
    }

    @CircuitBreaker(name = "inventory")   // thresholds in application.yml
    public int stock(String sku) {
        return inventory.stock(sku);
    }
}
```

<!-- snippet: spring-feature-circuit-breaker-yaml -->
```yaml
resilience4cata:
  instances:
    inventory:
      circuit-breaker:
        window-size: 20
        minimum-calls: 10
        failure-rate-threshold: 50
        wait-in-open: 30s
        half-open-calls: 2
```

**Combined.** A warehouse API that drops connections now and then, and is sometimes down for minutes.

<!-- snippet: spring-feature-circuit-breaker-combined -->
```java
@Retry(name = "warehouse", maxAttempts = 2, delay = "100ms", retryOn = ResourceAccessException.class)
@CircuitBreaker(name = "warehouse")   // inside the retry: it records every attempt
public int available(String sku) {
    return warehouse.available(sku);
}
```

<!-- snippet: spring-feature-circuit-breaker-combined-yaml -->
```yaml
resilience4cata:
  instances:
    warehouse:               # one name: the retry and the breaker keys sit together
      retry.max-attempts: 2
      circuit-breaker:
        window-size: 10
        minimum-calls: 4
        wait-in-open: 20s
```

The breaker is inside the retry, so it records every attempt. With `minimum-calls: 4` from the YAML, two failed calls of two attempts each open it. The next call fails at once with `CallNotPermittedException`, which a retry never retries, without reaching the client. Both policies are named `warehouse`, so their keys sit under one entry.

From the defaults up: [Circuit breaker](../policies/circuit-breaker.md#simple-to-complete). Step by step: [Combining policies](combining.md#circuit-breaker).

### Rate limiter :id=feature-rate-limiter

A rate limiter keeps the application under a quota, such as the calls per second a partner's API allows. It counts
the calls of one JVM, so with several replicas of the application give each its share of the quota. With
`max-wait: 0s` (the default) a call over the quota fails at once with `RateLimitExceededException`, which the advice
[below](#feature-rejections) turns into 429; a longer `max-wait` makes the caller wait for a permit instead, holding
its request thread meanwhile. Rejections are counted by `r4c.calls.rejected` with `kind=ratelimiter`
([Rate limiter](../policies/rate-limiter.md)).

<!-- snippet: spring-feature-rate-limiter -->
```java
@Service
public class PartnerCatalog {

    private final PartnerClient partner;

    public PartnerCatalog(PartnerClient partner) {
        this.partner = partner;
    }

    @RateLimiter(name = "partner-api")   // one quota for every caller in this application
    public String lookup(String sku) {
        return partner.lookup(sku);
    }
}
```

<!-- snippet: spring-feature-rate-limiter-yaml -->
```yaml
resilience4cata:
  instances:
    partner-api:
      rate-limiter:
        permits: 5           # the partner's quota: 5 calls per second
        period: 1s
        max-wait: 0s         # over the quota: rejected at once, no request thread held
```

**Combined.** A CRM that allows a few calls per second (`rate-limiter.permits` under `resilience4cata.instances.crm`) and answers 503 now and then.

<!-- snippet: spring-feature-rate-limiter-combined -->
```java
@Retry(name = "crm", maxAttempts = 2, delay = "100ms", retryOn = HttpServerErrorException.class)
@RateLimiter(name = "crm")   // inside the retry: every attempt takes a permit
public String contact(String id) {
    return crm.contact(id);
}
```

The limiter is inside the retry, so every attempt takes a permit: a call retried after a 503 uses two. A call over the quota fails with `RateLimitExceededException`, which is not in `retryOn`, so it is not retried; behind a controller, [`ResilienceErrors`](#feature-rejections) turns it into a 429.

From the defaults up: [Rate limiter](../policies/rate-limiter.md#simple-to-complete). Step by step: [Combining policies](combining.md#rate-limiter).

### Bulkhead :id=feature-bulkhead

A bulkhead caps the calls that run at once in a method, so that one slow dependency cannot take every request thread
of Tomcat, or, with `spring.threads.virtual.enabled=true`, pile up without any bound. In a web application keep
`max-wait` at 0: a request waiting for a slot holds its thread. A full bulkhead throws `BulkheadFullException`, a
`CallRejectedException` (503 [below](#feature-rejections)); the gauge `r4c.bulkhead.concurrent.calls` and the
endpoint show how full it is ([Bulkhead](../policies/bulkhead.md)).

<!-- snippet: spring-feature-bulkhead -->
```java
@Service
public class ReportService {

    private final ReportRenderer renderer;

    public ReportService(ReportRenderer renderer) {
        this.renderer = renderer;
    }

    @Bulkhead(name = "reports")   // slow renders may not take every request thread
    public String render(String reportId) {
        return renderer.render(reportId);
    }
}
```

<!-- snippet: spring-feature-bulkhead-yaml -->
```yaml
resilience4cata:
  instances:
    reports:
      bulkhead:
        max-concurrent: 2
        max-wait: 0s
```

**Combined.** An export that renders a large file: at most two at once, and never one for more than ten seconds.

<!-- snippet: spring-feature-bulkhead-combined -->
```java
@Bulkhead(name = "exports", maxConcurrent = 2)
@Timeout("10s")                      // outside the bulkhead: a slot is held only while the export runs
@Fallback(method = "exportLater")
public String export(String id) {
    return exports.export(id);
}

protected String exportLater(String id, BulkheadFullException full) {
    return "export " + id + " queued";   // only when both slots are taken
}
```

The timeout is outside the bulkhead (the default order), so a slot is held only while the export runs. A third export while two run gets the fallback, which takes only `BulkheadFullException`: a timeout still reaches the caller as `CallTimeoutException`.

From the defaults up: [Bulkhead](../policies/bulkhead.md#simple-to-complete). Step by step: [Combining policies](combining.md#bulkhead).

### Adaptive limit :id=feature-adaptive-limit

Use it instead of a bulkhead when you cannot pick the number: a search cluster shared with other applications, a
service that autoscales. The limit starts at `initial-limit` and then moves between `min-limit` and `max-limit` as the
latency changes; a call over the current limit fails at once with `AdaptiveLimitFullException` (503
[below](#feature-rejections)). The current limit is the gauge `r4c.adaptivelimit.limit`, and is in the endpoint's
answer (`GET /actuator/resilience4cata/search`). Like a bulkhead, it limits one JVM
([Adaptive limit](../policies/adaptive-limit.md)).

<!-- snippet: spring-feature-adaptive-limit -->
```java
@Service
public class SearchService {

    private final SearchBackend backend;

    public SearchService(SearchBackend backend) {
        this.backend = backend;
    }

    @AdaptiveLimit(name = "search")   // a shared cluster: its capacity changes with everyone's load
    public List<String> search(String query) {
        return backend.search(query);
    }
}
```

<!-- snippet: spring-feature-adaptive-limit-yaml -->
```yaml
resilience4cata:
  instances:
    search:
      adaptive-limit:
        initial-limit: 4
        min-limit: 2
        max-limit: 64
```

**Combined.** A product search on a shared index, where an empty page is better than an error.

<!-- snippet: spring-feature-adaptive-limit-combined -->
```java
@AdaptiveLimit(name = "product-search")
@Timeout("500ms")                    // inside the limit: a timeout is a drop that lowers it
@Fallback(method = "emptyPage")
public List<String> search(String query) {
    return index.search(query);
}

protected List<String> emptyPage(String query, AdaptiveLimitFullException overloaded) {
    return List.of();                // an empty page instead of a 503
}
```

The timeout is inside the limit, so a search slower than 500 ms counts as a drop and lowers the limit (`dropOn` includes `CallTimeoutException` by default). A search over the current limit is rejected at once, and the fallback returns an empty page instead of the 503 of [`ResilienceErrors`](#feature-rejections).

From the defaults up: [Adaptive limit](../policies/adaptive-limit.md#simple-to-complete). Step by step: [Combining policies](combining.md#adaptive-limit).

### Timeout :id=feature-timeout

A sync `@Timeout` interrupts the thread that runs the call, here a request thread, and the call stops only if it
reacts to the interrupt; the flag is cleared before `CallTimeoutException` is thrown. So keep the HTTP client's own
connect and read timeouts, with `@Timeout` as the upper bound. A sibling fallback that takes `CallTimeoutException`
handles timeouts only. On a method that returns a `CompletableFuture` nothing is interrupted: the future fails with
`CallTimeoutException` and the client's future is cancelled; returned from a Spring MVC controller, the failure still
reaches your `@ExceptionHandler` (504 [below](#feature-rejections)). `@Timeout` has no `name`, so its YAML key is the
method's derived id, in brackets ([Timeout](../policies/timeout.md)).

<!-- snippet: spring-feature-timeout -->
```java
@Service
public class ExchangeRates {

    private final RatesClient client;
    private final Map<String, String> lastKnown = new ConcurrentHashMap<>();

    public ExchangeRates(RatesClient client) {
        this.client = client;
    }

    @Timeout("2s")
    @Fallback(method = "lastKnownRate")
    public String rate(String currency) {
        String rate = client.fetch(currency);
        lastKnown.put(currency, rate);
        return rate;
    }

    // takes CallTimeoutException: only a timeout falls back, other failures reach the caller
    protected String lastKnownRate(String currency, CallTimeoutException timeout) {
        return lastKnown.getOrDefault(currency, "unavailable");
    }

    @Timeout("2s")
    public CompletableFuture<String> rateAsync(String currency) {
        return client.fetchAsync(currency);   // fails with CallTimeoutException, no thread is interrupted
    }
}
```

<!-- snippet: spring-feature-timeout-yaml -->
```yaml
resilience4cata:
  instances:
    "[dev.resilience4cata.spring.features.ExchangeRates#rateAsync(java.lang.String)]":
      timeout.value: 3s
```

**Combined.** A tax service that sometimes hangs, called on a request that must answer within three seconds.

<!-- snippet: spring-feature-timeout-combined -->
```java
@TimeBudget("3s")                    // 2 × 1s + a wait of 200ms = 2.2s: checked when you compile
@Retry(name = "tax", maxAttempts = 2, delay = "200ms",
        retryOn = {ResourceAccessException.class, CallTimeoutException.class})
@Timeout("1s")
public String rate(String region) {
    return taxes.rate(region);
}
```

The timeout is inside the retry, so each attempt gets its own second and a hung attempt is retried. `@TimeBudget` adds up the worst case, 2 × 1 s plus the 200 ms wait, when you compile, and again with the YAML's values when the bean is created ([time budget](../policies/README.md#time-budget)).

From the defaults up: [Timeout](../policies/timeout.md#simple-to-complete). Step by step: [Combining policies](combining.md#timeout).

### Hedge :id=feature-hedge

Hedging is for idempotent reads from replicas whose slowest answers are far slower than the usual ones: when the
first attempt has no answer after `delay`, a second one starts, the first answer wins and the other attempt's future
is cancelled. The method must return a `CompletableFuture` (or a `Mono`); return it from the controller as it is. Set
`delay` in YAML from the latency you measure, and watch `r4c.hedge.hedged` and `r4c.hedge.won`. Like a retry, a hedge
on a `@Transactional` method of an annotated class fails the startup with [`R4C-SPR-004`](../errors.md#r4c-spr-004)
([Hedge](../policies/hedge.md)).

<!-- snippet: spring-feature-hedge -->
```java
@Service
public class PriceService {

    private final PriceReplicas replicas;

    public PriceService(PriceReplicas replicas) {
        this.replicas = replicas;
    }

    @Hedge(name = "prices", delay = "50ms")   // a read: safe to send twice
    public CompletableFuture<String> price(String sku) {
        return replicas.price(sku);
    }
}
```

<!-- snippet: spring-feature-hedge-yaml -->
```yaml
resilience4cata:
  instances:
    prices:
      hedge.delay: 80ms      # about the replicas' p95 latency
```

**Combined.** A stock level read from two replicas, with a cap on each attempt and an answer when both fail.

<!-- snippet: spring-feature-hedge-combined -->
```java
@Hedge(name = "stock-levels", delay = "50ms")
@Timeout("300ms")                    // per attempt: the hedge's second attempt gets its own 300 ms
@Fallback(method = "unknownLevel")
public CompletableFuture<Integer> level(String sku) {
    return replicas.level(sku);
}

protected Integer unknownLevel(String sku, Exception failure) {
    return -1;                       // both attempts failed or timed out
}
```

The timeout is inside the hedge, so each attempt gets its own 300 ms: the second, started 50 ms after the first, times out 50 ms after it. The first attempt to answer wins; when both have failed or timed out, the fallback answers `-1`.

From the defaults up: [Hedge](../policies/hedge.md#simple-to-complete). Step by step: [Combining policies](combining.md#hedge).

### Fallback :id=feature-fallback

The fallback is the outermost layer, so it sees the final outcome: the last failure once the retries give up, and
every rejection and timeout. Write it as a sibling method of the bean (not `private`): it runs on the bean, so it can
use its injected collaborators. A handler class (`@Fallback(value = …)`) is created with its no-argument constructor,
not by Spring, so nothing is injected into it. Let the failures that your `@ExceptionHandler`s should see through with
`skipOn`, such as a 4xx that means a bug; each fallback that answers is counted by `r4c.fallback.applied`
([Fallback](../policies/fallback.md)).

<!-- snippet: spring-feature-fallback -->
```java
@Service
public class RecommendationService {

    private final RecommendationClient recommendations;
    private final PopularItems popular;

    public RecommendationService(RecommendationClient recommendations, PopularItems popular) {
        this.recommendations = recommendations;
        this.popular = popular;
    }

    @Fallback(method = "popularItems", skipOn = HttpClientErrorException.class)   // a 4xx is a bug: let it through
    @CircuitBreaker(name = "recommendations")
    public List<String> forUser(String userId) {
        return recommendations.forUser(userId);
    }

    protected List<String> popularItems(String userId, Exception failure) {
        return popular.top(3);   // runs on the bean, with its injected fields
    }
}
```

**Combined.** A profile service that drops connections now and then, where a guest profile is a fine answer and a 4xx is a bug.

<!-- snippet: spring-feature-fallback-combined -->
```java
@Fallback(method = "guestProfile", skipOn = HttpClientErrorException.class)
@Retry(name = "profiles", maxAttempts = 3, delay = "100ms", retryOn = ResourceAccessException.class)
public String profile(String userId) {
    return profiles.profile(userId);
}

protected String guestProfile(String userId, Exception lastFailure) {
    return "guest profile";          // after the last attempt, with its failure
}
```

The fallback is outermost, so it runs once the retries give up, with the last failure. A 4xx is not in `retryOn`, so it is not retried, and `skipOn` lets it through the fallback to the caller.

From the defaults up: [Fallback](../policies/fallback.md#simple-to-complete). Step by step: [Combining policies](combining.md#fallback).

### Combining and ordering :id=feature-combining

A typical stack on a call to another service. By default the breaker is inside the retry and records every attempt;
`@PolicyOrder({CIRCUIT_BREAKER, RETRY})` makes it record each operation once, and an open breaker then rejects the
call before the first attempt. The fallback stays outermost whatever the order. Policies with the same `name` share
one YAML entry, with a key per policy ([changing the order](../policies/README.md#changing-the-order)).

<!-- snippet: spring-feature-combining -->
```java
@Service
public class CatalogService {

    private final CatalogClient catalog;
    private final Map<String, String> lastKnown = new ConcurrentHashMap<>();

    public CatalogService(CatalogClient catalog) {
        this.catalog = catalog;
    }

    @Fallback(method = "lastKnownProduct")
    @Retry(name = "catalog", maxAttempts = 3, delay = "100ms", retryOn = ResourceAccessException.class)
    @CircuitBreaker(name = "catalog")
    @Timeout("1s")
    @Bulkhead(name = "catalog", maxConcurrent = 20)
    @PolicyOrder({CIRCUIT_BREAKER, RETRY})   // the breaker records each operation once, not each attempt
    public String product(String sku) {
        String product = catalog.product(sku);
        lastKnown.put(sku, product);
        return product;
    }

    protected String lastKnownProduct(String sku, Exception failure) {
        return lastKnown.getOrDefault(sku, "unavailable");
    }
}
```

<!-- snippet: spring-feature-combining-yaml -->
```yaml
resilience4cata:
  instances:
    catalog:                 # one name for the method's retry, breaker and bulkhead
      retry.max-attempts: 4
      circuit-breaker.failure-rate-threshold: 25
      bulkhead.max-concurrent: 50
```

### Pipeline :id=feature-pipeline

For code you cannot annotate (a third-party SDK, a generated client), inject the `ResilienceRegistry` bean and build a
[`Pipeline`](pipeline.md) once, in the constructor; it is immutable and thread-safe, so every call reuses it. Its
policies are the registry's: `resilience4cata.instances.geocoder.*` configures them, and they appear in the endpoint,
the metrics and the health indicator like the annotated ones. A pipeline built after the startup (on first use, in a
`@Lazy` bean) does not exist yet when the instance keys are checked: see `verify-instances` in
[configuration](spring-configuration.md#configuration).

<!-- snippet: spring-feature-pipeline -->
```java
@Component
public class Geocoding {

    private final LegacyGeocoder geocoder;   // a third-party client: its classes cannot be annotated
    private final Pipeline<String> pipeline;

    public Geocoding(LegacyGeocoder geocoder, ResilienceRegistry registry) {
        this.geocoder = geocoder;
        this.pipeline = Pipeline.builder(registry, "geocoder", String.class)   // built once, at startup
                .retry(r -> r.maxAttempts(3).delay(Duration.ofMillis(100)))
                .circuitBreaker()
                .timeout(t -> t.timeout(Duration.ofSeconds(1)))
                .fallback(failure -> "unknown")
                .build();
    }

    public String city(String postcode) {
        return pipeline.execute(() -> geocoder.city(postcode));
    }
}
```

### Rejections as HTTP statuses :id=feature-rejections

Unhandled, a rejection is a 500 like any other exception. One `@RestControllerAdvice` gives each its status:
`CallRejectedException`, the parent of every rejection (open breaker, full bulkhead or adaptive limit, rate limiter),
becomes 503; its subclass `RateLimitExceededException` 429 with `Retry-After`; and `CallTimeoutException` 504, also
for a `CompletableFuture` returned by a controller. Spring picks the most specific `@ExceptionHandler`, whatever the
order of the methods. Rejections have no stack trace (one instance per policy is thrown again and again), and `id()`
names the instance that rejected the call. A `@Fallback` on the method handles a rejection before the advice sees it.

<!-- snippet: spring-feature-rejections -->
```java
@RestControllerAdvice
public class ResilienceErrors {

    @ExceptionHandler(RateLimitExceededException.class)   // the most specific handler wins
    ResponseEntity<ProblemDetail> tooManyRequests(RateLimitExceededException e) {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .header(HttpHeaders.RETRY_AFTER, "1")
                .body(ProblemDetail.forStatusAndDetail(HttpStatus.TOO_MANY_REQUESTS, e.getMessage()));
    }

    @ExceptionHandler(CallRejectedException.class)   // an open breaker, a full bulkhead or adaptive limit
    ProblemDetail unavailable(CallRejectedException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, e.getMessage());
    }

    @ExceptionHandler(CallTimeoutException.class)
    ProblemDetail timedOut(CallTimeoutException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.GATEWAY_TIMEOUT, e.getMessage());
    }
}
```

### Request deadlines :id=feature-deadlines

*Since 1.4.0.*

A [deadline](deadlines.md) opened where the request arrives reaches every annotated bean the request calls, so a
nested call gets only the time the caller has left. Spring MVC runs the controller on the thread of the filter chain,
so one servlet filter opens it, here from a header in which the client says how long it will wait:

<!-- snippet: spring-request-deadline-filter -->
```java
@Component
public class RequestDeadlineFilter extends OncePerRequestFilter {

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String header = request.getHeader("X-Request-Timeout");   // milliseconds, sent by the caller
        Duration allowed = header != null ? Duration.ofMillis(Long.parseLong(header)) : Duration.ofSeconds(2);
        try {
            Deadline.after(allowed).call(() -> {
                chain.doFilter(request, response);   // the controller, and every protected call it makes
                return null;
            });
        } catch (IOException | ServletException | RuntimeException e) {
            throw e;
        } catch (Exception e) {   // never: with two checked exceptions, call() declares their common type
            throw new ServletException(e);
        }
    }
}
```

`call` lets a checked exception through unchanged, but `doFilter` throws two, so `call` declares their common
supertype, `Exception`: the first `catch` rethrows them as they are. Inside the deadline, a `@Timeout` waits at most
the time left, a `@Retry` starts no attempt once no time is left after its delay (it gives up with `reason=deadline` on
`r4c.retry.gave.up`), and a call that starts with no time left fails with `DeadlineExceededException` without
reaching the method. That exception is a `CallRejectedException`, which the advice [above](#feature-rejections)
answers with 503; a more specific handler answers 504, as for a timeout:

<!-- snippet: spring-request-deadline-status -->
```java
@ExceptionHandler(DeadlineExceededException.class)   // more specific than CallRejectedException's 503
ProblemDetail outOfTime(DeadlineExceededException e) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.GATEWAY_TIMEOUT, e.getMessage());
}
```

A controller that returns the `CompletableFuture` of an asynchronous bean gets the deadline too: the attempts its
retry starts later on other threads, after the filter has returned, still have it. The same filter works on
[Spring Boot 3](spring.md#spring-boot-3).

**Not with Spring WebFlux.** A `WebFilter` returns before the handler runs, on whichever thread subscribes later, so a
deadline it opens reaches nothing; and the policies of `Mono` and `Flux` methods do not read deadlines yet
([deadlines](deadlines.md#small-print)). A WebFlux handler that makes a blocking annotated call on another scheduler
can open a deadline around that call itself.
