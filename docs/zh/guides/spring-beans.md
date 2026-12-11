# Spring Boot: 注解 Bean

Spring Boot 用生成的代码保护哪些 Bean，以及如何保护：注解类、注解接口与客户端，以及响应式 Bean。

## 带注解的类 :id=classes

给类本身加注解。这是 Spring 中推荐的风格：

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

注解处理器生成 `OrderService$Resilient extends OrderService`，集成会让 Spring 在任何 bean 定义指向 `OrderService` 的地方（组件扫描、`@Import`、`registerBean`）实例化它。因此：

- 该 bean 仍然是一个 `OrderService`：它可以通过它的类、它的接口、`@Qualifier`、`List<…>` 注入，并保留它的名称、作用域和 `@Primary`（在 request 或 session 作用域中，每个请求或会话获得自己的生成类实例，它们都共享命名的策略）；
- 对 `this` 的调用（`findAgain` 调用 `find`）会经过策略，这与 Spring AOP 和 Spring 自己的 `@Retryable` 不同；
- 构造函数注入照常工作：生成的构造函数接收 `ResilienceRegistry`（按类型注入），后面是原来的参数，并保留它们的名称和注解（多个构造函数之一上的 `@Autowired`、`@Qualifier`、`@Value`；参见[带注解的类](annotated-classes.md#constructor-injection)）。字段和 setter 注入以及 `@PostConstruct` 会被继承。

返回 `new OrderService(...)` 的 `@Bean` 方法会产生一个没有保护的 bean，因此启动会以 [`R4C-SPR-001`](../errors.md#r4c-spr-001) 失败：请改为注册该类，或者在方法中返回 `new OrderService$Resilient(registry, ...)`。

**类之上的代理。** 生成的类不是 `final`，因此 Spring 仍然可以在它外面套一个基于类的代理（`@Transactional`、`@Cacheable`、`@Async`、作用域 bean）。代理位于策略之外。对于事务来说，这意味着所有尝试共用一个事务，并且在一次失败的尝试将其标记为 rollback-only 之后，后续成功的尝试会在提交时以 `UnexpectedRollbackException` 失败。因此，一个同时被重试或对冲且带事务的方法（Spring 或 Jakarta 的 `@Transactional`，其传播方式会加入或开启事务）会以 [`R4C-SPR-004`](../errors.md#r4c-spr-004) **终止启动**。修复方法是在 bean 实现的接口上声明策略（接口包装器位于事务代理之外：每次尝试一个事务），或者把 `@Transactional` 移到被重试方法所调用的另一个 bean 上。如果你想要的就是一个共享的事务，请设置 `resilience4cata.spring.allow-retry-inside-transaction=true`。`@CircuitBreaker`、`@Timeout`、`@RateLimiter` 和 `@Bulkhead` 只运行一次调用，不受检查。生成的覆盖方法会重复它所覆盖方法的注解，因此方法级别的 Jakarta `@Transactional`（Spring 只在被调用的方法上读取它）会生效，并与 Spring 的一样受到检查。

## 带注解的接口 :id=interfaces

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

实现了带注解接口的 bean 在初始化完成后会被替换为 `Resilient.of(StockClient.class, bean, registry)`。请注入接口：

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

- bean 的类型变成包装器，它只实现 `StockClient`：注入 `HttpStockClient` 会失败，与 JDK 代理一样，启动报告会提示你注入接口。
- 包装器在所有其他后处理器之后应用，因此它包住它们的代理：经过 `@Transactional` 代理的被重试调用，每次尝试都会获得一个新事务。
- `HttpStockClient` 内部对 `this` 的调用不受保护（包装器位于对象之外）。
- request 或 session 作用域的 bean 会被包装一次，包在它的作用域代理外面：每次调用都会到达当前请求或会话的实例。
- 实现了两个互不继承的带注解接口的 bean 会以 [`R4C-SPR-003`](../errors.md#r4c-spr-003) 使启动失败。本身已经是生成类的 bean（`@Bean` 方法自己返回 `Resilient.of(...)`）保持原样。
- 应用的某个 `BeanPostProcessor` 所依赖的 bean 会在包装器的后处理器存在之前创建，因此它会保持未包装的状态：启动会以 [`R4C-SPR-005`](../errors.md#r4c-spr-005) 失败。请通过 `ObjectProvider<StockClient>` 或 `@Lazy` 把它注入到那个后处理器中。带注解的类不受影响。

### HTTP 服务客户端 :id=http-service-clients

Spring 的 HTTP 服务客户端（`@HttpExchange`，通过 `@ImportHttpServices` 注册）是一个带注解的接口，其实现由 Spring 以代理的形式创建。把策略放在接口上即可：该代理是一个实现了这个接口的 bean，因此会像其他 bean 一样被包装。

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

- `RestClient` 对 5xx 响应抛出 `HttpServerErrorException`，对 I/O 错误或读取超时抛出 `ResourceAccessException`：这些会被重试，并计为熔断器的失败。4xx 响应（`HttpClientErrorException`）两者都不是。
- 回退方法是接口的 default 方法；生成的类通过 Spring 的代理调用它们。

在没有 HTTP 服务分组（`@ImportHttpServices`）的 Spring Boot 3 上，或者想自己构建客户端时，用 `HttpServiceProxyFactory` 创建它并声明为 bean：它会以同样的方式被包装。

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

`@FeignClient` 接口的用法相同：Spring Cloud 通过一个 factory bean 构建 Feign 代理，集成会包装该 factory bean 返回的对象。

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

- Feign 对 4xx 响应抛出 `FeignClientException`，对 5xx 抛出 `FeignServerException`，对 I/O 错误或读取超时抛出 `RetryableException`。`abortOn` 和 `ignoreOn` 让 4xx 响应不进入重试和熔断器。
- 除非你自己配置，Spring Cloud OpenFeign 自带的 retryer 是关闭的（`Retryer.NEVER_RETRY`）。请保持关闭，否则 `@Retry` 的每次尝试都会自行重复请求。
- 把客户端的读取超时（`spring.cloud.openfeign.client.config.prices.read-timeout`）设得低于 `@Timeout`：这样慢响应会以 `RetryableException` 结束并被重试，最后一次尝试之后由回退方法给出结果。
- 保持 `spring.cloud.openfeign.circuitbreaker.enabled` 关闭（默认值）：resilience4cata 的熔断器取代它。开启后，Spring Cloud CircuitBreaker 会把每个失败包装成 `NoFallbackAvailableException`，于是 `abortOn`、`ignoreOn` 和回退方法的异常参数都看不到 Feign 的异常：4xx 响应会被重试，慢响应会直接到达调用方，而不是进入回退方法。
- 已测试：Spring Cloud OpenFeign 5.1 在 Spring Boot 4.2 上，4.3 在 Spring Boot 3.5.16 和 3.5.0 上。每个 Spring Cloud 发布系列只支持一条 Spring Boot 版本线，并在启动时检查；没有任何一个支持 Spring Boot 4.1。
- 在原生镜像中，保持 `spring.cloud.openfeign.lazy-attributes-resolution` 关闭：Spring Cloud OpenFeign 的 AOT 处理不支持它。这样客户端的属性（包括 `url`）会在构建时固定；`RequestInterceptor` 仍可在运行时改变目标（`RequestTemplate.target`）。项目的 CI 在 Spring Boot 4.2 原生镜像中运行一个 OpenFeign 客户端（[AOT 和原生镜像](spring-testing.md#aot)）。
- 不使用 Spring 时，用 `Resilient.of` 包装 Feign 客户端（[Feign](http-calls.md#feign)）。

## 响应式 bean :id=reactive

方法返回 Reactor 的 `Mono` 或 `Flux` 的 bean 以同样的方式受到保护，带注解的类和接口都一样，前提是类路径上有 `resilience4cata-reactor`（它不属于 `resilience4cata-all`：[安装](../start/installation.md)）。每次订阅都是经过策略的一次调用；对于 `Flux`，重试和降级只在第一个元素之前起作用，`@Timeout` 是没有元素的时间（[Project Reactor](reactor.md)）。

<!-- snippet: spring-reactive-bean -->
```java
@Retry(name = "ticks", maxAttempts = 3, delay = "5ms", backoff = Backoff.FIXED, jitter = Jitter.NONE)
@Timeout("300ms")
@Bulkhead(name = "ticks", maxConcurrent = 1)
public Flux<String> ticks(String sku) {
    return backend.ticks(sku);
}
```

在 WebFlux 中，从控制器直接返回 bean 的 `Mono` 或 `Flux`；`Flux` 可以以 server-sent events 的形式流式传输：

<!-- snippet: spring-reactive-endpoint -->
```java
@GetMapping(value = "/ticks/{sku}", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
Flux<String> ticks(@PathVariable String sku) {
    return quotes.ticks(sku);   // the bean's Flux as it is: server-sent events
}
```

- `WebFilter` 写入的 **Reactor context**（追踪、Spring Security 的 `ReactiveSecurityContextHolder`、请求 id）会到达每一次尝试和降级。
- **第一个元素之前的失败**与其他失败一样经过你的 `@ExceptionHandler`（例如把 `CallTimeoutException` 映射为 504）。流的第一个元素之后响应已经开始，因此失败会改为结束该流。
- **断开连接的客户端**会经由每个策略取消调用：委托的 `Mono` 或 `Flux` 被取消，舱壁隔离释放它的槽位。
- 带注解类中被重试或对冲的 `Mono` 或 `Flux` 方法外面的**响应式 `@Transactional`** 会使启动失败，与其他方法相同（[R4C-SPR-004](../errors.md#r4c-spr-004)）。
