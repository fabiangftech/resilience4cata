# 为 HTTP 调用添加重试和熔断器

针对最常见情况的完整方案：一个 HTTP 依赖，在它吃力时重试，在它宕机时切断，而在请求本身有错时绝不重试。

各部分来自[重试](../policies/retry.md)、[熔断器](../policies/circuit-breaker.md)和[超时](../policies/timeout.md)；本页把它们组合在一起，并解释每个选择。每个代码片段都在项目的测试中针对真实的 HTTP 服务器编译并运行。

## 接口 :id=interface

<!-- snippet: http-calls-interface -->
```java
import dev.resilience4cata.annotation.CircuitBreaker;
import dev.resilience4cata.annotation.Retry;
import dev.resilience4cata.annotation.Timeout;
import java.io.IOException;

public interface InventoryClient {

    @Retry(maxAttempts = 3, delay = "200ms", maxDuration = "3s", abortOn = ClientError.class)
    @CircuitBreaker(name = "inventory", ignoreOn = ClientError.class)
    @Timeout("1s")
    int stock(String sku) throws IOException, InterruptedException;

    /** A 4xx answer: the request is wrong, so a retry cannot help, and the service is not failing. */
    final class ClientError extends IOException {
        private static final long serialVersionUID = 1L;

        public ClientError(int status) {
            super("HTTP " + status);
        }
    }

    /** A 5xx or 429 answer: the service is struggling. Worth a retry, and a failure for the breaker. */
    final class ServerError extends IOException {
        private static final long serialVersionUID = 1L;

        public ServerError(int status) {
            super("HTTP " + status);
        }
    }
}
```

- **两种异常类型对应两类失败。** 5xx 或 429 表示服务正在吃力：值得再尝试一次，对熔断器来说是失败。4xx 表示请求有错：再次尝试得到的是同样的回答，而服务本身没有问题。在客户端中把状态码转换为异常，正是注解能够区分它们的原因。
- **`@Retry`**：三次尝试，两次尝试之间分别随机等待少于 200 ms 和少于 400 ms（带完全抖动的指数退避，即默认值），总时长绝不超过 3 s（`maxDuration`）。`retryOn` 保持默认值 `Exception`，它覆盖连接错误、`ServerError` 和超时；`abortOn = ClientError.class` 优先于它。
- **`@CircuitBreaker`** 带有 `name`，因此调用同一服务的每个方法和每个包装器共享一个熔断器。`ignoreOn = ClientError.class`：4xx 既不算失败也不算成功，因此发送错误请求的调用方无法使熔断器打开。
- **`@Timeout("1s")`** 作用于每一次尝试，因为超时位于重试之内。缓慢的尝试会被中断，被熔断器计为失败，并被重试。

## 实现 :id=implementation

<!-- snippet: http-calls-implementation -->
```java
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

public final class HttpInventoryClient implements InventoryClient {
    private final HttpClient http;
    private final URI base;

    public HttpInventoryClient(HttpClient http, URI base) {
        this.http = http;
        this.base = base;
    }

    @Override
    public int stock(String sku) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(base.resolve("/stock/" + sku)).GET().build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        int status = response.statusCode();
        if (status >= 500 || status == 429) {
            throw new ServerError(status);
        }
        if (status >= 400) {
            throw new ClientError(status);
        }
        return Integer.parseInt(response.body().trim());
    }
}
```

客户端只负责把状态映射为异常；它对重试一无所知。任何客户端都以相同方式工作：Spring 的 `RestClient`、生成的 OpenAPI 客户端、OkHttp。

## 装配 :id=wiring

<!-- snippet: http-calls-wiring -->
```java
static InventoryClient connect(URI base, ResilienceRegistry registry) {
    HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build();
    return Resilient.of(InventoryClient.class, new HttpInventoryClient(http, base), registry);
}
```

每个应用只构建一次 `ResilienceRegistry` 并共享它：它保存熔断器的状态。使用 [Spring Boot](spring.md)、[Micronaut](micronaut.md) 或 [Quarkus](quarkus.md) 时，集成会替你完成这件事。为 HTTP 客户端设置它自己的连接超时；`@Timeout` 限制的是整次尝试，包括读取回答的时间。

## 会发生什么 :id=what-happens

| 服务的回答 | 调用方看到的结果 |
|---|---|
| 503、503，然后 200 | 两次重试后得到值 |
| 404 | 立即得到 `ClientError`：只有一个请求，熔断器不记录任何内容 |
| 一直 500，直到熔断器打开 | 熔断器打开后得到 `CallNotPermittedException`；重试停止，而不是再次调用服务 |
| 一秒内没有回答 | 尝试被中断并重试；当尝试次数或 3 s 预算用尽时，得到 `CallTimeoutException` |

如果调用方应该得到默认值而不是异常，请添加 `@Fallback`（[降级](../policies/fallback.md)）。

## 使用 Feign :id=feign

Feign 客户端也是一个接口，Feign 构建的代理和其他实现没有区别：把策略放在 Feign 接口上，然后包装这个代理。

<!-- snippet: http-calls-feign-interface -->
```java
import dev.resilience4cata.annotation.CircuitBreaker;
import dev.resilience4cata.annotation.Fallback;
import dev.resilience4cata.annotation.Retry;
import dev.resilience4cata.annotation.Timeout;
import feign.FeignException.FeignClientException;
import feign.Param;
import feign.RequestLine;
import feign.RetryableException;

public interface PriceApi {

    @RequestLine("GET /prices/{sku}")
    @Retry(maxAttempts = 3, delay = "200ms", abortOn = FeignClientException.class)
    @CircuitBreaker(name = "prices", ignoreOn = FeignClientException.class)
    @Timeout("2s")
    @Fallback(method = "unknown")
    String price(@Param("sku") String sku);

    /** No answer, even after the retries: Feign reports I/O errors and read timeouts as RetryableException. */
    default String unknown(String sku, RetryableException unreachable) {
        return "unknown";
    }
}
```

<!-- snippet: http-calls-feign-wiring -->
```java
static PriceApi connect(String url, ResilienceRegistry registry) {
    PriceApi feign = Feign.builder()
            .retryer(Retryer.NEVER_RETRY) // @Retry retries; Feign's own retryer would repeat inside each attempt
            .options(new Request.Options(1, TimeUnit.SECONDS, 1, TimeUnit.SECONDS, true)) // below @Timeout
            .target(PriceApi.class, url);
    return Resilient.of(PriceApi.class, feign, registry);
}
```

- **Feign 已经把状态码转换成异常**：4xx 响应为 `FeignClientException`，5xx 为 `FeignServerException`，I/O 错误或读取超时为 `RetryableException`。接口不需要自己的异常类型；和上文一样，`abortOn` 和 `ignoreOn` 让 4xx 响应不进入重试和熔断器。
- **`Retryer.NEVER_RETRY`**：Feign 默认的 retryer 会在每次尝试内部重复失败的请求，这样 `@Retry` 的数字就不再是实际的次数。
- **Feign 的读取超时（1 s）低于 `@Timeout`（2 s）**：慢响应会以 `RetryableException` 结束并被重试，最后一次尝试之后由回退方法给出结果。
- **回退方法是 Feign 接口的 default 方法**；生成的类在 Feign 的代理上调用它，代理会像执行其他 default 方法一样执行它。

各框架集成会替你包装这些客户端：[Spring 的 HTTP 服务客户端](spring-beans.md#http-service-clients)、[Spring Cloud OpenFeign](spring-beans.md#openfeign)、[Micronaut 的声明式客户端](micronaut-beans.md#declarative-clients) 和 [Quarkus 的 REST 客户端](quarkus-beans.md#rest-client)。

### AsyncFeign :id=feign-async

返回 `CompletableFuture` 的方法会异步运行策略。用 `AsyncFeign` 构建客户端：

<!-- snippet: http-calls-feign-async-interface -->
```java
import dev.resilience4cata.annotation.CircuitBreaker;
import dev.resilience4cata.annotation.Fallback;
import dev.resilience4cata.annotation.Retry;
import dev.resilience4cata.annotation.Timeout;
import feign.FeignException.FeignClientException;
import feign.Param;
import feign.RequestLine;
import feign.RetryableException;
import java.util.concurrent.CompletableFuture;

public interface AsyncPriceApi {

    @RequestLine("GET /prices/{sku}")
    @Retry(maxAttempts = 3, delay = "200ms", abortOn = FeignClientException.class)
    @CircuitBreaker(name = "async-prices", ignoreOn = FeignClientException.class)
    @Timeout("2s")
    @Fallback(method = "unknown")
    CompletableFuture<String> price(@Param("sku") String sku);

    default String unknown(String sku, RetryableException unreachable) {
        return "unknown";
    }
}
```

<!-- snippet: http-calls-feign-async-wiring -->
```java
static AsyncPriceApi connect(String url, ResilienceRegistry registry) {
    AsyncPriceApi feign = AsyncFeign.<Object>builder()
            .retryer(Retryer.NEVER_RETRY)
            .options(new Request.Options(1, TimeUnit.SECONDS, 1, TimeUnit.SECONDS, true))
            .target(AsyncPriceApi.class, url);
    return Resilient.of(AsyncPriceApi.class, feign, registry);
}
```

失败的 future 按其原因判断，因此 `abortOn`、`ignoreOn` 和回退方法看到的仍是上文所述的 Feign 异常（[异步方法](async.md)）。

### Feign 的 Reactor 包装器 :id=feign-reactor

使用 `feign-reactive-wrappers` 时，方法返回 `Mono`：

<!-- snippet: http-calls-feign-reactor-interface -->
```java
import dev.resilience4cata.FallbackContext;
import dev.resilience4cata.FallbackHandler;
import dev.resilience4cata.annotation.CircuitBreaker;
import dev.resilience4cata.annotation.Fallback;
import dev.resilience4cata.annotation.Retry;
import dev.resilience4cata.annotation.Timeout;
import feign.FeignException.FeignClientException;
import feign.Param;
import feign.RequestLine;
import feign.RetryableException;
import reactor.core.publisher.Mono;

public interface ReactorPriceApi {

    @RequestLine("GET /prices/{sku}")
    @Retry(maxAttempts = 3, delay = "200ms", abortOn = FeignClientException.class)
    @CircuitBreaker(name = "reactor-prices", ignoreOn = FeignClientException.class)
    @Timeout("2s")
    @Fallback(value = Unknown.class, applyOn = RetryableException.class) // ReactorFeign rejects a String default method
    Mono<String> price(@Param("sku") String sku);

    final class Unknown implements FallbackHandler<String> {
        @Override
        public String apply(FallbackContext context) {
            return "unknown";
        }
    }
}
```

<!-- snippet: http-calls-feign-reactor-wiring -->
```java
static ReactorPriceApi connect(String url, ResilienceRegistry registry) {
    ReactorPriceApi feign = ReactorFeign.builder()
            .decoder(new ReactorDecoder(new StringDecoder())) // reads the Mono's value type
            .retryer(Retryer.NEVER_RETRY)
            .options(new Request.Options(1, TimeUnit.SECONDS, 1, TimeUnit.SECONDS, true))
            .target(ReactorPriceApi.class, url);
    return Resilient.of(ReactorPriceApi.class, feign, registry);
}
```

- **`ReactorDecoder`** 读取 `Mono` 的值类型；Feign 的默认解码器做不到。
- **回退方法是一个处理器类。** `ReactorFeign` 的代理会拒绝不返回响应式类型的 default 方法，所以同级回退方法在运行时会失败。
- **每次尝试都会再次调用该方法**以获得新的 `Mono`，从而发送新的请求（[Project Reactor](reactor.md)）。

### 原生镜像 :id=feign-native

Feign 用 JDK 动态代理实现接口，而原生镜像只允许为构建时注册过的接口创建代理；Feign 还通过反射读取接口的方法。请在 `src/main/resources/META-INF/native-image/<group>/<artifact>/reachability-metadata.json` 中注册每个客户端接口：

```json
{
  "reflection": [
    {
      "type": {
        "proxy": ["com.example.PriceApi"]
      }
    },
    {
      "type": "com.example.PriceApi",
      "allPublicMethods": true
    }
  ]
}
```

使用 Feign 的默认客户端 `HttpURLConnection` 时，构建镜像还需要 `--enable-http`（HTTPS 需要 `--enable-https`）。否则每个请求都会以 `IOException` 失败，而回退方法会掩盖原因。项目的 CI 在原生镜像中运行用 `Resilient.of` 包装的 `Feign` 和 `AsyncFeign` 客户端。

## 使用 Retrofit :id=retrofit

Retrofit 服务是一个接口，`retrofit.create(...)` 返回它的一个实现：把策略放在 Retrofit 接口上并包装这个对象，就像使用 Feign 时一样。返回 `CompletableFuture<T>`，Retrofit 无需 adapter 即可支持它：请求在调用内部运行，因此策略能看到它的结果。

<!-- snippet: http-calls-retrofit-interface -->
```java
import dev.resilience4cata.annotation.CircuitBreaker;
import dev.resilience4cata.annotation.Fallback;
import dev.resilience4cata.annotation.Retry;
import dev.resilience4cata.annotation.Timeout;
import java.io.IOException;
import java.util.concurrent.CompletableFuture;
import retrofit2.http.GET;
import retrofit2.http.Path;

public interface QuoteApi {

    @GET("quotes/{sku}")
    @Retry(maxAttempts = 3, delay = "200ms", classifier = HttpStatus.class)
    @CircuitBreaker(name = "quotes", classifier = HttpStatus.class)
    @Timeout("2s")
    @Fallback(method = "unknown")
    CompletableFuture<String> quote(@Path("sku") String sku);

    /** No answer, even after the retries: OkHttp reports I/O errors and read timeouts as IOException. */
    default String unknown(String sku, IOException unreachable) {
        return "unknown";
    }
}
```

Retrofit 对所有状态码都以同一个 `HttpException` 失败，因此用一个[分类器](classifiers.md)区分值得重试的 5xx 或 429 与 4xx：

<!-- snippet: http-calls-retrofit-classifier -->
```java
import dev.resilience4cata.Classifier;
import org.jspecify.annotations.Nullable;
import retrofit2.HttpException;

/** Retrofit fails with one HttpException for every status: a 5xx or 429 is worth a retry, a 4xx is not. */
public final class HttpStatus implements Classifier<Object> {

    @Override
    public Outcome classify(@Nullable Object result, @Nullable Throwable failure) {
        if (failure instanceof HttpException http) {
            return http.code() >= 500 || http.code() == 429 ? Outcome.FAILURE : Outcome.IGNORE;
        }
        return failure == null ? Outcome.SUCCESS : Outcome.FAILURE;   // an IOException, or a timeout
    }
}
```

<!-- snippet: http-calls-retrofit-wiring -->
```java
static QuoteApi connect(String url, ResilienceRegistry registry) {
    Retrofit retrofit = new Retrofit.Builder()
            .baseUrl(url)
            .client(new OkHttpClient.Builder().readTimeout(1, TimeUnit.SECONDS).build()) // below @Timeout
            .addConverterFactory(ScalarsConverterFactory.create())
            .build();
    return Resilient.of(QuoteApi.class, retrofit.create(QuoteApi.class), registry);
}
```

- **4xx 返回 `IGNORE`**：重试停止，调用方收到 `HttpException`；熔断器不计入它。
- **OkHttp 的读取超时（1 s）低于 `@Timeout`（2 s）**：慢响应以 `IOException` 结束并被重试，最后一次尝试之后由降级方法应答。
- **不要用 `Call<T>`**：返回 Retrofit `Call` 的方法只构建请求；请求在之后你调用 `execute()` 或 `enqueue(...)` 时才运行，位于策略之外。方法运行时没有任何失败，因此不会重试。返回惰性类型（例如 RxJava 的类型）的 call adapter 也是如此。

## 使用 Vert.x :id=vertx

Vert.x 的 `Future` 不是 `CompletionStage`：返回它的方法交给策略的是一个值，而不是一个可以等待的结果，因此不会重试。请把方法声明为 `CompletionStage<T>`，并用 `toCompletionStage()` 转换：

<!-- snippet: http-calls-vertx-interface -->
```java
import dev.resilience4cata.annotation.CircuitBreaker;
import dev.resilience4cata.annotation.Retry;
import dev.resilience4cata.annotation.Timeout;
import dev.resilience4cata.examples.docs.httpcalls.InventoryClient.ClientError;
import java.util.concurrent.CompletionStage;

public interface StockApi {

    @Retry(maxAttempts = 3, delay = "200ms", abortOn = ClientError.class)
    @CircuitBreaker(name = "stock", ignoreOn = ClientError.class)
    @Timeout("2s")
    CompletionStage<Integer> stock(String sku);
}
```

<!-- snippet: http-calls-vertx-implementation -->
```java
import dev.resilience4cata.examples.docs.httpcalls.InventoryClient.ClientError;
import dev.resilience4cata.examples.docs.httpcalls.InventoryClient.ServerError;
import io.vertx.core.Future;
import io.vertx.ext.web.client.WebClient;
import java.util.concurrent.CompletionStage;

public final class VertxStockApi implements StockApi {
    private final WebClient web;

    public VertxStockApi(WebClient web) {
        this.web = web;
    }

    @Override
    public CompletionStage<Integer> stock(String sku) {
        return web.get("/stock/" + sku)
                .timeout(1_000)   // below @Timeout: cancelling the stage does not stop a Vert.x request
                .send()
                .compose(response -> {
                    int status = response.statusCode();
                    if (status >= 500 || status == 429) {
                        return Future.<Integer>failedFuture(new ServerError(status));
                    }
                    if (status >= 400) {
                        return Future.<Integer>failedFuture(new ClientError(status));
                    }
                    return Future.succeededFuture(Integer.parseInt(response.bodyAsString().trim()));
                })
                .toCompletionStage();
    }
}
```

<!-- snippet: http-calls-vertx-wiring -->
```java
StockApi stock = Resilient.of(StockApi.class, new VertxStockApi(web), registry);
```

- **请求自身的超时**：取消 stage（`@Timeout` 触发时就会这样做）不会停止 Vert.x 请求。请给请求设置一个低于 `@Timeout` 的超时，这样慢响应会让尝试失败并被重试。
- **线程**：第一次尝试在调用方线程上运行，如果调用来自 handler，就是 event loop；它只发送请求并返回。之后的尝试在虚拟线程上开始，stage 可能在任何线程上完成。要在 event loop 上继续，请带上 context 转换回来：

<!-- snippet: http-calls-vertx-event-loop -->
```java
Context context = vertx.getOrCreateContext();
Future<Integer> answer = Future.fromCompletionStage(stock.stock("abc"), context);
answer.onSuccess(units -> {
    // back on the event loop, whichever thread completed the stage
});
```

要把 MDC 或其他 thread-local 带到这些尝试中，请注册一个[上下文传播器](async.md#context)。

## 只重试可以安全重复的操作 :id=idempotency

重试会再次发送同一个请求。对于 `GET`、`PUT` 和 `DELETE` 这是安全的，它们重复执行会得到相同的结果；但对于创建订单或扣款的 `POST` 则不安全：超时并不能告诉你第一次尝试是否已经成功。对于这类请求，要么不添加 `@Retry`，要么发送一个幂等键，供服务丢弃重复请求。熔断器和超时对任何请求都是安全的。

## 选择数值 :id=numbers

- **尝试次数和延迟**：通常两到三次尝试就足够了；更多的尝试只会给已经吃力的服务增加负载。让 `maxDuration` 小于调用方自己的超时。
- **超时**：略高于服务正常情况下最慢的回答（其第 99 百分位），而不是其平均值。
- **熔断器**：默认值根据 100 次调用的窗口进行判断，在失败率达到 50% 时打开。对于每分钟只调用几次的服务，请降低 `windowSize` 和 `minimumCalls`，或使用时间窗口，否则熔断器永远不会打开。
- 无需修改代码即可按环境更改它们：在 properties 文件中设置 `instances.inventory.circuitBreaker.minimumCalls=20`，或设置对应的环境变量（[配置](configuration.md)）。
