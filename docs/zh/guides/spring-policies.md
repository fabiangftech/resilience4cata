# Spring Boot: 逐个策略

每个策略都放在一个真实的 Spring Boot Bean 上，可调的值写在配置里。

本节的每个策略都放在一个贴近实际的 Spring bean 上：一个[带注解的类](spring-beans.md#classes)，运维需要调整的值写在 `application.yml` 的 `resilience4cata.instances.<name>` 下。那里的键优先于注解中的值（除非注解写了 `locked = true`），因此注解保存合理的默认值，YAML 保存随环境变化的部分；键、id 和优先级见[配置](spring-configuration.md#configuration)，每个策略的页面列出了它的全部属性。本节的所有代码都在该模块的测试中运行，运行在同一个 Spring MVC 应用里，使用文中所示的 YAML。每一节中，策略都从注解开始，然后是它的 YAML，最后与通常搭配使用的策略组合在一起。

### 重试 :id=feature-retry

只重试下次可能成功的失败。使用 Spring 的 `RestClient` 或 `RestTemplate` 时，这指的是 `ResourceAccessException`（I/O 错误）或 `HttpServerErrorException`（5xx），而不是 `HttpClientErrorException`（4xx），后者只会再次失败；并且只重试可以安全重复的操作。带注解类中被重试的方法不能是 `@Transactional`：所有尝试会共用一个事务，因此启动会以 [`R4C-SPR-004`](../errors.md#r4c-spr-004) 失败（解决办法见[带注解的类](spring-beans.md#classes)）。使用 Micrometer 时，重试次数计入 `r4c.retry.retries`，放弃的调用计入 `r4c.retry.gave.up`，两者都带 `name` 标签（全部属性见[重试](../policies/retry.md)）。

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

**组合使用。** 某承运商的追踪接口有时会卡住，而不是失败。

<!-- snippet: spring-feature-retry-combined -->
```java
@Retry(name = "tracking", maxAttempts = 3, delay = "200ms",
        retryOn = {ResourceAccessException.class, HttpServerErrorException.class, CallTimeoutException.class})
@Timeout("1s")   // per attempt: a hung attempt is cut and the next one starts
public String track(String parcelId) {
    return carrier.track(parcelId);
}
```

超时位于重试之内，所以每次尝试都有自己的一秒：卡住的尝试被中断，以 `CallTimeoutException` 失败，而它在 `retryOn` 中，于是开始下一次尝试。4xx 仍然不会重试。

从默认值开始：[重试](../policies/retry.md#simple-to-complete)。逐步搭建：[组合策略](combining.md#timeout)。

### 熔断器 :id=feature-circuit-breaker

给熔断器起一个 `name`：它的配置就有了一个简短的 YAML 键，actuator 也用这个 id 显示它（`GET /actuator/resilience4cata/inventory` 返回它的状态和比率）。熔断器打开期间，调用会立即以 `CallNotPermittedException` 失败，不会到达客户端：把它映射为 503（见[下文](#feature-rejections)），或者加一个降级。健康检查指示器会列出它，但它打开时仍保持 UP，除非你在 `resilience4cata.spring.health.down-when-open` 中列出它（[actuator](spring-observability.md#actuator)）。默认值（100 次调用的窗口，并且要满 100 次才开始计算比率）适合流量大的端点；流量较小时，调低 `window-size` 和 `minimum-calls`（[熔断器](../policies/circuit-breaker.md)）。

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

**组合使用。** 某仓库 API 偶尔断开连接，有时还会宕机几分钟。

<!-- snippet: spring-feature-circuit-breaker-combined -->
```java
@Retry(name = "warehouse", maxAttempts = 2, delay = "100ms", retryOn = ResourceAccessException.class)
@CircuitBreaker(name = "warehouse")   // inside the retry: it records every attempt
public int available(String sku) {
    return warehouse.available(sku);
}
```

<!-- snippet: spring-feature-circuit-breaker-combined-yaml -->
```yaml
resilience4cata:
  instances:
    warehouse:               # one name: the retry and the breaker keys sit together
      retry.max-attempts: 2
      circuit-breaker:
        window-size: 10
        minimum-calls: 4
        wait-in-open: 20s
```

熔断器位于重试之内，所以记录每一次尝试。按 YAML 中的 `minimum-calls: 4`，两次各尝试两次的失败调用就会让它打开。下一次调用立即以 `CallNotPermittedException` 失败，重试从不重试这个异常，也不会到达客户端。两个策略都叫 `warehouse`，所以它们的键位于同一个条目下。

从默认值开始：[熔断器](../policies/circuit-breaker.md#simple-to-complete)。逐步搭建：[组合策略](combining.md#circuit-breaker)。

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

**组合使用。** 某 CRM 每秒只允许几次调用（`resilience4cata.instances.crm` 下的 `rate-limiter.permits`），偶尔返回 503。

<!-- snippet: spring-feature-rate-limiter-combined -->
```java
@Retry(name = "crm", maxAttempts = 2, delay = "100ms", retryOn = HttpServerErrorException.class)
@RateLimiter(name = "crm")   // inside the retry: every attempt takes a permit
public String contact(String id) {
    return crm.contact(id);
}
```

限流器位于重试之内，所以每次尝试都占用一个许可：503 之后重试的调用用掉两个。超过配额的调用以 `RateLimitExceededException` 失败，它不在 `retryOn` 中，所以不会重试；在 controller 后面，[`ResilienceErrors`](#feature-rejections) 会把它转换为 429。

从默认值开始：[限流器](../policies/rate-limiter.md#simple-to-complete)。逐步搭建：[组合策略](combining.md#rate-limiter)。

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

**组合使用。** 生成大文件的导出：最多同时两个，且每个不超过十秒。

<!-- snippet: spring-feature-bulkhead-combined -->
```java
@Bulkhead(name = "exports", maxConcurrent = 2)
@Timeout("10s")                      // outside the bulkhead: a slot is held only while the export runs
@Fallback(method = "exportLater")
public String export(String id) {
    return exports.export(id);
}

protected String exportLater(String id, BulkheadFullException full) {
    return "export " + id + " queued";   // only when both slots are taken
}
```

超时位于舱壁之外（默认顺序），所以名额只在导出运行时占用。两个正在运行时的第三个导出得到 fallback，它只接收 `BulkheadFullException`：超时仍以 `CallTimeoutException` 到达调用方。

从默认值开始：[舱壁隔离](../policies/bulkhead.md#simple-to-complete)。逐步搭建：[组合策略](combining.md#bulkhead)。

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

**组合使用。** 在共享索引上的商品搜索，返回空页面比返回错误更好。

<!-- snippet: spring-feature-adaptive-limit-combined -->
```java
@AdaptiveLimit(name = "product-search")
@Timeout("500ms")                    // inside the limit: a timeout is a drop that lowers it
@Fallback(method = "emptyPage")
public List<String> search(String query) {
    return index.search(query);
}

protected List<String> emptyPage(String query, AdaptiveLimitFullException overloaded) {
    return List.of();                // an empty page instead of a 503
}
```

超时位于限流之内，所以慢于 500 ms 的搜索计为丢弃，并降低上限（`dropOn` 默认包含 `CallTimeoutException`）。超过当前上限的搜索立即被拒绝，fallback 返回空页面，而不是 [`ResilienceErrors`](#feature-rejections) 的 503。

从默认值开始：[自适应限流](../policies/adaptive-limit.md#simple-to-complete)。逐步搭建：[组合策略](combining.md#adaptive-limit)。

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

**组合使用。** 某税务服务有时会卡住，调用它的请求必须在三秒内返回。

<!-- snippet: spring-feature-timeout-combined -->
```java
@TimeBudget("3s")                    // 2 × 1s + a wait of 200ms = 2.2s: checked when you compile
@Retry(name = "tax", maxAttempts = 2, delay = "200ms",
        retryOn = {ResourceAccessException.class, CallTimeoutException.class})
@Timeout("1s")
public String rate(String region) {
    return taxes.rate(region);
}
```

超时位于重试之内，所以每次尝试都有自己的一秒，卡住的尝试会被重试。`@TimeBudget` 在编译时累加最坏情况，即 2 × 1 s 加上 200 ms 的等待，并在创建 bean 时用 YAML 中的值再检查一次（[时间预算](../policies/README.md#time-budget)）。

从默认值开始：[超时](../policies/timeout.md#simple-to-complete)。逐步搭建：[组合策略](combining.md#timeout)。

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

**组合使用。** 从两个副本读取库存量，每次尝试都有上限，两个都失败时也有结果。

<!-- snippet: spring-feature-hedge-combined -->
```java
@Hedge(name = "stock-levels", delay = "50ms")
@Timeout("300ms")                    // per attempt: the hedge's second attempt gets its own 300 ms
@Fallback(method = "unknownLevel")
public CompletableFuture<Integer> level(String sku) {
    return replicas.level(sku);
}

protected Integer unknownLevel(String sku, Exception failure) {
    return -1;                       // both attempts failed or timed out
}
```

超时位于对冲之内，所以每次尝试都有自己的 300 ms：第二次尝试在第一次之后 50 ms 开始，也在它之后 50 ms 超时。最先返回的尝试胜出；两次都失败或超时时，fallback 返回 `-1`。

从默认值开始：[对冲请求](../policies/hedge.md#simple-to-complete)。逐步搭建：[组合策略](combining.md#hedge)。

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

**组合使用。** 某用户资料服务偶尔断开连接，此时返回访客资料就够了，而 4xx 说明有 bug。

<!-- snippet: spring-feature-fallback-combined -->
```java
@Fallback(method = "guestProfile", skipOn = HttpClientErrorException.class)
@Retry(name = "profiles", maxAttempts = 3, delay = "100ms", retryOn = ResourceAccessException.class)
public String profile(String userId) {
    return profiles.profile(userId);
}

protected String guestProfile(String userId, Exception lastFailure) {
    return "guest profile";          // after the last attempt, with its failure
}
```

Fallback 是最外层，所以在重试放弃后运行，并拿到最后一次失败。4xx 不在 `retryOn` 中，所以不会重试，`skipOn` 让它穿过 fallback 到达调用方。

从默认值开始：[降级](../policies/fallback.md#simple-to-complete)。逐步搭建：[组合策略](combining.md#fallback)。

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

对于无法加注解的代码（第三方 SDK、生成的客户端），注入 `ResilienceRegistry` bean，并在构造器中构建一次 [`Pipeline`](pipeline.md)；它是不可变且线程安全的，所以每次调用都复用它。它的策略就是 registry 的策略：由 `resilience4cata.instances.geocoder.*` 配置，并且和带注解的策略一样出现在端点、指标和健康检查指示器中。启动之后才构建的 pipeline（首次使用时、在 `@Lazy` bean 中）在检查实例键时还不存在：参见[配置](spring-configuration.md#configuration)中的 `verify-instances`。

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

### 按请求设置截止时间 :id=feature-deadlines

*从 1.4.0 起。*

在请求到达处打开的[截止时间](deadlines.md)会传到该请求调用的每个带注解的 bean，所以嵌套调用只得到调用方剩下的时间。Spring MVC 在过滤器链的线程上运行控制器，所以一个 servlet 过滤器就能打开它，这里取自客户端用来说明自己愿意等多久的请求头：

<!-- snippet: spring-request-deadline-filter -->
```java
@Component
public class RequestDeadlineFilter extends OncePerRequestFilter {

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String header = request.getHeader("X-Request-Timeout");   // milliseconds, sent by the caller
        Duration allowed = header != null ? Duration.ofMillis(Long.parseLong(header)) : Duration.ofSeconds(2);
        try {
            Deadline.after(allowed).call(() -> {
                chain.doFilter(request, response);   // the controller, and every protected call it makes
                return null;
            });
        } catch (IOException | ServletException | RuntimeException e) {
            throw e;
        } catch (Exception e) {   // never: with two checked exceptions, call() declares their common type
            throw new ServletException(e);
        }
    }
}
```

`call` 会原样放行受检异常，但 `doFilter` 抛出两种，所以 `call` 声明的是它们的共同父类型 `Exception`：第一个 `catch` 把它们原样重新抛出。在截止时间之内，`@Timeout` 最多等待剩余的时间，`@Retry` 在其延迟之后已无剩余时间时不再开始尝试（它以 `r4c.retry.gave.up` 上的 `reason=deadline` 放弃），而开始时已没有剩余时间的调用会以 `DeadlineExceededException` 失败，不会到达方法。这个异常是一种 `CallRejectedException`，[上面](#feature-rejections)的 advice 会回答 503；一个更具体的处理器会像超时那样回答 504：

<!-- snippet: spring-request-deadline-status -->
```java
@ExceptionHandler(DeadlineExceededException.class)   // more specific than CallRejectedException's 503
ProblemDetail outOfTime(DeadlineExceededException e) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.GATEWAY_TIMEOUT, e.getMessage());
}
```

返回异步 bean 的 `CompletableFuture` 的控制器同样得到截止时间：它的重试在过滤器返回之后、在其他线程上开始的尝试仍然带着它。同一个过滤器在 [Spring Boot 3](spring.md#spring-boot-3) 上也能用。

**Spring WebFlux 不适用。** `WebFilter` 在处理器运行之前就返回了，处理器之后在订阅它的线程上运行，所以它打开的截止时间传不到任何地方；而且 `Mono` 和 `Flux` 方法的策略还不读取截止时间（[截止时间](deadlines.md#small-print)）。在另一个 scheduler 上发起阻塞的带注解调用的 WebFlux 处理器，可以自己在这次调用外面打开截止时间。
