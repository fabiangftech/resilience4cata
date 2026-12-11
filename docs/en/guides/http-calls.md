# Retry and circuit breaker for an HTTP call

A complete recipe for the most common case: one HTTP dependency, retried when it struggles, cut off when it is down, and never retried when the request itself is wrong.

The pieces come from [Retry](../policies/retry.md), [Circuit breaker](../policies/circuit-breaker.md) and [Timeout](../policies/timeout.md); this page puts them together and explains each choice. Every snippet is compiled and run against a real HTTP server in the project's tests.

## The interface :id=interface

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

- **Two exception types for two kinds of failure.** A 5xx or a 429 means the service is struggling: worth another attempt, and a failure for the breaker. A 4xx means the request is wrong: another attempt gets the same answer, and the service is fine. Turning status codes into exceptions in the client is what lets the annotations tell them apart.
- **`@Retry`**: three attempts, with a random wait below 200 ms and then below 400 ms between them (exponential backoff with full jitter, the defaults), and never longer than 3 s in total (`maxDuration`). `retryOn` keeps its default, `Exception`, which covers connection errors, `ServerError` and timeouts; `abortOn = ClientError.class` wins over it.
- **`@CircuitBreaker`** with a `name`, so every method and every wrapper that calls the same service shares one breaker. `ignoreOn = ClientError.class`: a 4xx counts neither as a failure nor as a success, so callers sending bad requests cannot open it.
- **`@Timeout("1s")`** applies to each attempt, because the timeout sits inside the retry. A slow attempt is interrupted, counted as a failure by the breaker, and retried.

## The implementation :id=implementation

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

The client only maps statuses to exceptions; it knows nothing about retries. Any client works the same way: Spring's `RestClient`, a generated OpenAPI client, OkHttp.

## Wiring it :id=wiring

<!-- snippet: http-calls-wiring -->
```java
static InventoryClient connect(URI base, ResilienceRegistry registry) {
    HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build();
    return Resilient.of(InventoryClient.class, new HttpInventoryClient(http, base), registry);
}
```

Build the `ResilienceRegistry` once per application and share it: it holds the breaker's state. With [Spring Boot](spring.md), [Micronaut](micronaut.md) or [Quarkus](quarkus.md) the integration does this for you. Give the HTTP client its own connect timeout; `@Timeout` bounds the whole attempt, including the time to read the answer.

## What happens :id=what-happens

| The service answers | What the caller sees |
|---|---|
| 503, 503, then 200 | the value, after two retries |
| 404 | `ClientError` at once: one request, nothing recorded by the breaker |
| 500 until the breaker opens | `CallNotPermittedException` once the breaker is open; the retry stops instead of calling the service again |
| nothing for a second | the attempt is interrupted and retried; when the attempts or the 3 s budget run out, `CallTimeoutException` |

Add `@Fallback` if the caller should get a default instead of an exception ([Fallback](../policies/fallback.md)).

## With Feign :id=feign

A Feign client is an interface too, and the proxy Feign builds is an implementation like any other: put the
policies on the Feign interface and wrap the proxy.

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

- **Feign already turns statuses into exceptions**: `FeignClientException` for a 4xx answer, `FeignServerException` for a 5xx, and `RetryableException` for an I/O error or a read timeout. The interface needs no exception types of its own; `abortOn` and `ignoreOn` keep 4xx answers out of the retry and the breaker, as above.
- **`Retryer.NEVER_RETRY`**: Feign's default retryer repeats a failed request inside each attempt, so `@Retry`'s numbers would no longer be the real ones.
- **Feign's read timeout (1 s) is below `@Timeout` (2 s)**: a slow answer ends as a `RetryableException`, is retried, and after the last attempt the fallback answers.
- **The fallback is a default method** of the Feign interface; the generated class calls it on Feign's proxy, which runs it like any default method.

The framework integrations wrap these clients for you: [Spring's HTTP service clients](spring-beans.md#http-service-clients), [Spring Cloud OpenFeign](spring-beans.md#openfeign), [Micronaut's declarative clients](micronaut-beans.md#declarative-clients) and [Quarkus REST clients](quarkus-beans.md#rest-client).

### AsyncFeign :id=feign-async

A method that returns a `CompletableFuture` runs the policies asynchronously. Build the client with `AsyncFeign`:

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

A failed future is judged by its cause, so `abortOn`, `ignoreOn` and the fallback see Feign's exceptions as above ([Async methods](async.md)).

### Feign's Reactor wrapper :id=feign-reactor

With `feign-reactive-wrappers`, the methods return a `Mono`:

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

- **`ReactorDecoder`** reads the `Mono`'s value type; Feign's default decoder does not.
- **The fallback is a handler class.** `ReactorFeign`'s proxy rejects a default method that does not return a reactive type, so a sibling fallback would fail when it runs.
- **Each attempt calls the method again** for a new `Mono`, which sends a new request ([Project Reactor](reactor.md)).

### Native images :id=feign-native

Feign implements the interface with a JDK dynamic proxy, which a native image allows only for interfaces registered
at build time, and reads its methods by reflection. Register each client interface in
`src/main/resources/META-INF/native-image/<group>/<artifact>/reachability-metadata.json`:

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

With Feign's default client, `HttpURLConnection`, also build the image with `--enable-http` (and `--enable-https`
for HTTPS). Without it every request fails with an `IOException`, and the fallback hides the cause. The project's
CI runs `Feign` and `AsyncFeign` clients wrapped with `Resilient.of` in a native image.

## With Retrofit :id=retrofit

A Retrofit service is an interface, and `retrofit.create(...)` returns an implementation of it: put the policies on
the Retrofit interface and wrap that object, as with Feign. Return a `CompletableFuture<T>`, which Retrofit supports
without an adapter: the request runs inside the call, so the policies see its outcome.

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

Retrofit fails with one `HttpException` for every status, so a [classifier](classifiers.md) tells a 5xx or a 429,
worth a retry, from a 4xx:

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

- **`IGNORE` for a 4xx**: the retry stops and the caller gets the `HttpException`; the breaker does not count it.
- **OkHttp's read timeout (1 s) is below `@Timeout` (2 s)**: a slow answer ends as an `IOException`, is retried, and
  after the last attempt the fallback answers.
- **Not `Call<T>`**: a method that returns Retrofit's `Call` only builds the request; it runs later, when you call
  `execute()` or `enqueue(...)`, outside the policies. Nothing fails while the method runs, so nothing is retried.
  The same holds for a call adapter that returns a lazy type such as RxJava's.

## With Vert.x :id=vertx

Vert.x's `Future` is not a `CompletionStage`: a method that returns it gives the policies a value, not an outcome
to wait for, so nothing is retried. Declare the method with `CompletionStage<T>` and convert with
`toCompletionStage()`:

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

- **The request's own timeout**: cancelling the stage, as `@Timeout` does when it fires, does not stop a Vert.x
  request. Give the request a timeout below `@Timeout`, so a slow answer fails the attempt and is retried.
- **Threads**: the first attempt runs on the caller's thread, the event loop if the call comes from a handler; it
  only sends the request and returns. Later attempts start on a virtual thread, and the stage may complete on any
  thread. To continue on the event loop, convert back with the context:

<!-- snippet: http-calls-vertx-event-loop -->
```java
Context context = vertx.getOrCreateContext();
Future<Integer> answer = Future.fromCompletionStage(stock.stock("abc"), context);
answer.onSuccess(units -> {
    // back on the event loop, whichever thread completed the stage
});
```

To carry MDC or other thread-locals into those attempts, register a [context propagator](async.md#context).

## Only retry what is safe to repeat :id=idempotency

A retry sends the same request again. That is safe for `GET`, `PUT` and `DELETE`, which give the same result when repeated, and not for a `POST` that creates an order or charges a card: a timeout does not tell you whether the first attempt went through. For those, either do not add `@Retry`, or send an idempotency key the service uses to drop duplicates. The breaker and the timeout are safe on any request.

## Choosing the numbers :id=numbers

- **Attempts and delays**: two or three attempts are usually enough; more only add load to a service that is already struggling. Keep `maxDuration` below the caller's own timeout.
- **Timeout**: a little above the service's normal slowest answer (its 99th percentile), not its average.
- **Breaker**: the defaults judge a window of 100 calls and open at 50% failures. For a service you call a few times a minute, lower `windowSize` and `minimumCalls`, or use a time window, or the breaker will never open.
- Change them per environment without touching the code: `instances.inventory.circuitBreaker.minimumCalls=20` in a properties file, or the matching environment variable ([Configuration](configuration.md)).
