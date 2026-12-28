# Micronaut: every policy

Each policy on a realistic Micronaut bean, with the values operators tune in the configuration.

Each policy below is shown on a bean as a Micronaut application would write it: an annotated class compiled with
`-Ar4c.inject=micronaut` ([annotated classes](micronaut-beans.md#classes)), or an annotated interface whose implementation is marked
`@ResilientBean` ([annotated interfaces](micronaut-beans.md#interfaces)). Instance ids are tuned in `application.yml` under
`resilience4cata.instances.<id>` ([configuration](micronaut-configuration.md#configuration)), and every instance shows up in the metrics, the
health indicator and the `/resilience4cata` endpoint ([management](micronaut-observability.md#management)). The policy pages have the full list
of attributes. `RemoteApi` in the snippets stands for your HTTP client. Each section shows the policy on its own, with its YAML where it has one, and then combined with the policies it is usually used with.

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

**Combined.** A stock lookup through Micronaut's HTTP client, which can lose the connection or hang.

<!-- snippet: micronaut-feature-retry-combined -->
```java
@Singleton
public class InventoryService {

    private final RemoteApi inventory;

    public InventoryService(RemoteApi inventory) {
        this.inventory = inventory;
    }

    // no response (connection refused, reset) or no answer in time: try again; an HTTP error response: do not
    @Retry(name = "inventory", maxAttempts = 3, delay = "200ms",
            retryOn = {HttpClientException.class, CallTimeoutException.class},
            abortOn = HttpClientResponseException.class)
    @Timeout("1s") // per attempt
    public String stock(String sku) {
        return inventory.get("/stock/" + sku);
    }
}
```

`HttpClientResponseException` is a subclass of `HttpClientException`, and `abortOn` wins over `retryOn`: an error response such as a 404 is not repeated, while a refused or reset connection is. The timeout is inside the retry, so each attempt gets its own second, and `CallTimeoutException`, which is not an `HttpClientException`, is listed in `retryOn` so that an attempt that hangs is tried again. To retry some statuses, such as a 503, use a [classifier](classifiers.md).

From the defaults up: [Retry](../policies/retry.md#simple-to-complete). Step by step: [Combining policies](combining.md#retry).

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

**Combined.** A warehouse service that is down now and then, with a retry in front and an answer for when the breaker is open.

<!-- snippet: micronaut-feature-circuit-breaker-combined -->
```java
@Singleton
public class StockService {

    private final RemoteApi warehouse;

    public StockService(RemoteApi warehouse) {
        this.warehouse = warehouse;
    }

    @Fallback(method = "unknownStock")
    @Retry(maxAttempts = 2, delay = "100ms")
    @CircuitBreaker(name = "warehouse", windowSize = 10, minimumCalls = 4) // records every attempt
    public String level(String sku) {
        return warehouse.get("/levels/" + sku);
    }

    protected String unknownStock(String sku, CallNotPermittedException open) { // only while the breaker is open
        return "unknown";
    }
}
```

The breaker is inside the retry, so it records every attempt: with the service down, the second call's two attempts are the third and fourth failures, and the breaker opens. From then on the fallback answers "unknown" without calling the service. It takes only `CallNotPermittedException`, so while the breaker is closed a failure still reaches the caller.

From the defaults up: [Circuit breaker](../policies/circuit-breaker.md#simple-to-complete). Step by step: [Combining policies](combining.md#circuit-breaker).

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

**Combined.** A push provider that fails now and then, with a quota of three calls per second.

<!-- snippet: micronaut-feature-rate-limiter-combined -->
```java
@Singleton
public class NotificationService {

    private final RemoteApi provider;

    public NotificationService(RemoteApi provider) {
        this.provider = provider;
    }

    @Retry(maxAttempts = 2, delay = "100ms", abortOn = RateLimitExceededException.class) // over the quota: final
    @RateLimiter(name = "notifications", permits = 3, period = "1s") // inside the retry: every attempt takes a permit
    public String push(String device) {
        return provider.get("/push/" + device);
    }
}
```

The limiter is inside the retry, so every attempt takes a permit, retries included: a call that needed two attempts used two of the three. A call over the quota fails at once with `RateLimitExceededException`, and `abortOn` keeps the retry from trying again after its delay. Through a controller it becomes a 429 ([below](#feature-rejections)).

From the defaults up: [Rate limiter](../policies/rate-limiter.md#simple-to-complete). Step by step: [Combining policies](combining.md#rate-limiter).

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

**Combined.** A storage service behind both a bulkhead and a breaker, with one name for both.

<!-- snippet: micronaut-feature-bulkhead-combined -->
```java
@Singleton
public class ExportService {

    private final RemoteApi storage;

    public ExportService(RemoteApi storage) {
        this.storage = storage;
    }

    @CircuitBreaker(name = "exports", windowSize = 10, minimumCalls = 5) // counts the storage's failures...
    @Bulkhead(name = "exports", maxConcurrent = 2)                     // ...never a full bulkhead
    public String upload(String file) {
        return storage.get("/uploads/" + file);
    }
}
```

The breaker is outside the bulkhead and never records a `BulkheadFullException`: a burst that fills the two slots is your own load and does not open it, while failures of the storage do. With one `name`, both policies are tuned under `resilience4cata.instances.exports`.

From the defaults up: [Bulkhead](../policies/bulkhead.md#simple-to-complete). Step by step: [Combining policies](combining.md#bulkhead).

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

**Combined.** Search suggestions, where an empty list is better than an error when the service is saturated.

<!-- snippet: micronaut-feature-adaptive-limit-combined -->
```java
@Singleton
public class SuggestionService {

    private final RemoteApi suggester;

    public SuggestionService(RemoteApi suggester) {
        this.suggester = suggester;
    }

    @AdaptiveLimit(name = "suggestions", initialLimit = 2, maxLimit = 50)
    @Timeout("300ms")
    @Fallback(method = "noSuggestions")
    public CompletableFuture<List<String>> suggest(String prefix) {
        return suggester.getAsync("/suggest/" + prefix).thenApply(List::of);
    }

    protected CompletableFuture<List<String>> noSuggestions(String prefix, AdaptiveLimitFullException overloaded) {
        return CompletableFuture.completedFuture(List.of()); // over the limit: an empty list, at once
    }
}
```

A call over the current limit gets the fallback's empty list at once, without reaching the service, and the calls in flight go on. The timeout inside the limit tells it when the service is overloaded. The fallback takes only `AdaptiveLimitFullException`: other failures are not its business.

From the defaults up: [Adaptive limit](../policies/adaptive-limit.md#simple-to-complete). Step by step: [Combining policies](combining.md#adaptive-limit).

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

**Combined.** A weather service: two tries at most, each one bounded, and a total that the compiler checks.

<!-- snippet: micronaut-feature-timeout-combined -->
```java
@Singleton
public class ForecastService {

    private final RemoteApi weather;

    public ForecastService(RemoteApi weather) {
        this.weather = weather;
    }

    @TimeBudget("3s")                         // 2 × 1s + a wait of 500ms = 2.5s: checked when it compiles
    @Retry(maxAttempts = 2, delay = "500ms")
    @Timeout("1s")                            // per attempt
    public String forecast(String city) {
        return weather.get("/forecast/" + city);
    }
}
```

The timeout is inside the retry, so each attempt gets its own second, and the default `retryOn` (`Exception`) retries a `CallTimeoutException`: a service that hangs costs two cut attempts, then the caller gets the `CallTimeoutException`. `@TimeBudget` adds up the worst case when the class compiles, and again with the YAML values when the bean is created ([time budget](../policies/README.md#time-budget)).

From the defaults up: [Timeout](../policies/timeout.md#simple-to-complete). Step by step: [Combining policies](combining.md#timeout).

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

**Combined.** Fares read from replicas, behind a breaker.

<!-- snippet: micronaut-feature-hedge-combined -->
```java
@Singleton
public class FareService {

    private final RemoteApi replicas;

    public FareService(RemoteApi replicas) {
        this.replicas = replicas;
    }

    @Hedge(delay = "100ms")
    @CircuitBreaker(name = "fares") // each attempt, the hedge included, goes through the breaker
    @Fallback(method = "faresPaused")
    public CompletableFuture<String> fare(String route) {
        return replicas.getAsync("/fares/" + route);
    }

    protected CompletableFuture<String> faresPaused(String route, CallNotPermittedException open) {
        return CompletableFuture.completedFuture("fares are paused");
    }
}
```

The breaker is inside the hedge, so every attempt, the hedged one included, goes through it. While it is open, no replica is called and the fallback answers.

From the defaults up: [Hedge](../policies/hedge.md#simple-to-complete). Step by step: [Combining policies](combining.md#hedge).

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

**Combined.** A profile service that is sometimes slow and sometimes down, with a different answer for each.

<!-- snippet: micronaut-feature-fallback-combined -->
```java
@Singleton
public class ProfileService {

    private final RemoteApi profiles;

    public ProfileService(RemoteApi profiles) {
        this.profiles = profiles;
    }

    @Fallback(method = "degraded")
    @CircuitBreaker(name = "profiles")
    @Timeout("1s")
    public String profile(String user) {
        return profiles.get("/profiles/" + user);
    }

    protected String degraded(String user, CallTimeoutException slow) {
        return "basic profile of " + user;        // the service is slow: a smaller answer
    }

    protected String degraded(String user, CallNotPermittedException open) {
        return "profiles are paused";             // the breaker is open: say so
    }
}
```

The overloads choose by exception type: a `CallTimeoutException` gets a smaller answer, and a `CallNotPermittedException` says that the service is paused. No overload takes any other failure, such as an I/O error, so it reaches the caller.

From the defaults up: [Fallback](../policies/fallback.md#simple-to-complete). Step by step: [Combining policies](combining.md#fallback).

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

### Request deadlines :id=feature-deadlines

*Since 1.4.0.*

A [deadline](deadlines.md) opened where the request arrives reaches every annotated bean the request calls, so a
nested call gets only the time the caller has left. A deadline belongs to the thread that opens it, and Micronaut runs
an `@ExecuteOn(TaskExecutors.BLOCKING)` action on another thread than its server filters: a deadline opened in a
filter would not reach it. Open it around the action instead, with an around advice. The annotation:

<!-- snippet: micronaut-request-deadline-annotation -->
```java
@Around
@Retention(RUNTIME)
@Target({TYPE, METHOD})
public @interface RequestDeadline {
}
```

Its interceptor reads the header in which the client says how long it will wait, from the current request:

<!-- snippet: micronaut-request-deadline-interceptor -->
```java
@Singleton
@InterceptorBean(RequestDeadline.class)
public class RequestDeadlineInterceptor implements MethodInterceptor<Object, Object> {

    @Override
    public Object intercept(MethodInvocationContext<Object, Object> context) {
        Duration allowed = ServerRequestContext.currentRequest()
                .flatMap(request -> request.getHeaders().get("X-Request-Timeout", Long.class))   // milliseconds
                .map(Duration::ofMillis)
                .orElse(Duration.ofSeconds(2));
        return Deadline.after(allowed).call(context::proceed);   // on the controller's own thread
    }
}
```

And the controller carries it:

<!-- snippet: micronaut-request-deadline-controller -->
```java
@Controller(value = "/quotes", produces = MediaType.TEXT_PLAIN)
@ExecuteOn(TaskExecutors.BLOCKING)
@RequestDeadline   // every action runs inside the request's deadline
public class QuoteController {

    private final QuoteService quotes;

    public QuoteController(QuoteService quotes) {
        this.quotes = quotes;
    }

    @Get("/{sku}")
    String quote(String sku) {
        return quotes.quote(sku);
    }

    @Get("/async/{sku}")
    CompletableFuture<String> quoteAsync(String sku) {
        return quotes.quoteAsync(sku);   // later attempts, on other threads, keep the deadline
    }
}
```

Inside the deadline, a `@Timeout` waits at most the time left, a `@Retry` starts no attempt once no time is left after its delay (it
gives up with `reason=deadline` on `r4c.retry.gave.up`), and a call that starts with no time left fails with
`DeadlineExceededException` without reaching the method. The attempts an asynchronous retry starts later, after the
action has returned, keep the deadline. The time counts from when the action starts, not from when the request
arrived. `DeadlineExceededException` is a `CallRejectedException`, which the handlers [above](#feature-rejections)
answer with 503; a closer handler answers 504:

<!-- snippet: micronaut-request-deadline-status -->
```java
@Singleton // a subclass of CallRejectedException: closer than its 503 handler
ExceptionHandler<DeadlineExceededException, HttpResponse<?>> outOfTime() {
    return (request, e) -> HttpResponse.status(HttpStatus.GATEWAY_TIMEOUT).body(e.getMessage());
}
```

The same code runs on [Micronaut 4](micronaut.md#micronaut-4). **Not for reactive actions:** an action that returns a
`Mono` or a `Flux` runs its policies when it is subscribed, after the interceptor has returned, and those policies do
not read deadlines yet ([deadlines](deadlines.md#small-print)).
