# Spring Boot

在 Spring Boot 4 应用中使用 resilience4cata：带注解的 bean 由生成的代码保护，注册表从 `application.yml` 配置，Actuator 获得一个健康指示器、一个端点和指标。

模块 `resilience4cata-spring`（自 0.4.0 起提供）是一个 Spring Boot 自动配置。它不会在调用路径上添加任何东西：没有代理、切面或拦截器。受保护的 bean *就是*注解处理器生成的那个类，因此一次调用的开销与不使用 Spring 时相同。

**要求：** Spring Boot 4.1 或更新版本（在最旧的受支持版本 4.1.0 以及最新的 4.1 版本上测试）和 Java 21。Spring Boot 3.5 请见 [Spring Boot 3](#spring-boot-3)。

## 安装 :id=install

添加该模块，并且与任何使用注解的场景一样，添加注解处理器（[安装](../start/installation.md)）。该模块会带入 `resilience4cata-core` 和 `resilience4cata-config`。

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

> 没有注解处理器就不会生成任何东西，因此启动会以 [`R4C-SPR-006`](../errors.md#r4c-spr-006) 失败：一个类或接口带有 resilience4cata 注解但没有生成类的 bean 将在没有保护的情况下运行。该检查读取 bean 类型的类文件（注解的保留策略是 `CLASS`），对于原生镜像，它在构建时的 Spring AOT 处理阶段运行，并以同样的方式让构建失败（自 1.2.0 起）；镜像本身无法读取类文件。`resilience4cata.spring.allow-missing-processor=true` 可以关闭它。

### Spring Boot 3 :id=spring-boot-3

对于 Spring Boot 3.5 应用，用 `resilience4cata-spring-boot3`（从 1.3.0 起）代替 `resilience4cata-spring` 作为依赖；BOM 管理这两者的版本。它是同一个自动配置，由同一份源码针对 Spring Boot 3.5 和 Java 21 编译，因此本指南的全部内容都同样适用：相同的包、属性、bean、错误码和端点。健康指示器使用 Spring Boot 3 的（`spring-boot-actuator`），Spring Boot 3 没有 HTTP 服务分组：请自行创建 `@HttpExchange` 客户端（[HTTP 服务客户端](#http-service-clients)）。classpath 上只放这两个模块中的一个。

```groovy
implementation 'dev.resilience4cata:resilience4cata-spring-boot3'   // in place of resilience4cata-spring
```

它在最旧的受支持版本 Spring Boot 3.5.0 以及最新的 3.5 版本上测试，使用的就是 Spring Boot 4 模块自己的测试；项目的 CI 还在一个 Spring Boot 3 应用上运行共享的原生镜像场景。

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
- 在原生镜像中，保持 `spring.cloud.openfeign.lazy-attributes-resolution` 关闭：Spring Cloud OpenFeign 的 AOT 处理不支持它。这样客户端的属性（包括 `url`）会在构建时固定；`RequestInterceptor` 仍可在运行时改变目标（`RequestTemplate.target`）。项目的 CI 在 Spring Boot 4.2 原生镜像中运行一个 OpenFeign 客户端（[AOT 和原生镜像](#aot)）。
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

## 每个功能的 Spring 用法 :id=features

本节的每个策略都放在一个贴近实际的 Spring bean 上：一个[带注解的类](#classes)，运维需要调整的值写在 `application.yml` 的 `resilience4cata.instances.<name>` 下。那里的键优先于注解中的值（除非注解写了 `locked = true`），因此注解保存合理的默认值，YAML 保存随环境变化的部分；键、id 和优先级见[配置](#configuration)，每个策略的页面列出了它的全部属性。本节的所有代码都在该模块的测试中运行，运行在同一个 Spring MVC 应用里，使用文中所示的 YAML。

### 重试 :id=feature-retry

只重试下次可能成功的失败。使用 Spring 的 `RestClient` 或 `RestTemplate` 时，这指的是 `ResourceAccessException`（I/O 错误）或 `HttpServerErrorException`（5xx），而不是 `HttpClientErrorException`（4xx），后者只会再次失败；并且只重试可以安全重复的操作。带注解类中被重试的方法不能是 `@Transactional`：所有尝试会共用一个事务，因此启动会以 [`R4C-SPR-004`](../errors.md#r4c-spr-004) 失败（解决办法见[带注解的类](#classes)）。使用 Micrometer 时，重试次数计入 `r4c.retry.retries`，放弃的调用计入 `r4c.retry.gave.up`，两者都带 `name` 标签（全部属性见[重试](../policies/retry.md)）。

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

### 熔断器 :id=feature-circuit-breaker

给熔断器起一个 `name`：它的配置就有了一个简短的 YAML 键，actuator 也用这个 id 显示它（`GET /actuator/resilience4cata/inventory` 返回它的状态和比率）。熔断器打开期间，调用会立即以 `CallNotPermittedException` 失败，不会到达客户端：把它映射为 503（见[下文](#feature-rejections)），或者加一个降级。健康检查指示器会列出它，但它打开时仍保持 UP，除非你在 `resilience4cata.spring.health.down-when-open` 中列出它（[actuator](#actuator)）。默认值（100 次调用的窗口，并且要满 100 次才开始计算比率）适合流量大的端点；流量较小时，调低 `window-size` 和 `minimum-calls`（[熔断器](../policies/circuit-breaker.md)）。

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

### 限流器 :id=feature-rate-limiter

限流器让应用保持在某个配额之内，例如合作方 API 允许的每秒调用数。它只统计一个 JVM 的调用，所以应用有多个副本时，给每个副本分配它那一份配额。`max-wait: 0s`（默认值）时，超出配额的调用会立即以 `RateLimitExceededException` 失败，[下文](#feature-rejections)的 advice 会把它变成 429；更长的 `max-wait` 会让调用方等待许可，在此期间占用它的请求线程。拒绝次数计入带 `kind=ratelimiter` 的 `r4c.calls.rejected`（[限流器](../policies/rate-limiter.md)）。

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

### 舱壁隔离 :id=feature-bulkhead

舱壁隔离限制一个方法中同时运行的调用数，使一个慢依赖无法占满 Tomcat 的所有请求线程，或者在 `spring.threads.virtual.enabled=true` 时无限制地堆积。在 Web 应用中让 `max-wait` 保持为 0：等待槽位的请求会一直占着它的线程。舱壁满时抛出 `BulkheadFullException`，它是一个 `CallRejectedException`（[下文](#feature-rejections)映射为 503）；gauge `r4c.bulkhead.concurrent.calls` 和端点会显示它的占用情况（[舱壁隔离](../policies/bulkhead.md)）。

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

### 自适应限流 :id=feature-adaptive-limit

当你定不出这个数字时，用它代替舱壁隔离：与其他应用共享的搜索集群、会自动伸缩的服务。上限从 `initial-limit` 开始，然后随着延迟变化在 `min-limit` 和 `max-limit` 之间移动；超过当前上限的调用会立即以 `AdaptiveLimitFullException` 失败（[下文](#feature-rejections)映射为 503）。当前上限是 gauge `r4c.adaptivelimit.limit`，也出现在端点的响应中（`GET /actuator/resilience4cata/search`）。和舱壁隔离一样，它限制的是一个 JVM（[自适应限流](../policies/adaptive-limit.md)）。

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

### 超时 :id=feature-timeout

同步的 `@Timeout` 会中断执行调用的线程（这里是一个请求线程），调用只有在响应中断时才会停止；抛出 `CallTimeoutException` 之前会清除中断标志。因此请保留 HTTP 客户端自己的连接超时和读取超时，把 `@Timeout` 作为上限。接收 `CallTimeoutException` 的同级降级方法只处理超时。对于返回 `CompletableFuture` 的方法，不会中断任何东西：future 以 `CallTimeoutException` 失败，客户端的 future 被取消；从 Spring MVC 控制器返回时，这个失败同样会到达你的 `@ExceptionHandler`（[下文](#feature-rejections)映射为 504）。`@Timeout` 没有 `name`，所以它的 YAML 键是方法的派生 id，写在方括号里（[超时](../policies/timeout.md)）。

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

### 对冲请求 :id=feature-hedge

对冲适用于对副本的幂等读取，且这些副本最慢的响应远慢于平常的响应：第一次尝试在 `delay` 之后仍无响应时，开始第二次尝试，最先到达的响应胜出，另一次尝试的 future 被取消。方法必须返回 `CompletableFuture`（或 `Mono`）；从控制器原样返回它。根据你测得的延迟在 YAML 中设置 `delay`，并关注 `r4c.hedge.hedged` 和 `r4c.hedge.won`。与重试一样，带注解类中 `@Transactional` 方法上的对冲会使启动以 [`R4C-SPR-004`](../errors.md#r4c-spr-004) 失败（[对冲请求](../policies/hedge.md)）。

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

### 降级 :id=feature-fallback

降级是最外层，所以它看到的是最终结果：重试放弃后的最后一次失败，以及每一次拒绝和超时。把它写成 bean 的同级方法（不能是 `private`）：它在 bean 上运行，因此可以使用注入的协作者。处理器类（`@Fallback(value = …)`）通过它的无参构造器创建，而不是由 Spring 创建，所以不会注入任何东西。用 `skipOn` 放过那些应当由你的 `@ExceptionHandler` 处理的失败，例如表示 bug 的 4xx；每次降级给出结果都会计入 `r4c.fallback.applied`（[降级](../policies/fallback.md)）。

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

### 组合与顺序 :id=feature-combining

一个调用其他服务时的典型组合。默认情况下熔断器在重试之内，记录每一次尝试；`@PolicyOrder({CIRCUIT_BREAKER, RETRY})` 让它每个操作只记录一次，此时打开的熔断器会在第一次尝试之前就拒绝调用。无论顺序如何，降级始终在最外层。`name` 相同的策略共用一个 YAML 条目，每个策略一个键（[改变顺序](../policies/README.md#changing-the-order)）。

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

对于无法加注解的代码（第三方 SDK、生成的客户端），注入 `ResilienceRegistry` bean，并在构造器中构建一次 [`Pipeline`](pipeline.md)；它是不可变且线程安全的，所以每次调用都复用它。它的策略就是 registry 的策略：由 `resilience4cata.instances.geocoder.*` 配置，并且和带注解的策略一样出现在端点、指标和健康检查指示器中。启动之后才构建的 pipeline（首次使用时、在 `@Lazy` bean 中）在检查实例键时还不存在：参见[配置](#configuration)中的 `verify-instances`。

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

### 把拒绝映射为 HTTP 状态 :id=feature-rejections

不加处理时，拒绝和其他异常一样是 500。一个 `@RestControllerAdvice` 就能给每种拒绝对应的状态：`CallRejectedException` 是所有拒绝（熔断器打开、舱壁隔离或自适应限流已满、限流器）的父类，映射为 503；它的子类 `RateLimitExceededException` 映射为带 `Retry-After` 的 429；`CallTimeoutException` 映射为 504，控制器返回的 `CompletableFuture` 也是如此。Spring 会选择最具体的 `@ExceptionHandler`，与方法的顺序无关。拒绝没有堆栈（每个策略反复抛出同一个实例），`id()` 给出拒绝该调用的实例。方法上的 `@Fallback` 会在 advice 之前处理拒绝。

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

## 配置 :id=configuration

策略读取应用 `resilience4cata` 下的属性，使用[配置参考](../reference/configuration.md)中的键，kebab-case 或 camelCase 均可：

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

- 包含字母、数字、`_` 和 `-` 以外字符的**实例 id**（派生的 `<type>#<method>(<parameter types>)`）要放在方括号中，就像 Spring 书写 map 键那样：YAML 中为 `"[com.acme.StockClient#available(java.lang.String)]"`，`.properties` 中为 `resilience4cata.instances[com.acme.StockClient#available(java.lang.String)].timeout.value=3s`。
- **列表**（`retry-on`、`abort-on`、`record-on`、`ignore-on`）可以是 YAML 列表或逗号分隔的值。
- **占位符**（`${…}`）会被解析。
- **优先级遵循 Spring**：命令行参数和测试属性高于系统属性，系统属性高于环境变量，环境变量高于 `application-<profile>.yml`，后者高于 `application.yml`。环境变量使用 `resilience4cata-config` 的 [`R4C_` 或 `RESILIENCE4CATA_` 名称](configuration.md)。类路径上的 `resilience4cata.properties` 文件仍然会被读取，优先级低于以上所有来源。
- **Profile**：Spring 的 profile 文档（`application-prod.yml`、`spring.config.activate.on-profile`）是自然的方式；resilience4cata 自己的 `profiles.<name>.*` 键也继续有效（`resilience4cata.profiles.active: ${spring.profiles.active:}` 把两者联系起来）。
- 与 resilience4cata 的其他地方一样，配置只在启动时读取一次：没有刷新。

**启动时校验。** 未知的键或错误的值会终止启动，并一次性列出所有问题，以及它们被设置的文件和行号：

```text
***************************
APPLICATION FAILED TO START
***************************

Description:

Invalid resilience4cata configuration (1 problem):

    [R4C-CFG-001] unknown key 'resilience4cata.defaults.retry.max-atempts' (class path resource [application.yml] - 4:20). Did you mean 'resilience4cata.defaults.retry.max-attempts'? ...
```

单例创建完成后，每个 `resilience4cata.instances.<id>.*` 键都必须匹配一个策略实例，否则启动会以 [`R4C-CFG-013`](../errors.md#r4c-cfg-013) 失败。如果有延迟加载的 bean 或之后才构建的 pipeline，请设置 `resilience4cata.spring.verify-instances=warn`（在 `spring.main.lazy-initialization=true` 下的默认值）。

该模块为 `defaults` 键和下面的开关提供 Spring Boot 配置元数据，读取它的 IDE 会用它来补全和说明这些键。

## Customizer 和监听器 :id=beans

`ResilienceRegistryCustomizer` bean 可以调整注册表 builder，例如在代码中定义一个命名配置：

<!-- snippet: spring-customizer -->
```java
@Bean
ResilienceRegistryCustomizer slowBackends() {
    return builder -> builder.retry("slow", retry -> retry.maxAttempts(5).delay(Duration.ofSeconds(1)));
}
```

Customizer 按 `@Order` 运行，在属性之前，因此属性优先：上面的 `configs.slow.retry.delay` 会覆盖 customizer 的延迟，并保留它的 `maxAttempts`。`defaults.<policy>.*` 键会替换 customizer 对该策略的 `<policy>Defaults(...)`。

每个 `EventListener` bean 都会按其泛型签名中的事件类型注册（原始类型的监听器会收到所有事件）：

<!-- snippet: spring-listener -->
```java
@Bean
EventListener<CircuitBreakerEvent.StateTransition> breakerAlerts(Alerts alerts) {
    return transition -> alerts.send(transition.id() + " is now " + transition.to());
}
```

监听器在引发事件的线程上运行（[事件](observability.md#events)）。监听器 bean 不得依赖受保护的 bean：注册表需要监听器，而受保护的 bean 需要注册表。

`Ticker` bean（testkit 的 `ManualClock`）会成为注册表的时钟。定义了自己的 `ResilienceRegistry` bean 的应用会替换自动配置的那个（此时不会应用 customizer 和监听器 bean）；`ResilienceConfig` bean 仍然存在，可以用 `config.applyTo(builder)` 构建它。

## 指标、健康检查和端点 :id=actuator

- **指标**：当类路径上有 `resilience4cata-micrometer` 且存在一个 `MeterRegistry` bean（Spring Boot Actuator 的）时，[Micrometer meter](micrometer.md) 会自动注册。成功的调用不发布事件，因此没有开销。没有按调用的 observation（`ObservationRegistry`）：每次调用一个会在每次成功时进行内存分配并读取时钟。
- **健康检查**：`resilience4cata` 健康指示器报告每个熔断器（状态、失败率和慢调用率、窗口中的调用）。熔断器打开时它仍保持 **UP**：打开的熔断器是应用在保护自己免受失败依赖的影响，而不是重启它或把它移出负载均衡的理由。把应该让它变为 DOWN（半开时为 UNKNOWN）的熔断器列在 `resilience4cata.spring.health.down-when-open` 中（`*` 表示全部）。除非你添加它，否则它不属于 liveness 或 readiness 组。
- **端点**：`GET /actuator/resilience4cata` 以 JSON 返回 `registry.snapshot()`（[它的结构](observability.md#snapshots)），`GET /actuator/resilience4cata/{instance}` 返回一个实例 id 的策略。最近的事件是一个单独的端点（[事件历史](#events)）。像任何端点一样暴露它：`management.endpoints.web.exposure.include=health,resilience4cata`。
- **强制打开熔断器，或重置它**：向 `POST /actuator/resilience4cata/{instance}` 发送 `{"circuitBreaker": "force-open"}` 会调用该熔断器的 `forceOpen()`，在重置之前拒绝所有调用；发送 `{"circuitBreaker": "reset"}` 会调用它的 `reset()`，使其回到关闭状态并清空窗口。响应是变更之后该实例的快照：没有熔断器使用该 id 时返回 404，其他值返回 400。端点的访问权限默认是只读的，因此只有设置 `management.endpoint.resilience4cata.access=unrestricted` 后这个操作才会响应。请把它放在 actuator 的安全控制之后。

### 事件历史 :id=events

从 1.4.0 起，`resilience4cata.spring.events.buffer-size` 大于 0 时，会在一个 [`EventHistory`](observability.md#history) bean 中保留每个实例 id 最近的事件，并添加只读的 `resilience4cataevents` 端点：`GET /actuator/resilience4cataevents` 返回所有实例的事件，`GET /actuator/resilience4cataevents/{instance}` 返回某一个实例的事件，最早的在前（没有策略使用该 id 时返回 404）。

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

默认值 0 不保留任何东西，也没有端点：Resilience4j 的事件端点默认开启，而这些不是，因为历史会让每次拒绝、重试和降级都分配其事件，并保留事件携带的失败（[开销与内存](observability.md#history)）。为负数的大小会导致启动失败（[`R4C-SPR-007`](../errors.md#r4c-spr-007)）。如果应用有 `Ticker` bean，历史会使用它，因此在测试中它会跟随手动时钟；你自己的 `EventHistory` bean 会替换它。如果你有自己的 `ResilienceRegistry` bean，请在其上注册历史（`.listen(ResilienceEvent.class, history)`）：否则端点会是空的，并且启动时会记录一条警告。

### OpenTelemetry :id=opentelemetry

自动配置只绑定 Micrometer。要改为导出 [OpenTelemetry 指标](opentelemetry.md)，请添加 `dev.resilience4cata:resilience4cata-opentelemetry`，并在你的 `OpenTelemetry` bean 旁边添加三个 bean：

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

customizer 在注册表构建之前注册计数器的监听器，gauge 在所有单例都存在后绑定，指标 bean 随 context 一起关闭，从而移除 gauge。如果类路径上也有 Micrometer，请设置 `resilience4cata.spring.metrics.enabled=false`，以免事件被统计两次。

## 开关 :id=switches

| 属性 | 默认值 | 作用 |
|---|---|---|
| `resilience4cata.spring.wrap` | `true` | 用包装器替换带注解接口的 bean |
| `resilience4cata.spring.exclude` | 空 | 不做处理的 bean 名称：不生成子类、不包装、不检查 |
| `resilience4cata.spring.allow-retry-inside-transaction` | `false` | 允许在带注解类的事务方法上使用 `@Retry`/`@Hedge`（所有尝试共用一个事务），而不是以 R4C-SPR-004 失败 |
| `resilience4cata.spring.allow-missing-processor` | `false` | 即使某个 bean 带有 resilience4cata 注解但没有生成类（其策略不会运行）也照常启动，而不是以 R4C-SPR-006 失败 |
| `resilience4cata.spring.verify-instances` | `fail`（延迟初始化时为 `warn`） | 对不匹配任何东西的实例键采取 `fail`、`warn` 或 `off` |
| `resilience4cata.spring.health.down-when-open` | 空 | 打开时让健康状态变为 DOWN 的熔断器 id（或 `*`） |
| `resilience4cata.spring.metrics.enabled` | `true` | 注册 Micrometer meter |
| `resilience4cata.spring.context-propagation.enabled` | `false` | 当 class path 上有 `io.micrometer:context-propagation` 时注册一个 `MicrometerContextPropagator`（[上下文](async.md#context-frameworks)） |
| `management.health.resilience4cata.enabled` | `true` | 健康指示器 |

## 测试 :id=testing

声明一个 `ManualClock` bean：重试暂停、舱壁隔离和限流器的等待以及超时都会跟随它，因此测试从不真正睡眠（[测试指南](testing.md)）。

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

受保护 bean 的测试替身：

- `@MockitoBean` 用纯粹的 mock 替换 bean，不带策略，适用于带注解的接口或类。
- 带注解接口上的 `@MockitoSpyBean` 同样注入纯粹的 spy，因此 `verify(spy)` 可以工作；在带注解的类上，spy 保留策略。
- 被多个测试类共享的测试 context 共享同一个注册表，因此打开的熔断器在它们之间保持打开：用 `registry.circuitBreaker(id).reset()` 重置它，或者使用 `@DirtiesContext`。

## AOT 和原生镜像 :id=aot

Spring AOT（原生镜像构建或 AOT 优化的 JVM 应用的处理步骤）可以工作：

- 带注解类的替换发生在处理 bean 定义时，因此生成的代码直接调用 `new OrderService$Resilient(...)`，执行替换的后处理器会被排除在优化后的 context 之外；
- 接口 bean 仍然在运行时用 `Resilient.of` 包装，它按名称找到 `StockClient$Resilient`。注解处理器为每个生成类写出 GraalVM 可达性元数据（`META-INF/native-image/dev.resilience4cata.generated/…`），因此不需要 Spring 运行时 hint；
- 属性在运行时读取，但条件在构建时就固定了，与 Spring AOT 中的其他地方一样：`resilience4cata.spring.metrics.enabled`、`management.health.resilience4cata.enabled`、端点的暴露，以及针对带注解类的 `resilience4cata.spring.exclude`。

Spring Boot 4 的原生镜像需要 GraalVM 25 或更新版本。本项目的 CI 使用 Spring Boot 和 GraalVM 的 Gradle 插件为一个小应用构建原生镜像（一个带注解的类、一个带降级的包装接口、YAML 配置、Actuator 的健康检查、指标以及通过 Tomcat 提供的 resilience4cata 端点，还有由 Spring MVC 提供的两种风格的 `Mono` 和 `Flux` 方法），并在镜像内运行它的测试。

> [!MEASURED]
> 在该应用的原生镜像中，resilience4cata 增加了 1.9 MB 的镜像大小、11 ms 的启动时间（到第一个被应答的请求为 78 ms 对 67 ms）以及 9–11 MB 的 RSS（[原生镜像占用](../benchmarks.md#native-footprint)）。

## 每次调用的开销 :id=cost

受保护的 bean 就是生成的子类或包装器，因此通过 Spring 的调用与不经过 Spring 时策略本身的开销相同：调用中不会运行任何切面或代理。

> [!MEASURED]
> AWS `c7g.xlarge`（Graviton3），Spring Boot 4.1.2，resilience4cata 0.13.0 与配置等价的 resilience4j-spring-boot4 2.4.0 切面对比，1 / 4 个线程下每次调用的纳秒数。resilience4cata 在每一行都分配 0 B。来自[框架 bean 与全面对比（2026-11-01）](../benchmarks.md#frameworks)。

| 调用 | resilience4cata | Resilience4j 的切面 |
|---|---:|---:|
| 重试，第一次尝试即成功 | 1.1 / 1.1 | 1346.0 / 1530.9 |
| 熔断器 | 1.5 / 1.4 | 1737.0 / 2142.5 |
| 舱壁 | 20.4 / 280.4 | 1687.7 / 4411.2 |
| 重试、熔断器、限流器和舱壁 | 62.1 / 289.6 | 6104.4 / 8317.4 |

Resilience4j 的切面每次调用还会分配 1.6 到 6.3 KB：它们的切点是动态的，每次调用匹配切点时都会按名称加载一个类。

## 限制 :id=limits

- 带注解的接口会把 bean 类型变成包装器：请注入接口。实现内部对 `this` 的调用不受保护。每个 bean 一个带注解的接口。
- `@Bean` 方法必须自己返回生成的类；带有 `@Bean` 方法的完整 `@Configuration` 类不能加注解（[`R4C-SPR-002`](../errors.md#r4c-spr-002)）。
- 使用带注解的类时，`@Transactional` 这样的基于类的代理在策略之外运行；被重试或对冲的事务方法会使启动失败（[`R4C-SPR-004`](../errors.md#r4c-spr-004)），除非显式允许。该检查读取类文件，因此原生镜像会跳过它：它在 JVM 构建和测试中运行。
- 构造函数对 `this` 调用的方法在策略设置好之前运行（[带注解的类](annotated-classes.md)）。
- 没有按调用的 observation，配置没有热重载。[事件历史](#events)默认关闭。
- Spring Boot DevTools 的重启可以工作：每次重启都使用新的重启类加载器中的生成类，库之后运行的工作（重试的下一次尝试、异步超时）也使用那个加载器运行。重启会构建一个新的注册表，因此策略从头开始（熔断器关闭、窗口为空）。对注解的修改会在 DevTools 监视的构建再次运行注解处理器之后生效（Gradle 或 Maven 构建会运行它）。
