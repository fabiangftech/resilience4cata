# Micronaut: 逐个策略

每个策略都放在一个真实的 Micronaut Bean 上，可调的值写在配置里。

## 每个功能的 Micronaut 用法 :id=features

下面每个策略都放在一个 bean 上，写法与 Micronaut 应用一致：用 `-Ar4c.inject=micronaut` 编译的注解类（[注解类](micronaut-beans.md#classes)），或者实现类标记了 `@ResilientBean` 的注解接口（[注解接口](micronaut-beans.md#interfaces)）。实例在 `application.yml` 的 `resilience4cata.instances.<id>` 下调整（[配置](micronaut-configuration.md#configuration)），每个实例都会出现在指标、健康指示器和 `/resilience4cata` 端点中（[管理](micronaut-observability.md#management)）。完整的属性列表见各策略的页面。示例中的 `RemoteApi` 代表你的 HTTP 客户端。

### Retry :id=feature-retry

把 `@Retry` 放在发起远程调用的 bean 方法上。在注解类中，对 `this` 的调用也会重试（下面的 `products`），这一点与 Micronaut 自带的 `@Retryable` 不同。给策略一个 `name`，就能在 `resilience4cata.instances.<name>` 下调整它：除非注解设置了 `locked`，这些键优先于注解中的值。每次重试都计入 `r4c.retry.retries`（[Retry](../policies/retry.md)）。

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

不要在注解类的同一个方法上再加 `@Transactional`：Micronaut 的事务会包住所有尝试，因此启动会以 [`R4C-MN-005`](../errors.md#r4c-mn-005) 失败。把事务移到被重试方法所调用的 bean 上，或者把重试声明在接口上（[注解类](micronaut-beans.md#classes)）。

### Circuit breaker :id=feature-circuit-breaker

断路器按名称共享，因此调用同一依赖的方法和 bean 应使用同一个 `name`。这里它声明在接口上，实现类是一个 `@ResilientBean`：注入 `PaymentGateway`，得到的 bean 就是生成的包装器。断路器打开期间，调用会立即以 `CallNotPermittedException` 失败，不会到达提供方（[Circuit breaker](../policies/circuit-breaker.md)）。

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

`GET /resilience4cata/payments` 显示断路器的状态，`POST /resilience4cata/payments` 发送 `{"circuitBreaker": "force-open"}` 或 `{"circuitBreaker": "reset"}` 可以手动打开或关闭它。健康指示器会列出它，并在它打开时保持 UP，除非 `payments` 出现在 `resilience4cata.micronaut.health.down-when-open` 中；gauge `r4c.circuitbreaker.state` 和计数器 `r4c.circuitbreaker.transitions` 会跟踪它（[管理](micronaut-observability.md#management)）。

### Rate limiter :id=feature-rate-limiter

单例 bean 上的限流器是整个应用实例共用的一份配额：调用该 bean 的每个请求、控制器和任务共享它的许可。超出配额的调用会立即以 `RateLimitExceededException` 失败，[处理器](#feature-rejections)会把它转换为 `429 Too Many Requests`；设置 `maxWait` 则让调用方改为等待下一个许可（[Rate limiter](../policies/rate-limiter.md)）。拒绝计入 `r4c.calls.rejected`，标签为 `kind=ratelimiter`。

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

配额按 JVM 计算：服务有三个副本时，提供方看到的调用速率最多是三倍。在每个环境的 `application-<环境>.yml` 中把 `permits` 除以副本数（`resilience4cata.instances.geocoding.rate-limiter.permits`）。

### Bulkhead :id=feature-bulkhead

舱壁限制同时进入一个慢依赖的请求数，使它无法占满 Micronaut 阻塞执行器的所有线程。它是调用方线程上的信号量，没有自己的线程池。舱壁满时立即以 `BulkheadFullException` 拒绝（配合[下面的处理器](#feature-rejections)返回 503），或最多等待 `maxWait`（[Bulkhead](../policies/bulkhead.md)）。gauge `r4c.bulkhead.concurrent.calls` 和 `r4c.bulkhead.max.concurrent` 显示它离满还有多远。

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

当你不知道一个依赖能承受多少并发调用时，`@AdaptiveLimit` 会根据调用的延迟找到上限，并立即以 `AdaptiveLimitFullException` 拒绝超出的调用。请同时配一个 `@Timeout`：限制内部的超时会告诉它依赖已经过载（[Adaptive limit](../policies/adaptive-limit.md)）。在异步方法上，未完成的 future 会一直占用槽位直到完成，因此限制统计的是进行中的调用，而不是线程。gauge `r4c.adaptivelimit.limit` 显示当前的上限。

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

Micronaut 的声明式 `@Client` 接口本身也可以带策略（[声明式 HTTP 客户端](micronaut-beans.md#declarative-clients)）。

### Timeout :id=feature-timeout

同步的 `@Timeout` 在调用耗时过长时中断调用线程。在控制器中，这个线程必须来自阻塞执行器，而绝不能是 Netty 的事件循环：给控制器加上 `@ExecuteOn(TaskExecutors.BLOCKING)`（[见下文](#feature-rejections)）。异步方法则是 future 以 `CallTimeoutException` 失败，方法返回的 future 被取消。如果你的 HTTP 客户端有自己的读取超时，把它设得比 `@Timeout` 短（[Timeout](../policies/timeout.md)）。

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

超时没有 `name`：它的实例 id 是 `<类型>#<方法>(<参数类型>)`，在 YAML 键中要写在双引号内（[配置](micronaut-configuration.md#configuration)）。

### Hedge :id=feature-hedge

`@Hedge` 需要异步方法和幂等的调用：第一次尝试在 `delay` 之后仍无结果时，它会发起第二次，并采用最先成功的结果。控制器可以原样返回 `CompletableFuture`，因此没有线程在等待任何一次尝试。对冲次数受预算限制（端点的快照中可以看到），并计入 `r4c.hedge.hedged` 和 `r4c.hedge.won`（[Hedge](../policies/hedge.md)）。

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

在注解类中，回退方法在 bean 自身上运行，因此可以使用 bean 注入的协作对象，这里是一份本地的畅销商品列表。它看到的是最终结果：重试放弃后的最后一次失败，或一次拒绝。对应当保持为错误的失败（例如错误的请求）使用 `skipOn`（[Fallback](../policies/fallback.md)）。处理器类（`@Fallback(SomeHandler.class)`）由它的无参构造器创建，而不是由 Micronaut 创建，因此不会被注入任何东西。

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

### 组合与排序 :id=feature-combining

在一个方法上叠加注解。书写顺序无关紧要：策略按[默认顺序](../policies/README.md#default-order)嵌套，因此每次重试尝试都会经过断路器并拥有自己的超时，舱壁只在方法运行期间占用槽位。`@PolicyOrder` 可以为单个方法改变顺序：使用 `{TIMEOUT, RETRY}` 时，一个截止时间覆盖所有尝试和暂停（[改变顺序](../policies/README.md#changing-the-order)）。回退始终位于最外层。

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

两个方法共享 `carrier` 断路器，因此任何一个方法的失败都会让它对两者都打开。

### Pipeline :id=feature-pipeline

对于无法注解的调用（供应商的 final 类、lambda、运行时才选定的策略），注入 `ResilienceRegistry`，并在 bean 的构造器中构建一次 `Pipeline`。它的 id 就是实例 id：它像注解策略一样接受 `resilience4cata.instances.<id>` 键，并以该 id 出现在端点和指标中（[Pipeline API](pipeline.md)）。它的实例在 Micronaut 创建该 bean 之后才存在，因此在单例延迟创建时，它的键要到那时才会被检查（[配置](micronaut-configuration.md#configuration)）。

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

### 拒绝映射为 HTTP 状态 :id=feature-rejections

从运行在阻塞执行器上的控制器调用受保护的 bean，因为重试暂停、舱壁等待和同步超时都会阻塞线程：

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

然后用 `ExceptionHandler` bean 为整个应用一次性映射这些异常。四种拒绝共享超类 `CallRejectedException`，而 Micronaut 会选择类型与异常最接近的处理器，因此 `RateLimitExceededException` 的处理器优先于通用处理器。异常消息会指明实例。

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

控制器自己的 `@Error(exception = ...)` 方法也能做同样的事，但只作用于该控制器。在第一个事件之前就失败的服务器发送事件流，无论处理器如何都会得到 500（[响应式 bean](micronaut-beans.md#reactive)）。在测试中，`ManualClock` bean（[测试](micronaut-testing.md#testing)）无需休眠即可驱动重试暂停、限流周期、超时和对冲。
