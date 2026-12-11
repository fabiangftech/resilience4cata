# Micronaut

Use resilience4cata in a Micronaut 5 application: annotated beans are protected by the generated code, the
registry is configured from `application.yml`, and Micronaut's management module gets a health indicator, an
endpoint and metrics.

The module `resilience4cata-micronaut` (available from 0.5.0) adds nothing to the call path: there is no
`@Around` advice and no interceptor. A protected bean *is* the class that the annotation processor generated, so
a call costs what it costs without Micronaut.

**Requirements:** Micronaut 5.2 or newer (the module is compiled against Micronaut core 5.2.0, and its tests run both
on core 5.2.0 and on platform 5.2.2) and **Java 25**, which Micronaut 5 itself requires. This module is the one exception to
resilience4cata's Java 21 baseline: it is compiled with `--release 25`; every other module stays on Java 21.
For Micronaut 4 and Java 21, see [Micronaut 4](#micronaut-4).

## Install :id=install

Add the module and, as for any use of the annotations, the annotation processor
([installation](../start/installation.md)). The module brings `resilience4cata-core` and
`resilience4cata-config`. The compiler option `-Ar4c.inject=micronaut` makes the generated subclasses of
annotated classes Micronaut beans ([annotated classes](#classes)); it is not needed if you only annotate
interfaces.

<!-- tabs:start -->

#### **Gradle**

```groovy
plugins {
    id 'io.micronaut.application' version '5.0.2' // adds micronaut-inject-java to the processor path
}

dependencies {
    implementation platform('dev.resilience4cata:resilience4cata-bom:1.3.0')
    annotationProcessor platform('dev.resilience4cata:resilience4cata-bom:1.3.0')

    implementation 'dev.resilience4cata:resilience4cata-micronaut'
    compileOnly 'dev.resilience4cata:resilience4cata-annotations'
    annotationProcessor 'dev.resilience4cata:resilience4cata-processor'

    implementation 'dev.resilience4cata:resilience4cata-micrometer'   // optional: metrics
    implementation 'io.micronaut:micronaut-management'                // optional: health and endpoint
    testImplementation 'dev.resilience4cata:resilience4cata-testkit'  // optional: ManualClock
}

tasks.withType(JavaCompile).configureEach {
    options.compilerArgs.add('-Ar4c.inject=micronaut') // annotated classes become Micronaut beans
}
```

#### **Gradle (Kotlin)**

```kotlin
plugins {
    id("io.micronaut.application") version "5.0.2" // adds micronaut-inject-java to the processor path
}

dependencies {
    val r4cBom = platform("dev.resilience4cata:resilience4cata-bom:1.3.0")
    implementation(r4cBom)
    annotationProcessor(r4cBom)

    implementation("dev.resilience4cata:resilience4cata-micronaut")
    compileOnly("dev.resilience4cata:resilience4cata-annotations")
    annotationProcessor("dev.resilience4cata:resilience4cata-processor")

    implementation("dev.resilience4cata:resilience4cata-micrometer")   // optional: metrics
    implementation("io.micronaut:micronaut-management")                // optional: health and endpoint
    testImplementation("dev.resilience4cata:resilience4cata-testkit")  // optional: ManualClock
}

tasks.withType<JavaCompile>().configureEach {
    options.compilerArgs.add("-Ar4c.inject=micronaut") // annotated classes become Micronaut beans
}
```

#### **Maven**

```xml
<!-- with micronaut-parent as the parent, and resilience4cata-bom imported in <dependencyManagement> -->
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-micronaut</artifactId>
</dependency>
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-annotations</artifactId>
  <scope>provided</scope>
</dependency>

<!-- in the maven-compiler-plugin configuration -->
<annotationProcessorPaths combine.children="append">
  <!-- micronaut-parent already lists micronaut-inject-java: append ours -->
  <path>
    <groupId>dev.resilience4cata</groupId>
    <artifactId>resilience4cata-processor</artifactId>
    <version>1.3.0</version>
  </path>
</annotationProcessorPaths>
<compilerArgs combine.children="append">
  <arg>-Ar4c.inject=micronaut</arg>
</compilerArgs>
```

<!-- tabs:end -->

Without Micronaut's Gradle plugin, put `io.micronaut:micronaut-inject-java` on `annotationProcessor` yourself,
with the Micronaut platform BOM. **The order of the two processors does not matter**: Micronaut's never claims
annotations and ours claims only its own, so each sees everything (the module's build compiles the same sources
with both orders and compares the output). Lombok, if you use it, goes first, as Micronaut's own documentation
says ([with Lombok](annotated-classes.md#with-lombok)).

> Without the annotation processor nothing is generated, so creating a bean of an annotated class fails with
> [`R4C-MN-007`](../errors.md#r4c-mn-007), and a `@ResilientBean` with [`R4C-RT-003`](../errors.md#r4c-rt-003), instead
> of running them unprotected. The check reads class files (the annotations have `CLASS` retention), so it does not
> run in a native image. `resilience4cata.micronaut.allow-missing-processor=true` turns it off.

### Micronaut 4 :id=micronaut-4

For a Micronaut 4.10 application on Java 21, depend on `resilience4cata-micronaut4` (from 1.3.0) in place of
`resilience4cata-micronaut`; the BOM manages both. It is the same integration, built from the same sources for
Micronaut 4.10 and Java 21, so this guide applies: the same packages, properties, beans, error codes, health
indicator and endpoint. Put only one of the two modules on the class path.

```groovy
implementation 'dev.resilience4cata:resilience4cata-micronaut4'   // in place of resilience4cata-micronaut
```

Two differences, both from what Micronaut 4 lacks:

- Micronaut 4's compiler does not take the bean type that `@ResilientBean` sets, so write it next to it with
  `@Bean(typed = ...)`; without it the startup fails with [`R4C-MN-001`](../errors.md#r4c-mn-001), which says so.

<!-- not-compiled: Micronaut 4 only; resilience4cata-micronaut4's tests compile their fixtures this way -->
```java
@Singleton
@Bean(typed = Payments.class)        // Micronaut 4: next to @ResilientBean
@ResilientBean(Payments.class)
final class HttpPayments implements Payments { ... }
```

- When an annotated class and an annotated subclass of it are both beans, an unqualified lookup of the base class
  is ambiguous (Micronaut 5 resolves it to the base class's generated subclass). Mark the base class `@Primary`,
  which its generated subclass carries too, or inject it qualified.

It is tested on Micronaut platform 4.10.0, the oldest supported, and on the latest 4.10, with the Micronaut 5
module's own tests. The project's CI also builds a Micronaut 4 application as a native image and tests in it the
shared scenarios, `@ResilientBean` interfaces, configuration from YAML, and `Mono` and `Flux` methods.

## Annotated classes :id=classes

Annotate the class itself; this is the recommended style, as calls on `this` are protected too:

<!-- snippet: micronaut-class -->
```java
@Singleton
public class OrderService {

    private final OrderRepository orders;

    public OrderService(OrderRepository orders) {
        this.orders = orders;
    }

    @Retry(maxAttempts = 3, delay = "100ms")
    @CircuitBreaker(name = "orders")
    public Order find(String id) {
        return orders.load(id);
    }

    public Order findAgain(String id) {
        return find(id); // a call on this: still retried
    }
}
```

The processor generates `OrderService$Resilient extends OrderService`. With `-Ar4c.inject=micronaut` it also
repeats the class's own annotations on it (`@Singleton`, qualifiers such as `@Named`, `@Requires`, `@Primary`,
`@Order`…). Micronaut's processor then writes a bean definition for the generated class, the integration leaves out
the one Micronaut compiled for `OrderService` itself, and Micronaut creates `OrderService$Resilient` wherever it
would have created `OrderService`:

- the bean is still an `OrderService`, with its scope, qualifiers and requirements (with `@RequestScope` or
  `@Refreshable`, each request or refresh gets its own instance of the generated class, and they all share the
  named policies);
- calls on `this` (`findAgain` calling `find`) go through the policies, unlike Micronaut's own `@Retryable`;
- constructor injection works as before: the generated constructors take the `ResilienceRegistry` (injected by
  type) followed by the original parameters, with their names and annotations (`@Inject` on one of several
  constructors, `@Named`, `@Value`; see [annotated classes](annotated-classes.md#constructor-injection)). Field
  and method injection and `@PostConstruct` are inherited.

Without the option, Micronaut would create the unprotected `OrderService`. The module notices it when the bean is
created and fails with [`R4C-MN-004`](../errors.md#r4c-mn-004). (A class whose constructor has `@Inject` is a
special case: the generated constructor repeats `@Inject`, so without the option Micronaut sees two beans, the
class and its subclass, and `R4C-MN-004` reports the first one.)

**Without the option, with a factory.** Leave the class without a scope annotation (and without `@Inject`), so
Micronaut does not create it, and return the generated subclass from a `@Factory` method:

<!-- snippet: micronaut-factory-class -->
```java
public class InvoiceClient { // no scope annotation: Micronaut does not create it itself

    private final String baseUrl;

    public InvoiceClient(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    @Retry(maxAttempts = 2)
    public String fetch(String number) {
        return baseUrl + "/invoices/" + number; // an HTTP call in a real application
    }
}
```

<!-- snippet: micronaut-factory -->
```java
@Factory
public class InvoiceFactory {

    @Singleton
    InvoiceClient invoiceClient(ResilienceRegistry registry, @Value("${invoices.url}") String url) {
        return new InvoiceClient$Resilient(registry, url); // typed InvoiceClient, the generated subclass inside
    }
}
```

Declare the method's return type as the class, not `InvoiceClient$Resilient`: the generated class does not exist
yet when Micronaut's processor first reads the factory. A factory-made bean gets no injection of its own and no
Micronaut AOP; with the option, the class keeps all of Micronaut's features.

**Micronaut AOP on the class.** The generated overrides repeat the annotations of the methods they override, so
around advice (`@Transactional`, `@Cacheable`, your own `@Around` bindings) still applies, and Micronaut's proxy
(an `$Intercepted` subclass of `OrderService$Resilient`) goes **around** the policies: the advice runs once for all
the attempts. For transactions that would mean one transaction for every attempt, and after a failed attempt
marks it rollback-only, a later successful attempt fails to commit. So a method that is both retried or hedged and
`@Transactional` (Micronaut's, or Jakarta's mapped onto it, with a propagation that joins or starts a transaction)
fails with [`R4C-MN-005`](../errors.md#r4c-mn-005) when the bean is created. Fix it by declaring the policy on an
interface the bean implements (the wrapper goes outside the transaction proxy: one transaction per attempt), or by
moving `@Transactional` to another bean that the retried method calls. If one shared transaction is what you want,
set `resilience4cata.micronaut.allow-retry-inside-transaction=true`. `@CircuitBreaker`, `@Timeout`,
`@RateLimiter` and `@Bulkhead` run the call once and are not checked.

## Annotated interfaces :id=interfaces

<!-- snippet: micronaut-interface -->
```java
@Retry(maxAttempts = 3)
@Timeout("2s")
public interface StockClient {

    int available(String sku);
}
```

Mark the implementation with `@ResilientBean`, naming the interface:

<!-- snippet: micronaut-interface-bean -->
```java
@Singleton
@ResilientBean(StockClient.class) // the bean is replaced by StockClient$Resilient
public class HttpStockClient implements StockClient {

    @Override
    public int available(String sku) {
        return 42; // an HTTP call in a real application
    }
}
```

When Micronaut creates the bean, a `BeanCreatedEventListener` replaces it by
`Resilient.of(StockClient.class, bean, registry)`. Inject the interface:

<!-- snippet: micronaut-inject-interface -->
```java
@Singleton
public class StockReport {

    private final StockClient stock; // the interface: the bean is StockClient$Resilient

    public StockReport(StockClient stock) {
        this.stock = stock;
    }

    public String line(String sku) {
        return sku + ": " + stock.available(sku);
    }
}
```

- `@ResilientBean(StockClient.class)` also limits the bean's types to `StockClient` (it sets
  `@Bean(typed = StockClient.class)`), because the wrapper implements only the interface: injecting
  `HttpStockClient` finds no bean. Exposing it as other types fails the startup with
  [`R4C-MN-001`](../errors.md#r4c-mn-001), and naming an interface the bean does not implement with
  [`R4C-MN-002`](../errors.md#r4c-mn-002).
- The wrapper replaces the bean as Micronaut built it, AOP proxy included, so Micronaut's advice on
  `HttpStockClient` runs **inside** the policies: a retried `@Transactional` method gets a new transaction per
  attempt.
- Calls inside `HttpStockClient` on `this` are not protected (the wrapper is outside the object).
- Use `@Singleton`, `@Prototype` or `@Context`. Scopes that Micronaut proxies (`@Refreshable`, `@RequestScope`,
  `@ThreadLocal`) fail the startup with [`R4C-MN-003`](../errors.md#r4c-mn-003).
- Every `@ResilientBean` definition is checked when the context starts, so these mistakes stop the startup even
  for beans created later. Why a marker and no automatic wrapping: it is explicit, and needs no class lookup for
  every bean.

### Declarative HTTP clients :id=declarative-clients

Micronaut generates the implementation of a declarative `@Client` interface, so the policies go on the interface
itself, and `@ResilientBean` names the interface's own type:

<!-- snippet: micronaut-declarative-client -->
```java
@Client("/")
@ResilientBean(GreetingClient.class)
public interface GreetingClient {

    @Get("/usability/greeting")
    @Retry(maxAttempts = 3)
    String greeting();
}
```

Inject `GreetingClient` as usual: the bean is `GreetingClient$Resilient`, around the client Micronaut generated. On
Micronaut 4, add `@Bean(typed = GreetingClient.class)` next to `@ResilientBean`, as for every `@ResilientBean`
([Micronaut 4](#micronaut-4)).

## Reactive beans :id=reactive

Bean methods that return Reactor's `Mono` or `Flux` are protected the same way, with `resilience4cata-reactor` on the class path (it is not part of `resilience4cata-all`: [installation](../start/installation.md)). Each subscription is one call through the policies; for a `Flux`, the retry and the fallback act before the first element only, and `@Timeout` is the time without an element ([Project Reactor](reactor.md)).

<!-- snippet: micronaut-reactive -->
```java
@Singleton
public class PriceService {

    private final PriceBackend backend;

    public PriceService(PriceBackend backend) {
        this.backend = backend;
    }

    @Retry(maxAttempts = 3, delay = "10ms")
    @Timeout("2s")
    public Mono<Integer> price(String sku) {
        return backend.price(sku);
    }

    @Retry(maxAttempts = 3, delay = "10ms")
    @Timeout("2s")                                  // to the first element, and between two
    @Fallback(method = "noTicks")
    public Flux<Integer> ticks(String sku) {
        return backend.ticks(sku);
    }

    protected Flux<Integer> noTicks(String sku) {
        return Flux.empty();
    }
}
```

In a controller, return the bean's `Mono` as it is. Micronaut writes server-sent events from `Event<T>`, so map a `Flux`'s elements to events:

<!-- snippet: micronaut-reactive-endpoint -->
```java
@Get(uri = "/ticks/{sku}", produces = MediaType.TEXT_EVENT_STREAM)
Flux<Event<String>> ticks(String sku) {
    return quotes.ticks(sku).map(Event::of);   // Micronaut frames server-sent events from Event<T>
}
```

- **A failure of a `Mono`** goes through the controller's `@Error` handlers like any other (a `CallTimeoutException` mapped to 504, say). A server-sent event stream that fails before its first event is answered with 500 by Micronaut, whatever the handlers; after the first event the response has started, so a failure ends the stream instead.
- **A client that disconnects** cancels a `Mono` call, or a stream that has sent an event, through every policy: the delegate's `Mono` or `Flux` is cancelled and the bulkhead frees its slot. Before a stream's first event Micronaut does not notice the disconnect, so the call goes on until its `@Timeout`: give streaming methods one.

A Micronaut `@Transactional` around a retried `Mono` or `Flux` method of an annotated class fails the startup, as for other methods ([R4C-MN-005](../errors.md#r4c-mn-005)).

## Every feature, the Micronaut way :id=features

Each policy below is shown on a bean as a Micronaut application would write it: an annotated class compiled with
`-Ar4c.inject=micronaut` ([annotated classes](#classes)), or an annotated interface whose implementation is marked
`@ResilientBean` ([annotated interfaces](#interfaces)). Instance ids are tuned in `application.yml` under
`resilience4cata.instances.<id>` ([configuration](#configuration)), and every instance shows up in the metrics, the
health indicator and the `/resilience4cata` endpoint ([management](#management)). The policy pages have the full list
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
retried method calls, or declare the retry on an interface ([annotated classes](#classes)).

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
gauge `r4c.circuitbreaker.state` and the counter `r4c.circuitbreaker.transitions` follow it ([management](#management)).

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
([Declarative HTTP clients](#declarative-clients)).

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
keys ([configuration](#configuration)).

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
their keys are only checked then ([configuration](#configuration)).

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
that fails before its first event is answered with 500 whatever the handlers ([reactive beans](#reactive)). In tests,
the `ManualClock` bean ([tests](#testing)) drives retry pauses, rate limiter periods, timeouts and hedges without
sleeping.

## Configuration :id=configuration

The policies read the application's configuration under `resilience4cata`, with the keys of the
[configuration reference](../reference/configuration.md) in kebab-case or camelCase:

<!-- snippet: micronaut-yaml -->
```yaml
resilience4cata:
  defaults:
    retry:
      delay: 50ms
    circuit-breaker:
      minimum-calls: 20
  configs:
    slow:
      retry.delay: 500ms
  instances:
    orders:
      circuit-breaker.failure-rate-threshold: 25
    '"dev.resilience4cata.micronaut.guide.StockClient#available(java.lang.String)"':
      timeout.value: 3s
```

- **Instance ids** other than letters, digits, `_` and `-` (the derived `<type>#<method>(<parameter types>)`)
  contain dots, which Micronaut would read as nesting: write the id in double quotes inside the YAML key, as
  above (`'"com.acme.StockClient#available(java.lang.String)"'`), or give the policy a `name`.
- **Lists** (`retry-on`, `abort-on`, `record-on`, `ignore-on`) can be YAML lists or comma-separated values.
- **Placeholders** (`${…}`) are resolved.
- **Precedence is Micronaut's**: command line over system properties over environment variables over
  `application-<environment>.yml` over `application.yml`. Environment variables use the
  [`R4C_` or `RESILIENCE4CATA_` names](configuration.md) of `resilience4cata-config`, read as they are rather
  than through Micronaut's mapping. A `resilience4cata.properties` file on the class path is still read, below all
  of them.
- **Environments**: Micronaut's (`application-prod.yml`) are the natural way; resilience4cata's own
  `profiles.<name>.*` keys keep working too, separately.
- Configuration is read once, at startup, like everywhere else in resilience4cata: there is no refresh, and the
  beans are not `@Refreshable`.

**Validation at startup.** The configuration and the registry are `@Context` beans, so an unknown key or a bad
value stops the startup with every problem at once, naming the file where it was set (Micronaut keeps no line
numbers):

```text
Bean definition [dev.resilience4cata.config.ResilienceConfig] could not be loaded: Error instantiating bean of type [dev.resilience4cata.config.ResilienceConfig]

Message: Invalid resilience4cata configuration (2 problems):
  [R4C-CFG-001] unknown key 'resilience4cata.defaults.retry.max-atempts' (application.yml): ... Did you mean 'resilience4cata.defaults.retry.max-attempts'?
  [R4C-CFG-002] invalid value 'soon' for 'resilience4cata.defaults.retry.delay' (application.yml): ...
```

At startup, each `resilience4cata.instances.<id>.*` key must match a policy instance
([`R4C-CFG-013`](../errors.md#r4c-cfg-013)). Micronaut creates singletons lazily by default, so the instances of
most beans do not exist yet then: an unmatched key is only logged as a warning, which may be a false alarm. When
the context creates its singletons eagerly (`eagerInitSingletons(true)`), the instances of singletons exist and an
unmatched key stops the startup, unless the application has protected beans that are not singletons
(`@Prototype`, `@Refreshable`, request scope), whose instances appear when they are created: then it stays a
warning. `resilience4cata.micronaut.verify-instances` (`fail`, `warn`, `off`) overrides all of these.

## Customizing the registry :id=beans

Customize the registry builder the Micronaut way, with a `BeanCreatedEventListener`, for example a named config
in code:

<!-- snippet: micronaut-customizer -->
```java
@Singleton
BeanCreatedEventListener<ResilienceRegistry.Builder> slowBackends() {
    return event -> event.getBean().retry("slow", retry -> retry.maxAttempts(5).delay(Duration.ofSeconds(1)));
}
```

Listeners run in `@Order`, before the configuration, so the configuration wins: `configs.slow.retry.delay` above
overrides the listener's delay and keeps its `maxAttempts`. A `defaults.<policy>.*` key replaces a listener's
`<policy>Defaults(...)` for that policy.

Every `EventListener` bean is registered for the event type in its generic signature (a raw listener gets every
event):

<!-- snippet: micronaut-listener -->
```java
@Singleton
EventListener<CircuitBreakerEvent.StateTransition> breakerAlerts(Alerts alerts) {
    return transition -> alerts.send(transition.id() + " is now " + transition.to());
}
```

Listeners run on the thread that caused the event ([events](observability.md#events)). A listener bean must not
depend on a protected bean: the registry needs the listener, and the protected bean needs the registry.

A `Ticker` bean (the testkit's `ManualClock`) becomes the registry's clock. To build the registry yourself,
declare a bean with `@Replaces(ResilienceRegistry.class)`; the `ResilienceConfig` bean is still there to apply
the configuration with `config.applyTo(builder)`.

## Metrics, health and the endpoint :id=management

- **Metrics**: with `resilience4cata-micrometer` on the class path and a `MeterRegistry` bean (from
  `micronaut-micrometer-core`), the [Micrometer meters](micrometer.md) are registered automatically. Successful
  calls publish no events, so they cost nothing.
- **Health**: with `micronaut-management`, the `resilience4cata` health indicator reports every circuit breaker
  (state, failure and slow-call rates, calls in the window). It stays **UP** with open breakers: an open breaker
  is the application protecting itself from a failing dependency, not a reason to restart it or take it out of
  load balancing. List the breakers that should turn it DOWN (UNKNOWN while half open) in
  `resilience4cata.micronaut.health.down-when-open` (`*` for all). It is neither `@Liveness` nor `@Readiness`, so
  it counts only in `/health`.
- **Endpoint**: `GET /resilience4cata` returns `registry.snapshot()` as JSON ([its shape](observability.md#snapshots)), and `GET /resilience4cata/{instance}`
  the policies of one instance id. The last events are a separate endpoint ([event history](#events)). Like Micronaut's own endpoints it
  is sensitive by default: configure it with `endpoints.resilience4cata.enabled` and
  `endpoints.resilience4cata.sensitive`.
- **Forcing a breaker open, or resetting it**: `POST /resilience4cata/{instance}` with
  `{"circuitBreaker": "force-open"}` calls the breaker's `forceOpen()`, which rejects every call until a reset, and
  `{"circuitBreaker": "reset"}` its `reset()`, back to closed with an empty window. The answer is the instance's
  snapshot after the change: 404 when no circuit breaker has that id, 400 for another value. Like the write
  operation of Micronaut's `loggers` endpoint, it stays sensitive when the reads are not, until
  `endpoints.resilience4cata.write-sensitive` is `false`.

### Event history :id=events

From 1.4.0, `resilience4cata.micronaut.events.buffer-size` above 0 keeps the last events of each instance id in an
[`EventHistory`](observability.md#history) bean and adds the `resilience4cataevents` endpoint:
`GET /resilience4cataevents` returns the events of every instance and `GET /resilience4cataevents/{instance}` those
of one, oldest first (404 when no policy has that id). Like the `resilience4cata` endpoint it is sensitive by
default.

```yaml
resilience4cata:
  micronaut:
    events:
      buffer-size: 50
endpoints:
  resilience4cataevents:
    sensitive: false
```

Each event has its `id`, `type` (`Retry.Retrying`, `CircuitBreaker.StateTransition`, …), `time` and fields
([the JSON](observability.md#history)). The default, 0, keeps nothing and has no endpoint, because the history makes
every rejection, retry and fallback allocate its event and keeps the failures it holds
([cost and memory](observability.md#history)). A value that is not a number of 0 or more fails the startup
([`R4C-MN-006`](../errors.md#r4c-mn-006)). The history uses the application's `Ticker` bean when there is one. A
registry of your own (`@Replaces(ResilienceRegistry.class)`) built from the injected `ResilienceRegistry.Builder`
calls it; one built with `ResilienceRegistry.builder()` must register it (`.listen(ResilienceEvent.class, history)`),
otherwise the endpoint stays empty, and the startup logs a warning.

### OpenTelemetry :id=opentelemetry

The module binds only Micrometer. To export the [OpenTelemetry metrics](opentelemetry.md) instead, add
`dev.resilience4cata:resilience4cata-opentelemetry` and these beans to a `@Factory`, next to your `OpenTelemetry`
bean:

<!-- snippet: micronaut-opentelemetry -->
```java
@Singleton
@Bean(preDestroy = "close")
OpenTelemetryMetrics resilienceMetrics(OpenTelemetry openTelemetry) {
    return OpenTelemetryMetrics.create(openTelemetry);
}

@Singleton
BeanCreatedEventListener<ResilienceRegistry.Builder> resilienceCounters(OpenTelemetryMetrics metrics) {
    return event -> metrics.register(event.getBean()); // the counters' listener, before the registry is built
}

@Singleton
BeanCreatedEventListener<ResilienceRegistry> resilienceGauges(OpenTelemetryMetrics metrics) {
    return event -> {
        metrics.bindTo(event.getBean()); // the gauges, read at each collection
        return event.getBean();
    };
}
```

The first listener registers the counters' listener on the builder before the registry is built, the second binds
the gauges when the registry is created, and `preDestroy = "close"` removes the gauges when the context stops.
With Micrometer on the class path too, set `resilience4cata.micronaut.metrics.enabled=false` so that events are
not counted twice.

## Switches :id=switches

| Property | Default | Effect |
|---|---|---|
| `resilience4cata.micronaut.verify-instances` | `warn` (`fail` with eager singletons) | `fail`, `warn` or `off` for instance keys that match no instance at startup |
| `resilience4cata.micronaut.exclude` | empty | Fully qualified class names of beans to leave alone: not wrapped, and R4C-MN-004 and R4C-MN-005 are not checked. Unlike Spring's and Quarkus's `exclude`, it cannot keep an annotated class from being replaced by its generated subclass when it is compiled with `-Ar4c.inject=micronaut` (Micronaut picks the bean definitions before it reads the configuration). To run a class without its policies in every framework, switch them off: `resilience4cata.instances.<id>.<policy>.enabled=false` |
| `resilience4cata.micronaut.allow-retry-inside-transaction` | `false` | Allow `@Retry`/`@Hedge` on transactional methods of annotated classes (one transaction for every attempt) instead of failing with R4C-MN-005 |
| `resilience4cata.micronaut.allow-missing-processor` | `false` | Create a bean of an annotated class that has no generated subclass (its policies do not run) instead of failing with R4C-MN-007 |
| `resilience4cata.micronaut.health.enabled` | `true` | The health indicator |
| `resilience4cata.micronaut.health.down-when-open` | empty | Breaker ids (or `*`) that turn the health DOWN while open |
| `resilience4cata.micronaut.metrics.enabled` | `true` | Register the Micrometer meters |
| `resilience4cata.micronaut.context-propagation.enabled` | `true` | Carry Micronaut's `PropagatedContext` into the work policies start on another thread ([context](async.md#context-frameworks)) |

## Tests :id=testing

Give the test context a `ManualClock` bean: retry pauses, bulkhead and rate limiter waits and timeouts follow it,
so a test never sleeps ([testing guide](testing.md)).

<!-- snippet: micronaut-test-clock -->
```java
@Factory
public class Clocks {

    @Singleton
    ManualClock manualClock() {
        return new ManualClock(); // retry pauses, waits and timeouts follow it instead of the system clock
    }
}
```

<!-- snippet: micronaut-test -->
```java
@Inject
OrderService orders;

@Inject
ManualClock clock; // the @Factory above, in src/test

@Inject
OrderRepository repository; // fails the first loads it is told to

@Test
void retriesWithoutSleeping() {
    repository.failures.set(2);

    assertThat(orders.find("42")).isEqualTo(new Order("42"));
    assertThat(clock.elapsed()).isPositive(); // the two pauses, taken on the manual clock
}
```

The test class is annotated `@MicronautTest` (from `micronaut-test-junit5`).

## Native images :id=native

Nothing to add for resilience4cata:

- the annotation processor writes GraalVM reachability metadata for every generated class
  (`META-INF/native-image/dev.resilience4cata.generated/…`), which covers `Resilient.of` for `@ResilientBean`
  beans;
- with `-Ar4c.inject=micronaut`, Micronaut's own bean definitions create the generated subclasses, without
  reflection;
- the endpoint serves `ResilienceSnapshot.toMap()`, which core builds without reflection.

The project's CI builds a GraalVM 25 native image of a small application (an annotated class, an `@ResilientBean`
interface with a fallback, YAML configuration, health, Micrometer metrics and the endpoint over Netty, and `Mono` and
`Flux` methods of both styles) with GraalVM's Gradle plugin and Micronaut's `micronaut-graal` annotation processor,
and runs its tests inside the image. Build yours with Micronaut's Gradle or Maven plugin, which also puts
`application.yml` in the image. Exception classes named in external configuration (`retry-on: com.acme.Busy`) are
loaded by name: name them in the annotations instead, or register them for reflection. The
retry-inside-transaction check (`R4C-MN-005`) reads class files, so a native image skips it: it runs in the JVM
build and tests. Server-sent events in a native image need one reflection entry that Netty's metadata lacks, unrelated
to resilience4cata: the first chunked response failed with `Can't find '[touch]' in io.netty.util.ReferenceCountUtil`
until the application registered that class's declared methods (`"allDeclaredMethods": true` in its
`reachability-metadata.json`).

> [!MEASURED]
> In that application's native image, resilience4cata adds 1.9 MB of image, 5 ms of startup (32 ms against 27 ms to
> the first answered request) and 3–5 MB of RSS ([Native image footprint](../benchmarks.md#native-footprint)).

## Cost per call :id=cost

A bean of an annotated class is its generated subclass, and an annotated interface is reached through its generated
wrapper: no interceptor runs on the call.

> [!MEASURED]
> AWS `c7g.xlarge` (Graviton3), JDK 25, Micronaut 5.2.2, resilience4cata 0.13.0 against resilience4j-micronaut
> 2.4.0's interceptors with equivalent settings, nanoseconds per call with 1 / 4 threads. resilience4cata allocates
> 0 B in every row. From [Framework beans and a full comparison (2026-11-01)](../benchmarks.md#frameworks).

| Call | resilience4cata | resilience4j-micronaut |
|---|---:|---:|
| Retry, first attempt succeeds | 1.1 / 1.0 | 104.8 / 100.4 |
| Circuit breaker | 1.5 / 1.5 | 304.5 / 1500.7 |
| Bulkhead | 20.7 / 279.9 | 490.2 / 2797.8 |
| Retry, breaker, rate limiter and bulkhead | 62.1 / 268.2 | 1117.9 / 3474.8 |

Micronaut's own `@Retryable` and `@CircuitBreaker`, measured in the same run, cost 1.0 to 1.8 µs and 2.3 to 3.6 KB per
call.

## Limits :id=limits

- Micronaut has its own `@Retryable`, `@CircuitBreaker` and `@Fallback` in `io.micronaut.retry.annotation`: check
  the imports, an IDE may pick the wrong one. Do not combine them with resilience4cata's on one method.
- Annotated interfaces: inject the interface; calls on `this` inside the implementation are not protected; one
  annotated interface per `@ResilientBean`.
- Annotated classes need `-Ar4c.inject=micronaut` to be created by Micronaut, or a factory. Only the class's own
  bean definition is left out: subclass beans, beans of the class from `@Factory` methods and a test's `@MockBean`
  stay. `@Factory` classes cannot be annotated.
- Keep policies off configuration classes (`@ConfigurationProperties`, `@EachProperty`). Micronaut's processor writes
  its configuration metadata once per compilation round, and it sees the generated subclass a round later, so it
  warns `Error occurred writing configuration metadata`, which fails a `-Werror` build. Put the configuration in its
  own class and the policies on a bean that receives it: `@EachBean(BackendConfig.class)` gives one protected bean
  per `@EachProperty` entry.
- With annotated classes, Micronaut's AOP runs outside the policies; a retried or hedged transactional method fails
  ([`R4C-MN-005`](../errors.md#r4c-mn-005)) unless allowed.
- Methods that the constructor calls on `this` run before the policies are set up
  ([annotated classes](annotated-classes.md)).
- The endpoint's only write operation is a breaker's (`force-open`, `reset`); no refresh of the configuration. The
  [event history](#events) is off by default. Micronaut 4 and Java 21: [Micronaut 4](#micronaut-4).

**Compared with `micronaut-retry` and resilience4j-micronaut.** Both work through Micronaut's `@Around` AOP: every
advised call goes through a method interceptor chain at run time, and the configuration is looked up per method.
resilience4cata's policies are generated code that Micronaut only instantiates. [Cost per call](#cost) compares them
with resilience4j-micronaut and Micronaut's own annotations.
