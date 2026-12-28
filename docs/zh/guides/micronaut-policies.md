# Micronaut: 逐个策略

每个策略都放在一个真实的 Micronaut Bean 上，可调的值写在配置里。

下面每个策略都放在一个 bean 上，写法与 Micronaut 应用一致：用 `-Ar4c.inject=micronaut` 编译的注解类（[注解类](micronaut-beans.md#classes)），或者实现类标记了 `@ResilientBean` 的注解接口（[注解接口](micronaut-beans.md#interfaces)）。实例在 `application.yml` 的 `resilience4cata.instances.<id>` 下调整（[配置](micronaut-configuration.md#configuration)），每个实例都会出现在指标、健康指示器和 `/resilience4cata` 端点中（[管理](micronaut-observability.md#management)）。完整的属性列表见各策略的页面。示例中的 `RemoteApi` 代表你的 HTTP 客户端。每一节先单独展示该策略（有 YAML 时附上 YAML），再展示它与常用策略的组合。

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

**组合使用。**通过 Micronaut 的 HTTP 客户端查询库存，连接可能断开，也可能卡住。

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

`HttpClientResponseException` 是 `HttpClientException` 的子类，而 `abortOn` 优先于 `retryOn`：404 这样的错误响应不会重复，被拒绝或被重置的连接则会重试。超时位于重试之内，所以每次尝试都有自己的一秒；`CallTimeoutException` 不是 `HttpClientException`，因此把它列入 `retryOn`，卡住的尝试才会再试。要重试某些状态码（例如 503），请使用[分类器](classifiers.md)。

从默认值开始：[重试](../policies/retry.md#simple-to-complete)。逐步搭建：[组合策略](combining.md#retry)。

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

**组合使用。**仓库服务时不时宕机：前面有重试，熔断器打开时还有一个备用结果。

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

熔断器位于重试之内，所以记录每一次尝试：服务宕机时，第二次调用的两次尝试是第三和第四次失败，熔断器随即打开。此后 fallback 直接返回 "unknown"，不调用服务。它只接收 `CallNotPermittedException`，所以熔断器关闭时，失败仍会到达调用方。

从默认值开始：[熔断器](../policies/circuit-breaker.md#simple-to-complete)。逐步搭建：[组合策略](combining.md#circuit-breaker)。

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

**组合使用。**推送服务商时不时失败，配额为每秒三次调用。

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

限流器位于重试之内，所以每次尝试（包括重试）都要拿一个许可：一次需要两次尝试的调用用掉了三个许可中的两个。超出配额的调用立即以 `RateLimitExceededException` 失败，`abortOn` 让重试不会在等待后再试。经过 controller 时它会变成 429（[见下文](#feature-rejections)）。

从默认值开始：[限流器](../policies/rate-limiter.md#simple-to-complete)。逐步搭建：[组合策略](combining.md#rate-limiter)。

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

**组合使用。**存储服务同时有舱壁和熔断器，两者共用一个名字。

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

熔断器位于舱壁之外，从不记录 `BulkheadFullException`：占满两个名额的突发流量是你自己的负载，不会让它打开，而存储服务的失败会。共用一个 `name` 后，两个策略都在 `resilience4cata.instances.exports` 下调整。

从默认值开始：[舱壁隔离](../policies/bulkhead.md#simple-to-complete)。逐步搭建：[组合策略](combining.md#bulkhead)。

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

**组合使用。**搜索建议：服务饱和时，空列表比错误更好。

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

超过当前上限的调用立即得到 fallback 的空列表，不会到达服务，正在进行的调用照常继续。上限之内的超时告诉它服务何时过载。Fallback 只接收 `AdaptiveLimitFullException`，其他失败不归它处理。

从默认值开始：[自适应限流](../policies/adaptive-limit.md#simple-to-complete)。逐步搭建：[组合策略](combining.md#adaptive-limit)。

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

**组合使用。**天气服务：最多尝试两次，每次都有上限，总时长由编译器检查。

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

超时位于重试之内，所以每次尝试都有自己的一秒，默认的 `retryOn`（`Exception`）会重试 `CallTimeoutException`：卡住的服务会耗掉两次被截断的尝试，然后调用方收到 `CallTimeoutException`。`@TimeBudget` 在类编译时累加最坏情况，创建 bean 时再用 YAML 中的值检查一次（[时间预算](../policies/README.md#time-budget)）。

从默认值开始：[超时](../policies/timeout.md#simple-to-complete)。逐步搭建：[组合策略](combining.md#timeout)。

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

**组合使用。**从副本读取票价，前面有熔断器。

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

熔断器位于对冲之内，所以每次尝试（包括对冲的那次）都要经过它。熔断器打开期间不会调用任何副本，由 fallback 给出结果。

从默认值开始：[对冲请求](../policies/hedge.md#simple-to-complete)。逐步搭建：[组合策略](combining.md#hedge)。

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

**组合使用。**资料服务有时慢、有时宕机，每种情况给出不同的结果。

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

重载按异常类型选择：`CallTimeoutException` 得到一个精简的结果，`CallNotPermittedException` 表示服务已暂停。其他失败（例如 I/O 错误）没有重载接收，所以会到达调用方。

从默认值开始：[降级](../policies/fallback.md#simple-to-complete)。逐步搭建：[组合策略](combining.md#fallback)。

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

### 按请求设置截止时间 :id=feature-deadlines

*从 1.4.0 起。*

在请求到达处打开的[截止时间](deadlines.md)会传到该请求调用的每个带注解的 bean，所以嵌套调用只得到调用方剩下的时间。截止时间属于打开它的线程，而 Micronaut 在与服务器过滤器不同的线程上运行带 `@ExecuteOn(TaskExecutors.BLOCKING)` 的 action：在过滤器里打开的截止时间到不了它。改为用 around advice 在 action 外面打开。注解：

<!-- snippet: micronaut-request-deadline-annotation -->
```java
@Around
@Retention(RUNTIME)
@Target({TYPE, METHOD})
public @interface RequestDeadline {
}
```

它的拦截器从当前请求中读取客户端用来说明自己愿意等多久的请求头：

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

控制器带上它：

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

在截止时间之内，`@Timeout` 最多等待剩余的时间，`@Retry` 在其延迟之后已无剩余时间时不再开始尝试（它以 `r4c.retry.gave.up` 上的 `reason=deadline` 放弃），而开始时已没有剩余时间的调用会以 `DeadlineExceededException` 失败，不会到达方法。异步重试在 action 返回之后才开始的尝试仍保留截止时间。时间从 action 开始时算起，而不是从请求到达时算起。`DeadlineExceededException` 是一种 `CallRejectedException`，[上面](#feature-rejections)的处理器会回答 503；一个更近的处理器回答 504：

<!-- snippet: micronaut-request-deadline-status -->
```java
@Singleton // a subclass of CallRejectedException: closer than its 503 handler
ExceptionHandler<DeadlineExceededException, HttpResponse<?>> outOfTime() {
    return (request, e) -> HttpResponse.status(HttpStatus.GATEWAY_TIMEOUT).body(e.getMessage());
}
```

同样的代码在 [Micronaut 4](micronaut.md#micronaut-4) 上运行。**响应式 action 不适用：**返回 `Mono` 或 `Flux` 的 action 在被订阅时才运行它的策略，那时拦截器已经返回，而且这些策略还不读取截止时间（[截止时间](deadlines.md#small-print)）。
