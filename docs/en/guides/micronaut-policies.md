# Micronaut: every policy

Each policy on a realistic Micronaut bean, with the values operators tune in the configuration.

## Every feature, the Micronaut way :id=features

Each policy below is shown on a bean as a Micronaut application would write it: an annotated class compiled with
`-Ar4c.inject=micronaut` ([annotated classes](micronaut-beans.md#classes)), or an annotated interface whose implementation is marked
`@ResilientBean` ([annotated interfaces](micronaut-beans.md#interfaces)). Instance ids are tuned in `application.yml` under
`resilience4cata.instances.<id>` ([configuration](micronaut-configuration.md#configuration)), and every instance shows up in the metrics, the
health indicator and the `/resilience4cata` endpoint ([management](micronaut-observability.md#management)). The policy pages have the full list
of attributes. `RemoteApi` in the snippets stands for your HTTP client.

### Retry :id=feature-retry

Put `@Retry` on the method of the bean that makes the remote call. In an annotated class, calls on `this` are retried
too (`products` below), unlike with Micronaut's own `@Retryable`. Give the policy a `name` to tune it under
`resilience4cata.instances.<name>`: those keys win over the annotation's values unless it is `locked`. Each retry is
counted in `r4c.retry.retries` ([Retry](../policies/retry.md)).

<!-- snippet: micronaut-feature-retry -->
```java
@Singleton
public class CatalogService {

    private final RemoteApi catalog;

    public CatalogService(RemoteApi catalog) {
        this.catalog = catalog;
    }

    @Retry(name = "catalog", maxAttempts = 3, delay = "200ms") // application.yml can change both
    public String product(String sku) {
        return catalog.get("/products/" + sku);
    }

    public String products(String first, String second) {
        return product(first) + ", " + product(second); // calls on this are retried too
    }
}
```

<!-- snippet: micronaut-feature-retry-yaml -->
```yaml
resilience4cata:
  instances:
    catalog:                 # the name of @Retry(name = "catalog")
      retry:
        max-attempts: 4      # wins over the annotation's 3, unless it is locked
        delay: 100ms
```

Do not put `@Transactional` on the same method of an annotated class: Micronaut's transaction would wrap every
attempt, so the startup fails with [`R4C-MN-005`](../errors.md#r4c-mn-005). Move the transaction to the bean that the
retried method calls, or declare the retry on an interface ([annotated classes](micronaut-beans.md#classes)).

### Circuit breaker :id=feature-circuit-breaker

A breaker is shared by name, so the methods and beans that call one dependency should use the same `name`. Here it is
declared on an interface and the implementation is a `@ResilientBean`: inject `PaymentGateway`, and the bean you get
is the generated wrapper. While the breaker is open, calls fail at once with `CallNotPermittedException`, without
reaching the provider ([Circuit breaker](../policies/circuit-breaker.md)).

<!-- snippet: micronaut-feature-circuit-breaker -->
```java
@CircuitBreaker(name = "payments") // tuned in application.yml
public interface PaymentGateway {

    String charge(String order);
}
```

<!-- snippet: micronaut-feature-circuit-breaker-bean -->
```java
@Singleton
@ResilientBean(PaymentGateway.class) // inject PaymentGateway: the bean is PaymentGateway$Resilient
public class HttpPaymentGateway implements PaymentGateway {

    private final RemoteApi provider;

    public HttpPaymentGateway(RemoteApi provider) {
        this.provider = provider;
    }

    @Override
    public String charge(String order) {
        return provider.get("/charges/" + order);
    }
}
```

<!-- snippet: micronaut-feature-circuit-breaker-yaml -->
```yaml
resilience4cata:
  instances:
    payments:
      circuit-breaker:
        window-size: 20
        minimum-calls: 5
        failure-rate-threshold: 50
        wait-in-open: 30s
```

`GET /resilience4cata/payments` shows the breaker's state, and `POST /resilience4cata/payments` with
`{"circuitBreaker": "force-open"}` or `{"circuitBreaker": "reset"}` opens or closes it by hand. The health indicator
lists it and stays UP while it is open, unless `payments` is in `resilience4cata.micronaut.health.down-when-open`; the
gauge `r4c.circuitbreaker.state` and the counter `r4c.circuitbreaker.transitions` follow it ([management](micronaut-observability.md#management)).

### Rate limiter :id=feature-rate-limiter

A rate limiter on a singleton bean is one quota for the whole application instance: every request, controller and job
that calls the bean shares its permits. A call over the quota fails at once with `RateLimitExceededException`, which
[a handler](#feature-rejections) turns into `429 Too Many Requests`; set `maxWait` to let callers wait for the next
permit instead ([Rate limiter](../policies/rate-limiter.md)). Rejections are counted in `r4c.calls.rejected` with
`kind=ratelimiter`.

<!-- snippet: micronaut-feature-rate-limiter -->
```java
@Singleton
public class GeocodingService {

    private final RemoteApi geocoder;

    public GeocodingService(RemoteApi geocoder) {
        this.geocoder = geocoder;
    }

    @RateLimiter(name = "geocoding", permits = 5, period = "1s") // the provider's quota, for every caller of the bean
    public String coordinates(String address) {
        return geocoder.get("/geocode/" + address);
    }
}
```

The quota is per JVM: with three replicas of the service, the provider sees up to three times the rate. Divide
`permits` by the number of replicas in each environment's `application-<environment>.yml`
(`resilience4cata.instances.geocoding.rate-limiter.permits`).

### Bulkhead :id=feature-bulkhead

A bulkhead caps how many requests are inside a slow dependency at the same time, so that it cannot take every thread
of Micronaut's blocking executor. It is a semaphore on the caller's thread, with no thread pool of its own. A full
bulkhead rejects at once with `BulkheadFullException` (503 with [the handlers below](#feature-rejections)), or waits up
to `maxWait` ([Bulkhead](../policies/bulkhead.md)). The gauges `r4c.bulkhead.concurrent.calls` and
`r4c.bulkhead.max.concurrent` show how close it is to full.

<!-- snippet: micronaut-feature-bulkhead -->
```java
@Singleton
public class ReportService {

    private final RemoteApi renderer;

    public ReportService(RemoteApi renderer) {
        this.renderer = renderer;
    }

    @Bulkhead(name = "reports", maxConcurrent = 2) // two renders at a time; a third caller is rejected at once
    public String render(String id) {
        return renderer.get("/reports/" + id);
    }
}
```

### Adaptive limit :id=feature-adaptive-limit

When you cannot tell how many concurrent calls a dependency can take, `@AdaptiveLimit` finds the limit from the
calls' latency and rejects the excess at once with `AdaptiveLimitFullException`. Keep a `@Timeout` with it: a timeout
inside the limit tells it that the dependency is overloaded ([Adaptive limit](../policies/adaptive-limit.md)). On an
async method a pending future holds its slot until it completes, so the limit counts calls in flight, not threads.
The gauge `r4c.adaptivelimit.limit` shows where the limit is.

<!-- snippet: micronaut-feature-adaptive-limit -->
```java
public interface SearchClient {

    @AdaptiveLimit(name = "search", initialLimit = 10, maxLimit = 100)
    @Timeout("2s") // inside the limit: a timeout is a drop, and the limit backs off
    CompletableFuture<String> search(String query);
}
```

<!-- snippet: micronaut-feature-adaptive-limit-bean -->
```java
@Singleton
@ResilientBean(SearchClient.class)
public class HttpSearchClient implements SearchClient {

    private final RemoteApi index;

    public HttpSearchClient(RemoteApi index) {
        this.index = index;
    }

    @Override
    public CompletableFuture<String> search(String query) {
        return index.getAsync("/search?q=" + query); // a pending future holds its slot until it completes
    }
}
```

A Micronaut declarative `@Client` interface can carry the policies itself
([Declarative HTTP clients](micronaut-beans.md#declarative-clients)).

### Timeout :id=feature-timeout

A synchronous `@Timeout` interrupts the calling thread when the call runs too long. In a controller that thread must be
one of the blocking executor's, never Netty's event loop: annotate the controller with
`@ExecuteOn(TaskExecutors.BLOCKING)` ([below](#feature-rejections)). An asynchronous method's future fails with
`CallTimeoutException` instead, and the future that the method returned is cancelled. Where your HTTP client has its
own read timeout, set it below `@Timeout` ([Timeout](../policies/timeout.md)).

<!-- snippet: micronaut-feature-timeout -->
```java
@Singleton
public class PricingService {

    private final RemoteApi prices;

    public PricingService(RemoteApi prices) {
        this.prices = prices;
    }

    @Timeout("2s")                       // interrupts the calling thread after 2 s
    @Fallback(method = "listPrice")
    public String price(String sku) {
        return prices.get("/prices/" + sku);
    }

    protected String listPrice(String sku) { // not private: the generated subclass calls it
        return "list price of " + sku;
    }

    @Timeout("2s")                       // fails the future after 2 s, and cancels the one it got
    public CompletableFuture<String> priceAsync(String sku) {
        return prices.getAsync("/prices/" + sku);
    }
}
```

A timeout has no `name`: its instance id is `<type>#<method>(<parameter types>)`, written in double quotes inside YAML
keys ([configuration](micronaut-configuration.md#configuration)).

### Hedge :id=feature-hedge

`@Hedge` needs an asynchronous method and an idempotent call: when the first attempt has no answer after `delay`, it
starts a second one and keeps the first success. A controller can return the `CompletableFuture` as it is, so no
thread waits for either attempt. Hedges are capped by a budget, which the endpoint's snapshot shows, and counted in
`r4c.hedge.hedged` and `r4c.hedge.won` ([Hedge](../policies/hedge.md)).

<!-- snippet: micronaut-feature-hedge -->
```java
@Singleton
public class QuoteService {

    private final RemoteApi replicas;

    public QuoteService(RemoteApi replicas) {
        this.replicas = replicas;
    }

    @Hedge(delay = "100ms")  // a read that is safe to repeat: no answer in 100 ms, ask again
    @Timeout("1s")           // per attempt
    public CompletableFuture<String> quote(String sku) {
        return replicas.getAsync("/quotes/" + sku);
    }
}
```

### Fallback :id=feature-fallback

In an annotated class the fallback method runs on the bean itself, so it can use the bean's injected collaborators,
here a local list of bestsellers. It sees the final outcome: the last failure once the retries give up, or a
rejection. Use `skipOn` for failures that should stay errors, such as a bad request ([Fallback](../policies/fallback.md)).
A handler class (`@Fallback(SomeHandler.class)`) is created with its no-argument constructor, not by Micronaut, so
nothing is injected into it.

<!-- snippet: micronaut-feature-fallback -->
```java
@Singleton
public class RecommendationService {

    private final RemoteApi recommender;
    private final Bestsellers bestsellers; // another bean: the fallback can use it

    public RecommendationService(RemoteApi recommender, Bestsellers bestsellers) {
        this.recommender = recommender;
        this.bestsellers = bestsellers;
    }

    @Retry(maxAttempts = 2)
    @Fallback(method = "bestsellers", skipOn = IllegalArgumentException.class) // a bad request stays an error
    public List<String> forCustomer(String customer) {
        if (customer.isBlank()) {
            throw new IllegalArgumentException("customer is blank");
        }
        return List.of(recommender.get("/recommendations/" + customer));
    }

    protected List<String> bestsellers(String customer, Exception failure) {
        return bestsellers.top(3);
    }
}
```

### Combining and ordering :id=feature-combining

Stack the annotations on one method. The order you write them in does not matter: the policies nest in the
[default order](../policies/README.md#default-order), so each retry attempt goes through the breaker and gets its own
timeout, and the bulkhead holds a slot only while the method runs. `@PolicyOrder` changes it for one method: with
`{TIMEOUT, RETRY}`, one deadline covers every attempt and pause
([changing the order](../policies/README.md#changing-the-order)). The fallback always stays outermost.

<!-- snippet: micronaut-feature-combining -->
```java
@Singleton
public class ShippingService {

    private final RemoteApi carrier;

    public ShippingService(RemoteApi carrier) {
        this.carrier = carrier;
    }

    // Fallback -> Retry -> CircuitBreaker -> Timeout -> Bulkhead -> method, whatever the order written
    @Fallback(method = "flatRate")
    @Retry(maxAttempts = 3, delay = "200ms")
    @CircuitBreaker(name = "carrier")
    @Timeout("1s")
    @Bulkhead(name = "carrier", maxConcurrent = 20)
    public String rate(String parcel) {
        return carrier.get("/rates/" + parcel);
    }

    protected String flatRate(String parcel) {
        return "flat rate for " + parcel;
    }

    @PolicyOrder({TIMEOUT, RETRY}) // one 2 s deadline around every attempt and pause, not 2 s per attempt
    @Timeout("2s")
    @Retry(maxAttempts = 5, delay = "500ms", jitter = Jitter.NONE)
    @CircuitBreaker(name = "carrier")
    public String tracking(String parcel) {
        return carrier.get("/tracking/" + parcel);
    }
}
```

Both methods share the `carrier` breaker, so the failures of either open it for both.

### Pipeline :id=feature-pipeline

For a call you cannot annotate (a vendor's final class, a lambda, a policy chosen at run time), inject the
`ResilienceRegistry` and build a `Pipeline` once, in the bean's constructor. Its id is the instance id: it takes
`resilience4cata.instances.<id>` keys like an annotated policy, and appears under that id in the endpoint and the
metrics ([Pipeline API](pipeline.md)). Its instances exist once Micronaut has created the bean, so with lazy singletons
their keys are only checked then ([configuration](micronaut-configuration.md#configuration)).

<!-- snippet: micronaut-feature-pipeline -->
```java
@Singleton
public class ExchangeRates {

    private final LegacyRatesClient client; // a vendor's final class: nothing to annotate
    private final Pipeline<BigDecimal> rates;

    public ExchangeRates(LegacyRatesClient client, ResilienceRegistry registry) {
        this.client = client;
        this.rates = Pipeline.builder(registry, "exchange-rates", BigDecimal.class) // the instance id
                .retry(r -> r.maxAttempts(3).delay(Duration.ofMillis(100)))
                .circuitBreaker()
                .timeout(t -> t.timeout(Duration.ofSeconds(1)))
                .build(); // once, when Micronaut creates the bean
    }

    public BigDecimal rate(String from, String to) throws IOException {
        return rates.execute(() -> client.rate(from, to)); // throws what the call throws
    }
}
```

<!-- snippet: micronaut-feature-pipeline-yaml -->
```yaml
resilience4cata:
  instances:
    exchange-rates:          # the pipeline's id
      retry.max-attempts: 5
      circuit-breaker.failure-rate-threshold: 25
```

### Rejections as HTTP statuses :id=feature-rejections

Call the protected beans from controllers that run on the blocking executor, since retry pauses, bulkhead waits and
sync timeouts block the thread:

<!-- snippet: micronaut-feature-controller -->
```java
@Controller(value = "/shop", produces = MediaType.TEXT_PLAIN)
@ExecuteOn(TaskExecutors.BLOCKING) // pauses, waits and sync timeouts block the thread: never the event loop
public class ShopController {

    private final GeocodingService geocoding;
    private final ReportService reports;
    private final PaymentGateway payments;
    private final ShippingService shipping;

    public ShopController(GeocodingService geocoding, ReportService reports, PaymentGateway payments,
            ShippingService shipping) {
        this.geocoding = geocoding;
        this.reports = reports;
        this.payments = payments;
        this.shipping = shipping;
    }

    @Get("/geocode/{address}")
    String geocode(String address) {
        return geocoding.coordinates(address); // RateLimitExceededException: 429
    }

    @Get("/reports/{id}")
    String report(String id) {
        return reports.render(id); // BulkheadFullException: 503
    }

    @Get("/orders/{order}/charge")
    String charge(String order) {
        return payments.charge(order); // CallNotPermittedException: 503
    }

    @Get("/parcels/{parcel}/tracking")
    String tracking(String parcel) {
        return shipping.tracking(parcel); // CallTimeoutException: 504
    }
}
```

Then map the exceptions once, for the whole application, with `ExceptionHandler` beans. The four rejections share the
superclass `CallRejectedException`, and Micronaut picks the handler whose type is closest to the exception, so the
handler for `RateLimitExceededException` wins over the general one. The message names the instance.

<!-- snippet: micronaut-feature-rejections -->
```java
@Factory
public class RejectionHandlers {

    @Singleton // an open breaker, a full bulkhead or adaptive limit: the dependency has no capacity now
    ExceptionHandler<CallRejectedException, HttpResponse<?>> rejected() {
        return (request, e) -> HttpResponse.status(HttpStatus.SERVICE_UNAVAILABLE).body(e.getMessage());
    }

    @Singleton // a subclass of CallRejectedException: Micronaut picks the closest handler
    ExceptionHandler<RateLimitExceededException, HttpResponse<?>> rateLimited() {
        return (request, e) -> HttpResponse.status(HttpStatus.TOO_MANY_REQUESTS).body(e.getMessage());
    }

    @Singleton
    ExceptionHandler<CallTimeoutException, HttpResponse<?>> timedOut() {
        return (request, e) -> HttpResponse.status(HttpStatus.GATEWAY_TIMEOUT).body(e.getMessage());
    }
}
```

A controller's own `@Error(exception = ...)` methods do the same for that controller only. A server-sent event stream
that fails before its first event is answered with 500 whatever the handlers ([reactive beans](micronaut-beans.md#reactive)). In tests,
the `ManualClock` bean ([tests](micronaut-testing.md#testing)) drives retry pauses, rate limiter periods, timeouts and hedges without
sleeping.
