# Quarkus: 逐个策略

每个策略都放在一个真实的 Quarkus Bean 上，可调的值写在配置里。

## 每个功能的 Quarkus 用法 :id=features

每个策略一个 bean，按 Quarkus 应用的写法：一个由 Quarkus REST 资源提供服务的带注解类，设置放在 `application.properties` 中，拒绝转换成 HTTP 状态码。属性列在各个策略的页面上；本节讲的是在 Quarkus 中有什么不同。下面的每个 bean 都在项目的测试中通过 HTTP 运行。

### 重试 :id=feature-retry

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

Quarkus REST 在 worker 线程上运行返回普通值的方法，因此两次尝试之间的暂停阻塞的是这个线程，而不是事件循环；返回 `CompletionStage` 的方法重试时完全不阻塞。`abortOn` 列出再试一次也无法解决的失败，例如错误的货币代码。在 `application.properties` 中按环境调整尝试次数（也可以用 `%prod.` 或 `%dev.` 前缀）：

<!-- snippet: quarkus-feature-retry-properties -->
```properties
resilience4cata.instances.feature-rates.retry.max-attempts=4
```

`maxAttempts` 包括第一次调用，这与 SmallRye 的 `maxRetries` 不同（[对比](quarkus.md#smallrye)）。带注解类中被重试的方法不能同时是 `@Transactional`（[R4C-QK-002](../errors.md#r4c-qk-002)）：把 `@Transactional` 放到它调用的 repository bean 上，这样每次尝试都有自己的事务（[带注解的类](quarkus-beans.md#classes)）。属性：[重试](../policies/retry.md)。

### 熔断器 :id=feature-circuit-breaker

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

`@Singleton` bean 没有客户端代理，因此构造器注入不需要 `@ApplicationScoped` 带注解类所需的无参构造器（[R4C-QK-005](../errors.md#r4c-qk-005)）。熔断器打开期间，调用会立即以 `CallNotPermittedException` 失败，[映射器](#feature-rejections)把它转换成 503。`/q/health/ready` 上的就绪检查显示每个熔断器的状态，并保持 UP；只有当实例离开该依赖就毫无用处时，才把熔断器的 id 加到 `quarkus.resilience4cata.health.down-when-open` 中（[指标和健康检查](quarkus-observability.md#observability)）。属性：[熔断器](../policies/circuit-breaker.md)。

### 限流器 :id=feature-rate-limiter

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

限流器限制的是这个应用实例发出的调用，例如为了不超出服务商的配额；有多个副本时，每个副本各有自己的许可。许可用完后，调用以 `RateLimitExceededException` 失败，[下文](#feature-rejections)把它映射为 429。设置 `maxWait` 后调用会等待自己的许可：在 worker 线程上这会阻塞线程，所以运行在事件循环上的端点应返回 `CompletionStage`，它的等待不阻塞任何线程。属性：[限流器](../policies/rate-limiter.md)。

### 舱壁 :id=feature-bulkhead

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

阻塞式端点共用 Quarkus 的 worker 线程池（`quarkus.thread-pool.max-threads`）：舱壁防止一个慢依赖占满所有线程，超出上限的调用立即以 `BulkheadFullException` 失败（配合[映射器](#feature-rejections)是 503）。设置 `maxWait` 后，同步调用会在自己的 worker 线程上等待。它取代 SmallRye 的 `@Bulkhead(10)`，且不需要 `@Asynchronous`（[对比](quarkus.md#smallrye)）。属性：[舱壁](../policies/bulkhead.md)。

### 自适应限制 :id=feature-adaptive-limit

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

限制不是固定的 `maxConcurrent`，而是在 `minLimit` 和 `maxLimit` 之间跟随依赖的延迟变化；超出它的调用以 `AdaptiveLimitFullException` 失败（配合[映射器](#feature-rejections)是 503）。填满限制的测试需要知道限制是多少，所以在 `%test` profile 中把它固定下来：

<!-- snippet: quarkus-feature-adaptive-limit-properties -->
```properties
%test.resilience4cata.instances.feature-search.adaptive-limit.initial-limit=2
%test.resilience4cata.instances.feature-search.adaptive-limit.min-limit=2
%test.resilience4cata.instances.feature-search.adaptive-limit.max-limit=2
```

在 dev 模式下给应用加负载时，Dev UI 卡片会显示当前的限制（[Dev UI](quarkus-observability.md#dev-ui)）。属性：[自适应限制](../policies/adaptive-limit.md)。

### 超时 :id=feature-timeout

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

同步超时会中断运行该调用的线程，因此同步 `@Timeout` 方法要留在 worker 线程上（阻塞式端点，普通返回类型的默认情况），绝不能放在事件循环上。fallback 接收 `CallTimeoutException`，所以它只响应超时，其他失败仍会到达调用方。返回 `CompletionStage` 或 `CompletableFuture` 的方法不会被中断：它的 stage 以 `CallTimeoutException` 失败，适合运行在事件循环上的端点：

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

没有 fallback 时，[映射器](#feature-rejections)把超时转换成 504。属性：[超时](../policies/timeout.md)。

### 对冲 :id=feature-hedge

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

对冲需要异步方法（`CompletionStage`、`CompletableFuture` 或 `Mono`）：如果第一次尝试在 `delay` 之后仍没有结果，就开始第二次，先到的结果胜出。只对读操作使用对冲，因为依赖会收到两次请求。之后的尝试在新的虚拟线程上开始，没有调用方的 `ThreadLocal`，所以不要在方法里依赖 `@RequestScoped` bean；[`ContextPropagator`](async.md#context) bean 会把 MDC 和其他 thread-local 带到那里。SmallRye Fault Tolerance 没有对冲。属性：[对冲](../policies/hedge.md)。

### 回退 :id=feature-fallback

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

回退方法在编译时检查：名称、参数和返回类型。它不能是 `private`，因为生成的子类要调用它；它的异常参数决定它响应哪些失败（这里是 `Exception`，所以 `Error` 会继续抛出）。它也响应拒绝，例如打开的熔断器，对页面片段来说这通常正是你想要的。它取代 SmallRye 的 `@Fallback(fallbackMethod = …)`（[对比](quarkus.md#smallrye)）。属性：[回退](../policies/fallback.md)。

### 组合与顺序 :id=feature-combining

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

无论注解的顺序如何，策略都按固定顺序嵌套：Fallback → Retry → CircuitBreaker → RateLimiter → AdaptiveLimit → Timeout → Bulkhead → 方法。因此每次尝试都经过熔断器（它记录每一次失败的尝试），并有自己的超时。`@PolicyOrder` 把列出的层移到其中最外层的位置：`{TIMEOUT, RETRY}` 为所有尝试和暂停合起来设一个期限。当同一组策略在多个 bean 中重复时，用[组合注解](bundles.md)给它起个名字。每个实例的设置仍然来自 `application.properties`（[配置](quarkus-configuration.md#configuration)）。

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

对于无法加注解的代码（第三方客户端、lambda），注入扩展的 `ResilienceRegistry`，在构造器中构建一次 `Pipeline`：它是不可变且线程安全的。这个 registry 就是带注解 bean 使用的那个，带有应用的配置、监听器、指标，以及测试中的 `ManualClock`（[测试](quarkus-testing.md#testing)）。`execute` 声明调用的受检异常，pipeline 的 id 为它的实例命名。参见 [Pipeline API](pipeline.md)。

### 把拒绝转换成 HTTP 状态码 :id=feature-rejections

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

没有映射器时，每个拒绝都是 500。资源类之外的 `@ServerExceptionMapper` 方法对所有资源生效，且最具体的类型胜出：`RateLimitExceededException` 得到带 `Retry-After` 的 429，其他 `CallRejectedException`（打开的熔断器、满的舱壁或自适应限制）得到 503。`CallTimeoutException` 不是拒绝（调用已经执行）：把它映射为 504。拒绝是预先分配的，没有堆栈跟踪，所以抛出它们代价很小，也没什么可记录的。失败的 `Uni` 经过同样的映射器（[响应式 bean](quarkus-beans.md#reactive)）。
