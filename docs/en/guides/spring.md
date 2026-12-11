# Spring Boot

Use resilience4cata in a Spring Boot 4 application: annotated beans are protected by the generated code, the
registry is configured from `application.yml`, and Actuator gets a health indicator, an endpoint and metrics.

The module `resilience4cata-spring` (available from 0.4.0) is a Spring Boot auto-configuration. It adds
nothing to the call path: there are no proxies, aspects or interceptors. A protected bean *is* the class that
the annotation processor generated, so a call costs what it costs without Spring.

**Requirements:** Spring Boot 4.1 or newer (tested on 4.1.0, the oldest supported, and on the latest 4.1
release) and Java 21. For Spring Boot 3.5, see [Spring Boot 3](#spring-boot-3).

## Install :id=install

Add the module and, as for any use of the annotations, the annotation processor
([installation](../start/installation.md)). The module brings `resilience4cata-core` and
`resilience4cata-config`.

<!-- tabs:start -->

#### **Gradle**

```groovy
dependencies {
    implementation platform('dev.resilience4cata:resilience4cata-bom:1.3.0')
    annotationProcessor platform('dev.resilience4cata:resilience4cata-bom:1.3.0')

    implementation 'dev.resilience4cata:resilience4cata-spring'
    compileOnly 'dev.resilience4cata:resilience4cata-annotations'
    annotationProcessor 'dev.resilience4cata:resilience4cata-processor'

    implementation 'dev.resilience4cata:resilience4cata-micrometer'   // optional: metrics
    testImplementation 'dev.resilience4cata:resilience4cata-testkit'  // optional: ManualClock
}
```

#### **Gradle (Kotlin)**

```kotlin
dependencies {
    val r4cBom = platform("dev.resilience4cata:resilience4cata-bom:1.3.0")
    implementation(r4cBom)
    annotationProcessor(r4cBom)

    implementation("dev.resilience4cata:resilience4cata-spring")
    compileOnly("dev.resilience4cata:resilience4cata-annotations")
    annotationProcessor("dev.resilience4cata:resilience4cata-processor")

    implementation("dev.resilience4cata:resilience4cata-micrometer")   // optional: metrics
    testImplementation("dev.resilience4cata:resilience4cata-testkit")  // optional: ManualClock
}
```

#### **Maven**

```xml
<!-- with resilience4cata-bom imported in <dependencyManagement> -->
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-spring</artifactId>
</dependency>
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-annotations</artifactId>
  <scope>provided</scope>
</dependency>

<!-- in the maven-compiler-plugin configuration -->
<annotationProcessorPaths>
  <path>
    <groupId>dev.resilience4cata</groupId>
    <artifactId>resilience4cata-processor</artifactId>
    <version>1.3.0</version>
  </path>
  <!-- annotationProcessorPaths replaces discovery: list the other processors you use too,
       for example Spring Boot's configuration processor if you have @ConfigurationProperties.
       Its version comes from Spring Boot's dependency management (maven-compiler-plugin 3.12+;
       older versions of the plugin need a <version>). -->
  <path>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-configuration-processor</artifactId>
  </path>
</annotationProcessorPaths>
```

<!-- tabs:end -->

> Without the annotation processor nothing is generated, so the startup fails with
> [`R4C-SPR-006`](../errors.md#r4c-spr-006): a bean whose class or interface has resilience4cata annotations but no
> generated class would run unprotected. The check reads the class files of the beans' types (the annotations have
> `CLASS` retention). For a native image it runs during Spring's AOT processing, at build time, which fails the same
> way (from 1.2.0); the image itself cannot read class files.
> `resilience4cata.spring.allow-missing-processor=true` turns it off.

### Spring Boot 3 :id=spring-boot-3

For a Spring Boot 3.5 application, depend on `resilience4cata-spring-boot3` (from 1.3.0) in place of
`resilience4cata-spring`; the BOM manages both. It is the same auto-configuration, built from the same sources for
Spring Boot 3.5 and Java 21, so everything in this guide applies: the same packages, properties, beans, error codes
and endpoint. The health indicator is Spring Boot 3's (`spring-boot-actuator`), and Spring Boot 3 has no HTTP service
groups: create `@HttpExchange` clients yourself ([HTTP service clients](#http-service-clients)). Put only one of the
two modules on the class path.

```groovy
implementation 'dev.resilience4cata:resilience4cata-spring-boot3'   // in place of resilience4cata-spring
```

It is tested on Spring Boot 3.5.0, the oldest supported, and on the latest 3.5 release, with the Spring Boot 4
module's own tests, and the project's CI runs the shared native-image scenarios on a Spring Boot 3 application.

## Annotated classes :id=classes

Annotate the class itself. This is the recommended style in Spring:

<!-- snippet: spring-class -->
```java
@Service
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

The processor generates `OrderService$Resilient extends OrderService`, and the integration makes Spring
instantiate it wherever a bean definition names `OrderService` (component scanning, `@Import`,
`registerBean`). So:

- the bean is still an `OrderService`: it is injected by its class, its interfaces, `@Qualifier`, `List<…>`, and
  keeps its name, scope and `@Primary` (in the request or session scope, each request or session gets its own
  instance of the generated class, and they all share the named policies);
- calls on `this` (`findAgain` calling `find`) go through the policies, unlike Spring AOP and Spring's own
  `@Retryable`;
- constructor injection works as before: the generated constructors take the `ResilienceRegistry` (injected by
  type) followed by the original parameters, with their names and annotations (`@Autowired` on one of several
  constructors, `@Qualifier`, `@Value`; see [annotated classes](annotated-classes.md#constructor-injection)).
  Field and setter injection and `@PostConstruct` are inherited.

A `@Bean` method that returns `new OrderService(...)` would produce an unprotected bean, so the startup fails
with [`R4C-SPR-001`](../errors.md#r4c-spr-001): register the class instead, or return
`new OrderService$Resilient(registry, ...)` from the method.

**Proxies over the class.** The generated class is not `final`, so Spring can still put a class-based proxy
around it (`@Transactional`, `@Cacheable`, `@Async`, scoped beans). The proxy is outside the policies. For
transactions that would mean one transaction for every attempt, and after a failed attempt marks it
rollback-only, a later successful attempt fails to commit with `UnexpectedRollbackException`. So a method that
is both retried or hedged and transactional (`@Transactional` of Spring or Jakarta, with a propagation that
joins or starts a transaction) **stops the startup** with [`R4C-SPR-004`](../errors.md#r4c-spr-004). Fix it
by declaring the policy on an interface the bean implements (the interface wrapper goes outside the
transaction proxy: one transaction per attempt), or by moving `@Transactional` to another bean that the
retried method calls. If one shared transaction is what you want, set
`resilience4cata.spring.allow-retry-inside-transaction=true`. `@CircuitBreaker`, `@Timeout`, `@RateLimiter`
and `@Bulkhead` run the call once and are not checked. The generated override repeats the annotations of the
method it overrides, so a method-level Jakarta `@Transactional` (which Spring reads on the invoked method only)
applies and is checked like Spring's.

## Annotated interfaces :id=interfaces

<!-- snippet: spring-interface -->
```java
@Retry(maxAttempts = 3)
@Timeout("2s")
public interface StockClient {

    int available(String sku);
}
```

<!-- snippet: spring-interface-bean -->
```java
@Component
public class HttpStockClient implements StockClient {

    @Override
    public int available(String sku) {
        return 42; // an HTTP call in a real application
    }
}
```

A bean that implements an annotated interface is replaced, once initialized, by
`Resilient.of(StockClient.class, bean, registry)`. Inject the interface:

<!-- snippet: spring-inject-interface -->
```java
@Component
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

- The bean's type becomes the wrapper, which implements only `StockClient`: injecting `HttpStockClient` fails,
  as with JDK proxies, and the startup report says to inject the interface.
- The wrapper is applied after every other post-processor, so it wraps their proxies: a retried call through a
  `@Transactional` proxy gets a new transaction per attempt.
- Calls inside `HttpStockClient` on `this` are not protected (the wrapper is outside the object).
- A request- or session-scoped bean is wrapped once, around its scoped proxy: each call reaches the current
  request's or session's instance.
- A bean that implements two annotated interfaces, neither extending the other, fails the startup with
  [`R4C-SPR-003`](../errors.md#r4c-spr-003). A bean that already is a generated class (a `@Bean` method that
  returns `Resilient.of(...)` itself) is left as it is.
- A bean that a `BeanPostProcessor` of the application depends on is created before the wrapper's post-processor
  exists, so it would stay unwrapped: the startup fails with [`R4C-SPR-005`](../errors.md#r4c-spr-005). Inject it
  into that post-processor through `ObjectProvider<StockClient>` or `@Lazy`. Annotated classes are not affected.

### HTTP service clients :id=http-service-clients

A Spring HTTP service client (`@HttpExchange`, registered with `@ImportHttpServices`) is an annotated interface
whose implementation Spring creates as a proxy. Put the policies on the interface: the proxy is a bean that
implements it, so it is wrapped like any other.

<!-- snippet: spring-http-service -->
```java
@HttpExchange("/prices")
public interface PriceService {

    @GetExchange("/{sku}")
    @Retry(maxAttempts = 3, delay = "0", retryOn = {HttpServerErrorException.class, ResourceAccessException.class})
    @CircuitBreaker(windowSize = 4, minimumCalls = 4, failureRateThreshold = 50, waitInOpen = "1h",
            recordOn = {HttpServerErrorException.class, ResourceAccessException.class})
    @Timeout("3s") // generous: the first request starts a cold client and server
    @Fallback(method = "fallback")
    String price(@PathVariable String sku);

    /** The backend could not be reached, even after the retries. */
    default String fallback(String sku, ResourceAccessException unreachable) {
        return "unknown";
    }

    /** The breaker is open. */
    default String fallback(String sku, CallNotPermittedException open) {
        return "breaker open";
    }
}
```

<!-- snippet: spring-http-service-import -->
```java
@Configuration(proxyBeanMethods = false)
@ImportHttpServices(group = "prices", types = PriceService.class)
static class Clients {
}
```

- `RestClient` throws `HttpServerErrorException` for a 5xx answer and `ResourceAccessException` for an I/O error or
  a read timeout: those are retried and are failures for the breaker. A 4xx answer (`HttpClientErrorException`) is
  neither.
- The fallbacks are default methods of the interface; the generated class calls them through Spring's proxy.

On Spring Boot 3, which has no HTTP service groups (`@ImportHttpServices`), or to build the client yourself, create
it with `HttpServiceProxyFactory` and declare it as a bean: it is wrapped the same way.

<!-- snippet: spring-http-service-proxy-factory -->
```java
@Configuration(proxyBeanMethods = false)
static class Clients {

    @Bean
    PriceService priceService(Environment environment) {
        RestClient rest = RestClient.create(environment.getRequiredProperty("prices.url"));
        return HttpServiceProxyFactory.builderFor(RestClientAdapter.create(rest)).build()
                .createClient(PriceService.class);
    }
}
```

### Spring Cloud OpenFeign :id=openfeign

A `@FeignClient` interface works the same way: Spring Cloud builds the Feign proxy through a factory bean, and the
integration wraps what the factory bean returns.

<!-- snippet: spring-openfeign-client -->
```java
@FeignClient(name = "prices", url = "${prices.url}")
public interface PriceClient {

    @GetMapping("/prices/{sku}")
    @Retry(maxAttempts = 3, delay = "0", abortOn = FeignClientException.class)
    @CircuitBreaker(windowSize = 4, minimumCalls = 4, waitInOpen = "1h", ignoreOn = FeignClientException.class)
    @Timeout("3s") // above the client's read timeout (spring.cloud.openfeign.client.config.prices.read-timeout)
    @Fallback(method = "fallback")
    String price(@PathVariable("sku") String sku);

    /** No answer, even after the retries. */
    default String fallback(String sku, RetryableException unreachable) {
        return "unknown";
    }

    /** The breaker is open. */
    default String fallback(String sku, CallNotPermittedException open) {
        return "breaker open";
    }
}
```

<!-- snippet: spring-openfeign-enable -->
```java
@Configuration(proxyBeanMethods = false)
@EnableFeignClients(clients = PriceClient.class)
static class Clients {
}
```

- Feign throws `FeignClientException` for a 4xx answer, `FeignServerException` for a 5xx and `RetryableException`
  for an I/O error or a read timeout. `abortOn` and `ignoreOn` keep 4xx answers out of the retry and the breaker.
- Spring Cloud OpenFeign's own retryer is off unless you configure one (`Retryer.NEVER_RETRY`). Keep it off, or
  each attempt of `@Retry` repeats the request itself.
- Set the client's read timeout (`spring.cloud.openfeign.client.config.prices.read-timeout`) below `@Timeout`: a
  slow answer then ends as a `RetryableException`, is retried, and the fallback answers after the last attempt.
- Leave `spring.cloud.openfeign.circuitbreaker.enabled` off, its default: resilience4cata's breaker takes its place.
  With it on, Spring Cloud CircuitBreaker wraps every failure in `NoFallbackAvailableException`, so `abortOn`,
  `ignoreOn` and the fallback's exception parameter no longer see Feign's exceptions: a 4xx answer is retried, and a
  slow answer reaches the caller instead of the fallback.
- Tested with Spring Cloud OpenFeign 5.1 on Spring Boot 4.2, and with 4.3 on Spring Boot 3.5.16 and 3.5.0. Each
  Spring Cloud release train supports one Spring Boot line and checks it at startup; none supports Spring Boot 4.1.
- In a native image, leave `spring.cloud.openfeign.lazy-attributes-resolution` off: Spring Cloud OpenFeign's AOT
  processing does not support it. The client's attributes, `url` among them, are then fixed at build time; a
  `RequestInterceptor` can still change the target at run time (`RequestTemplate.target`). The project's CI runs an
  OpenFeign client in a Spring Boot 4.2 native image ([AOT and native images](#aot)).
- Without Spring, wrap a Feign client with `Resilient.of` ([Feign](http-calls.md#feign)).

## Reactive beans :id=reactive

Beans whose methods return Reactor's `Mono` or `Flux` are protected the same way, annotated classes and interfaces alike, with `resilience4cata-reactor` on the class path (it is not part of `resilience4cata-all`: [installation](../start/installation.md)). Each subscription is one call through the policies; for a `Flux`, the retry and the fallback act before the first element only, and `@Timeout` is the time without an element ([Project Reactor](reactor.md)).

<!-- snippet: spring-reactive-bean -->
```java
@Retry(name = "ticks", maxAttempts = 3, delay = "5ms", backoff = Backoff.FIXED, jitter = Jitter.NONE)
@Timeout("300ms")
@Bulkhead(name = "ticks", maxConcurrent = 1)
public Flux<String> ticks(String sku) {
    return backend.ticks(sku);
}
```

In WebFlux, return the bean's `Mono` or `Flux` from the controller as it is; a `Flux` can be streamed as server-sent events:

<!-- snippet: spring-reactive-endpoint -->
```java
@GetMapping(value = "/ticks/{sku}", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
Flux<String> ticks(@PathVariable String sku) {
    return quotes.ticks(sku);   // the bean's Flux as it is: server-sent events
}
```

- **The Reactor context** that a `WebFilter` writes (tracing, Spring Security's `ReactiveSecurityContextHolder`, a request id) reaches every attempt and the fallback.
- **A failure before the first element** goes through your `@ExceptionHandler`s like any other (a `CallTimeoutException` mapped to 504, say). After the first element of a stream the response has started, so a failure ends the stream instead.
- **A client that disconnects** cancels the call through every policy: the delegate's `Mono` or `Flux` is cancelled and the bulkhead frees its slot.
- **A reactive `@Transactional`** around a retried or hedged `Mono` or `Flux` method of an annotated class fails the startup, as for other methods ([R4C-SPR-004](../errors.md#r4c-spr-004)).

## Every feature, the Spring way :id=features

Each policy below sits on a realistic Spring bean: an [annotated class](#classes), with the values operators tune in
`application.yml` under `resilience4cata.instances.<name>`. A key there beats the annotation's value (unless the
annotation says `locked = true`), so the annotation keeps sensible defaults and the YAML what changes per environment;
[configuration](#configuration) covers the keys, ids and precedence, and each policy page lists every attribute. All
of this code runs in the module's tests, in one Spring MVC application with the YAML shown.

### Retry :id=feature-retry

Retry what can succeed next time. With Spring's `RestClient` or `RestTemplate` that is a `ResourceAccessException`
(an I/O error) or an `HttpServerErrorException` (a 5xx), not an `HttpClientErrorException` (a 4xx), which would only
fail again; and only operations that are safe to repeat. A retried method of an annotated class must not be
`@Transactional`: every attempt would share one transaction, so the startup fails with
[`R4C-SPR-004`](../errors.md#r4c-spr-004) ([annotated classes](#classes) shows the fixes). With Micrometer, retries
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

### Circuit breaker :id=feature-circuit-breaker

Give the breaker a `name`: its settings get one short YAML key, and the actuator shows it under that id
(`GET /actuator/resilience4cata/inventory` returns its state and rates). While it is open, calls fail at once with
`CallNotPermittedException` without reaching the client: map it to 503 ([below](#feature-rejections)) or add a
fallback. The health indicator lists it but stays UP while it is open, unless you name it in
`resilience4cata.spring.health.down-when-open` ([actuator](#actuator)). The defaults (a window of 100 calls, all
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
[configuration](#configuration).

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

## Configuration :id=configuration

The policies read the application's properties under `resilience4cata`, with the keys of the
[configuration reference](../reference/configuration.md) in kebab-case or camelCase:

<!-- snippet: spring-yaml -->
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
    "[dev.resilience4cata.spring.guide.StockClient#available(java.lang.String)]":
      timeout.value: 3s
```

- **Instance ids** other than letters, digits, `_` and `-` (the derived `<type>#<method>(<parameter types>)`)
  go in brackets, as Spring writes map keys: `"[com.acme.StockClient#available(java.lang.String)]"` in YAML,
  `resilience4cata.instances[com.acme.StockClient#available(java.lang.String)].timeout.value=3s` in
  `.properties`.
- **Lists** (`retry-on`, `abort-on`, `record-on`, `ignore-on`) can be YAML lists or comma-separated values.
- **Placeholders** (`${…}`) are resolved.
- **Precedence is Spring's**: command-line arguments and test properties over system properties over environment
  variables over `application-<profile>.yml` over `application.yml`. Environment variables use the
  [`R4C_` or `RESILIENCE4CATA_` names](configuration.md) of `resilience4cata-config`. A
  `resilience4cata.properties` file on the class path is still read, below all of them.
- **Profiles**: Spring profile documents (`application-prod.yml`, `spring.config.activate.on-profile`) are
  the natural way; resilience4cata's own `profiles.<name>.*` keys keep working too
  (`resilience4cata.profiles.active: ${spring.profiles.active:}` ties them together).
- Configuration is read once, at startup, like everywhere else in resilience4cata: there is no refresh.

**Validation at startup.** An unknown key or a bad value stops the startup with every problem at once, with
the file and line where it was set:

```text
***************************
APPLICATION FAILED TO START
***************************

Description:

Invalid resilience4cata configuration (1 problem):

    [R4C-CFG-001] unknown key 'resilience4cata.defaults.retry.max-atempts' (class path resource [application.yml] - 4:20). Did you mean 'resilience4cata.defaults.retry.max-attempts'? ...
```

Once the singletons exist, every `resilience4cata.instances.<id>.*` key must match a policy instance, or the
startup fails with [`R4C-CFG-013`](../errors.md#r4c-cfg-013). With lazy beans or pipelines built later, set
`resilience4cata.spring.verify-instances=warn` (the default under `spring.main.lazy-initialization=true`).

The module ships Spring Boot configuration metadata for the `defaults` keys and the switches below, which IDEs
that read it use to complete and document them.

## Customizers and listeners :id=beans

A `ResilienceRegistryCustomizer` bean adjusts the registry builder, for example a named config in code:

<!-- snippet: spring-customizer -->
```java
@Bean
ResilienceRegistryCustomizer slowBackends() {
    return builder -> builder.retry("slow", retry -> retry.maxAttempts(5).delay(Duration.ofSeconds(1)));
}
```

Customizers run in `@Order`, before the properties, so the properties win: `configs.slow.retry.delay` above
overrides the customizer's delay and keeps its `maxAttempts`. A `defaults.<policy>.*` key replaces a
customizer's `<policy>Defaults(...)` for that policy.

Every `EventListener` bean is registered for the event type in its generic signature (a raw listener gets every
event):

<!-- snippet: spring-listener -->
```java
@Bean
EventListener<CircuitBreakerEvent.StateTransition> breakerAlerts(Alerts alerts) {
    return transition -> alerts.send(transition.id() + " is now " + transition.to());
}
```

Listeners run on the thread that caused the event ([events](observability.md#events)). A listener bean must not
depend on a protected bean: the registry needs the listener, and the protected bean needs the registry.

A `Ticker` bean (the testkit's `ManualClock`) becomes the registry's clock. An application that defines its own
`ResilienceRegistry` bean replaces the auto-configured one (customizers and listener beans are then not
applied); the `ResilienceConfig` bean is still there to build it with `config.applyTo(builder)`.

## Metrics, health and the endpoint :id=actuator

- **Metrics**: with `resilience4cata-micrometer` on the class path and a `MeterRegistry` bean (Spring Boot
  Actuator's), the [Micrometer meters](micrometer.md) are registered automatically. Successful calls publish no
  events, so they cost nothing. There are no per-call observations (`ObservationRegistry`): one per call would
  allocate and read the clock on every success.
- **Health**: the `resilience4cata` health indicator reports every circuit breaker (state, failure and slow-call
  rates, calls in the window). It stays **UP** with open breakers: an open breaker is the application protecting
  itself from a failing dependency, not a reason to restart it or take it out of load balancing. List the
  breakers that should turn it DOWN (UNKNOWN while half open) in
  `resilience4cata.spring.health.down-when-open` (`*` for all). It is not part of the liveness or readiness
  groups unless you add it.
- **Endpoint**: `GET /actuator/resilience4cata` returns `registry.snapshot()` as JSON ([its shape](observability.md#snapshots)), and
  `GET /actuator/resilience4cata/{instance}` the policies of one instance id. The last events are a separate endpoint ([event history](#events)). Expose it
  like any endpoint: `management.endpoints.web.exposure.include=health,resilience4cata`.
- **Forcing a breaker open, or resetting it**: `POST /actuator/resilience4cata/{instance}` with
  `{"circuitBreaker": "force-open"}` calls the breaker's `forceOpen()`, which rejects every call until a reset, and
  `{"circuitBreaker": "reset"}` its `reset()`, back to closed with an empty window. The answer is the instance's
  snapshot after the change: 404 when no circuit breaker has that id, 400 for another value. The endpoint's access
  is read-only by default, so the operation answers only with
  `management.endpoint.resilience4cata.access=unrestricted`. Keep it behind the actuator's security.

### Event history :id=events

From 1.4.0, `resilience4cata.spring.events.buffer-size` above 0 keeps the last events of each instance id in an
[`EventHistory`](observability.md#history) bean and adds the `resilience4cataevents` endpoint, read-only:
`GET /actuator/resilience4cataevents` returns the events of every instance and
`GET /actuator/resilience4cataevents/{instance}` those of one, oldest first (404 when no policy has that id).

```properties
resilience4cata.spring.events.buffer-size=50
management.endpoints.web.exposure.include=health,resilience4cata,resilience4cataevents
```

```json
{"events": [
  {"id": "payments", "type": "Retry.Retrying", "time": "2027-01-12T09:30:01.204Z", "attempt": 1, "delay": "PT0.2S",
   "failure": {"type": "java.net.ConnectException", "message": "Connection refused"}},
  {"id": "payments", "type": "CircuitBreaker.StateTransition", "time": "2027-01-12T09:30:01.731Z", "from": "CLOSED", "to": "OPEN"}
]}
```

The default, 0, keeps nothing and has no endpoint: Resilience4j's event endpoints are on by default, these are not,
because the history makes every rejection, retry and fallback allocate its event and keeps the failures it holds
([cost and memory](observability.md#history)). A negative size fails the startup
([`R4C-SPR-007`](../errors.md#r4c-spr-007)). The history uses the application's `Ticker` bean when there is one, so
it follows a manual clock in tests; an `EventHistory` bean of your own replaces it. With a `ResilienceRegistry` bean
of your own, register the history on it (`.listen(ResilienceEvent.class, history)`): otherwise the endpoint stays
empty, and the startup logs a warning.

### OpenTelemetry :id=opentelemetry

The auto-configuration binds only Micrometer. To export the [OpenTelemetry metrics](opentelemetry.md) instead,
add `dev.resilience4cata:resilience4cata-opentelemetry` and three beans next to your `OpenTelemetry` bean:

<!-- snippet: spring-opentelemetry -->
```java
@Bean
OpenTelemetryMetrics resilienceMetrics(OpenTelemetry openTelemetry) {
    return OpenTelemetryMetrics.create(openTelemetry); // closed with the context
}

@Bean
ResilienceRegistryCustomizer resilienceCounters(OpenTelemetryMetrics metrics) {
    return metrics::register; // the counters' listener, before the registry is built
}

@Bean
SmartInitializingSingleton resilienceGauges(OpenTelemetryMetrics metrics, ResilienceRegistry registry) {
    return () -> metrics.bindTo(registry); // the gauges, read at each collection
}
```

The customizer registers the counters' listener before the registry is built, the gauges are bound once every
singleton exists, and the metrics bean is closed with the context, which removes the gauges. With Micrometer on
the class path too, set `resilience4cata.spring.metrics.enabled=false` so that events are not counted twice.

## Switches :id=switches

| Property | Default | Effect |
|---|---|---|
| `resilience4cata.spring.wrap` | `true` | Replace beans of annotated interfaces by their wrapper |
| `resilience4cata.spring.exclude` | empty | Bean names to leave alone: no subclass, no wrapper, no checks |
| `resilience4cata.spring.allow-retry-inside-transaction` | `false` | Allow `@Retry`/`@Hedge` on transactional methods of annotated classes (one transaction for every attempt) instead of failing with R4C-SPR-004 |
| `resilience4cata.spring.allow-missing-processor` | `false` | Start even when a bean has resilience4cata annotations but no generated class (its policies do not run) instead of failing with R4C-SPR-006 |
| `resilience4cata.spring.verify-instances` | `fail` (`warn` with lazy initialization) | `fail`, `warn` or `off` for instance keys that match nothing |
| `resilience4cata.spring.health.down-when-open` | empty | Breaker ids (or `*`) that turn the health DOWN while open |
| `resilience4cata.spring.metrics.enabled` | `true` | Register the Micrometer meters |
| `resilience4cata.spring.context-propagation.enabled` | `false` | Register a `MicrometerContextPropagator` when `io.micrometer:context-propagation` is on the class path ([context](async.md#context-frameworks)) |
| `management.health.resilience4cata.enabled` | `true` | The health indicator |

## Tests :id=testing

Declare a `ManualClock` bean: retry pauses, bulkhead and rate limiter waits and timeouts follow it, so a test
never sleeps ([testing guide](testing.md)).

<!-- snippet: spring-test -->
```java
@TestConfiguration
static class TestClock {

    @Bean
    ManualClock clock() {
        return new ManualClock(); // retry pauses, waits and timeouts follow it instead of the system clock
    }
}

@Autowired
OrderService orders;

@Autowired
ManualClock clock;

@Autowired
OrderRepository repository; // fails the first loads it is told to

@Test
void retriesWithoutSleeping() {
    repository.failures.set(2);

    assertThat(orders.find("42")).isEqualTo(new Order("42"));
    assertThat(clock.elapsed()).isPositive(); // the two pauses, taken on the manual clock
}
```

Test doubles of protected beans:

- `@MockitoBean` replaces the bean with the bare mock, without the policies, for an annotated interface or class.
- `@MockitoSpyBean` on an annotated interface injects the bare spy too, so `verify(spy)` works; on an annotated
  class the spy keeps the policies.
- A test context shared by several test classes shares one registry, so an open breaker stays open across them:
  reset it with `registry.circuitBreaker(id).reset()`, or use `@DirtiesContext`.

## AOT and native images :id=aot

Spring AOT (the processing step of a native image build, or of an AOT-optimized JVM application) works:

- the swap of annotated classes happens while the bean definitions are processed, so the generated code calls
  `new OrderService$Resilient(...)` directly, and the post-processor that swapped them is left out of the
  optimized context;
- interface beans are still wrapped at run time with `Resilient.of`, which finds `StockClient$Resilient` by
  name. The annotation processor writes GraalVM reachability metadata for every generated class
  (`META-INF/native-image/dev.resilience4cata.generated/…`), so no Spring runtime hints are needed;
- properties are read at run time, but conditions are fixed at build time, as everywhere in Spring AOT:
  `resilience4cata.spring.metrics.enabled`, `management.health.resilience4cata.enabled`, the endpoint's
  exposure, and `resilience4cata.spring.exclude` for annotated classes.

Spring Boot 4 needs GraalVM 25 or newer for native images. The project's CI builds a native image of a small
application (an annotated class, a wrapped interface with a fallback, YAML configuration, Actuator's health, metrics
and the resilience4cata endpoint over Tomcat, and `Mono` and `Flux` methods of both styles served by Spring MVC) with
Spring Boot's and GraalVM's Gradle plugins, and runs its tests inside the image.

> [!MEASURED]
> In that application's native image, resilience4cata adds 1.9 MB of image, 11 ms of startup (78 ms against 67 ms
> to the first answered request) and 9–11 MB of RSS ([Native image footprint](../benchmarks.md#native-footprint)).

## Cost per call :id=cost

A protected bean is the generated subclass or wrapper, so a call through Spring costs what the policy costs without
it: no aspect or proxy runs on the call.

> [!MEASURED]
> AWS `c7g.xlarge` (Graviton3), Spring Boot 4.1.2, resilience4cata 0.13.0 against resilience4j-spring-boot4 2.4.0's
> aspects with equivalent settings, nanoseconds per call with 1 / 4 threads. resilience4cata allocates 0 B in every
> row. From [Framework beans and a full comparison (2026-11-01)](../benchmarks.md#frameworks).

| Call | resilience4cata | Resilience4j's aspects |
|---|---:|---:|
| Retry, first attempt succeeds | 1.1 / 1.1 | 1346.0 / 1530.9 |
| Circuit breaker | 1.5 / 1.4 | 1737.0 / 2142.5 |
| Bulkhead | 20.4 / 280.4 | 1687.7 / 4411.2 |
| Retry, breaker, rate limiter and bulkhead | 62.1 / 289.6 | 6104.4 / 8317.4 |

Resilience4j's aspects also allocate 1.6 to 6.3 KB per call: their pointcut is dynamic, and matching it loads a class
by name on every call.

## Limits :id=limits

- Annotated interfaces change the bean type to the wrapper: inject the interface. Calls on `this` inside the
  implementation are not protected. One annotated interface per bean.
- `@Bean` methods must return the generated class themselves; a full `@Configuration` class with `@Bean`
  methods cannot be annotated ([`R4C-SPR-002`](../errors.md#r4c-spr-002)).
- With annotated classes, class-based proxies such as `@Transactional` run outside the policies; a retried or
  hedged transactional method fails the startup ([`R4C-SPR-004`](../errors.md#r4c-spr-004)) unless allowed. The
  check reads the class files, so a native image skips it: it runs in the JVM build and tests.
- Methods that the constructor calls on `this` run before the policies are set up
  ([annotated classes](annotated-classes.md)).
- No per-call observations, no hot reload of the configuration. The [event history](#events) is off by default.
- Spring Boot DevTools restarts work: each restart uses the generated classes of the new restart class loader, and
  work the library runs later (a retry's next attempt, an async timeout) runs with that loader. A restart builds a
  new registry, so the policies start over (breakers closed, windows empty). A change to the annotations takes effect
  once the build DevTools watches has run the annotation processor again (the Gradle or Maven build does).
