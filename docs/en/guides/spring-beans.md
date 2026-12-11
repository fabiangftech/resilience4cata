# Spring Boot: annotated beans

Which beans Spring Boot protects with the generated code, and how: annotated classes, annotated interfaces and clients, and reactive beans.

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
  OpenFeign client in a Spring Boot 4.2 native image ([AOT and native images](spring-testing.md#aot)).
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
