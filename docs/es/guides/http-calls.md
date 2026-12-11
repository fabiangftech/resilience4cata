# Retry y circuit breaker para una llamada HTTP

Una receta completa para el caso más común: una dependencia HTTP que se reintenta cuando tiene problemas, se corta cuando está caída y nunca se reintenta cuando la propia petición está mal.

Las piezas vienen de [Retry](../policies/retry.md), [Circuit breaker](../policies/circuit-breaker.md) y [Timeout](../policies/timeout.md); esta página las junta y explica cada decisión. Cada snippet se compila y se ejecuta contra un servidor HTTP real en los tests del proyecto.

## La interfaz :id=interface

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

- **Dos tipos de excepción para dos tipos de falla.** Un 5xx o un 429 significa que el servicio tiene problemas: vale la pena otro intento, y es una falla para el breaker. Un 4xx significa que la petición está mal: otro intento recibe la misma respuesta, y el servicio está bien. Convertir los códigos de estado en excepciones en el cliente es lo que permite a las anotaciones distinguirlos.
- **`@Retry`**: tres intentos, con una espera aleatoria de menos de 200 ms y luego de menos de 400 ms entre ellos (backoff exponencial con full jitter, los valores por defecto), y nunca más de 3 s en total (`maxDuration`). `retryOn` conserva su valor por defecto, `Exception`, que cubre los errores de conexión, `ServerError` y los timeouts; `abortOn = ClientError.class` gana sobre él.
- **`@CircuitBreaker`** con un `name`, para que todos los métodos y todos los wrappers que llaman al mismo servicio compartan un breaker. `ignoreOn = ClientError.class`: un 4xx no cuenta ni como falla ni como éxito, así que quien manda peticiones malas no puede abrirlo.
- **`@Timeout("1s")`** se aplica a cada intento, porque el timeout está dentro del retry. Un intento lento se interrumpe, el breaker lo cuenta como falla y se reintenta.

## La implementación :id=implementation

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

El cliente solo traduce estados a excepciones; no sabe nada de reintentos. Cualquier cliente funciona igual: el `RestClient` de Spring, un cliente OpenAPI generado, OkHttp.

## Conectarlo :id=wiring

<!-- snippet: http-calls-wiring -->
```java
static InventoryClient connect(URI base, ResilienceRegistry registry) {
    HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build();
    return Resilient.of(InventoryClient.class, new HttpInventoryClient(http, base), registry);
}
```

Crea el `ResilienceRegistry` una vez por aplicación y compártelo: guarda el estado del breaker. Con [Spring Boot](spring.md), [Micronaut](micronaut.md) o [Quarkus](quarkus.md) la integración lo hace por ti. Dale al cliente HTTP su propio timeout de conexión; `@Timeout` acota el intento entero, incluido el tiempo de leer la respuesta.

## Qué pasa :id=what-happens

| El servicio responde | Lo que ve quien llama |
|---|---|
| 503, 503 y luego 200 | el valor, tras dos reintentos |
| 404 | `ClientError` al instante: una petición, y el breaker no registra nada |
| 500 hasta que el breaker se abre | `CallNotPermittedException` cuando el breaker está abierto; el retry se detiene en vez de volver a llamar al servicio |
| nada durante un segundo | el intento se interrumpe y se reintenta; cuando se acaban los intentos o el presupuesto de 3 s, `CallTimeoutException` |

Añade `@Fallback` si quien llama debe recibir un valor por defecto en vez de una excepción ([Fallback](../policies/fallback.md)).

## Con Feign :id=feign

Un cliente Feign también es una interfaz, y el proxy que construye Feign es una implementación como cualquier otra:
pon las políticas en la interfaz de Feign y envuelve el proxy.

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

- **Feign ya convierte los códigos de estado en excepciones**: `FeignClientException` ante una respuesta 4xx, `FeignServerException` ante una 5xx, y `RetryableException` ante un error de E/S o un timeout de lectura. La interfaz no necesita tipos de excepción propios; `abortOn` e `ignoreOn` dejan las respuestas 4xx fuera del retry y del breaker, como arriba.
- **`Retryer.NEVER_RETRY`**: el retryer por defecto de Feign repite una petición fallida dentro de cada intento, así que los números de `@Retry` dejarían de ser los reales.
- **El timeout de lectura de Feign (1 s) está por debajo de `@Timeout` (2 s)**: una respuesta lenta termina como `RetryableException`, se reintenta, y tras el último intento responde el fallback.
- **El fallback es un método default** de la interfaz de Feign; la clase generada lo llama sobre el proxy de Feign, que lo ejecuta como cualquier método default.

Las integraciones con frameworks envuelven estos clientes por ti: [clientes de servicio HTTP de Spring](spring-beans.md#http-service-clients), [Spring Cloud OpenFeign](spring-beans.md#openfeign), [clientes declarativos de Micronaut](micronaut-beans.md#declarative-clients) y [clientes REST de Quarkus](quarkus-beans.md#rest-client).

### AsyncFeign :id=feign-async

Un método que devuelve un `CompletableFuture` ejecuta las políticas de forma asíncrona. Construye el cliente con `AsyncFeign`:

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

Un future fallido se juzga por su causa, así que `abortOn`, `ignoreOn` y el fallback ven las excepciones de Feign como arriba ([Métodos asíncronos](async.md)).

### El wrapper de Reactor de Feign :id=feign-reactor

Con `feign-reactive-wrappers`, los métodos devuelven un `Mono`:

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

- **`ReactorDecoder`** lee el tipo del valor del `Mono`; el decodificador por defecto de Feign no.
- **El fallback es una clase handler.** El proxy de `ReactorFeign` rechaza un método default que no devuelve un tipo reactivo, así que un fallback hermano fallaría al ejecutarse.
- **Cada intento vuelve a llamar al método** para obtener un `Mono` nuevo, que envía una petición nueva ([Project Reactor](reactor.md)).

### Imágenes nativas :id=feign-native

Feign implementa la interfaz con un proxy dinámico del JDK, que una imagen nativa solo permite para interfaces
registradas en tiempo de build, y lee sus métodos por reflexión. Registra cada interfaz cliente en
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

Con el cliente por defecto de Feign, `HttpURLConnection`, construye además la imagen con `--enable-http` (y
`--enable-https` para HTTPS). Sin eso cada petición falla con una `IOException`, y el fallback oculta la causa. La
CI del proyecto ejecuta clientes `Feign` y `AsyncFeign` envueltos con `Resilient.of` en una imagen nativa.

## Con Retrofit :id=retrofit

Un servicio de Retrofit es una interfaz, y `retrofit.create(...)` devuelve una implementación de ella: pon las
políticas en la interfaz de Retrofit y envuelve ese objeto, como con Feign. Devuelve un `CompletableFuture<T>`, que
Retrofit soporta sin adapter: la petición corre dentro de la llamada, así que las políticas ven su resultado.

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

Retrofit falla con una sola `HttpException` para cualquier status, así que un [clasificador](classifiers.md) separa
un 5xx o un 429, que vale la pena reintentar, de un 4xx:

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

- **`IGNORE` para un 4xx**: el retry se detiene y quien llama recibe la `HttpException`; el breaker no la cuenta.
- **El read timeout de OkHttp (1 s) está por debajo de `@Timeout` (2 s)**: una respuesta lenta termina como una
  `IOException`, se reintenta, y después del último intento responde el fallback.
- **No `Call<T>`**: un método que devuelve el `Call` de Retrofit solo construye la petición; esta corre después,
  cuando llamas a `execute()` o `enqueue(...)`, fuera de las políticas. Nada falla mientras corre el método, así que
  nada se reintenta. Lo mismo vale para un call adapter que devuelve un tipo perezoso, como los de RxJava.

## Con Vert.x :id=vertx

El `Future` de Vert.x no es un `CompletionStage`: un método que lo devuelve les da a las políticas un valor, no un
resultado que esperar, así que nada se reintenta. Declara el método con `CompletionStage<T>` y convierte con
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

- **El timeout propio de la petición**: cancelar el stage, como hace `@Timeout` cuando se dispara, no detiene una
  petición de Vert.x. Dale a la petición un timeout por debajo de `@Timeout`, para que una respuesta lenta haga fallar
  el intento y se reintente.
- **Threads**: el primer intento corre en el thread de quien llama, el event loop si la llamada viene de un handler;
  solo manda la petición y retorna. Los intentos siguientes empiezan en un thread virtual, y el stage puede
  completarse en cualquier thread. Para seguir en el event loop, vuelve a convertir con el contexto:

<!-- snippet: http-calls-vertx-event-loop -->
```java
Context context = vertx.getOrCreateContext();
Future<Integer> answer = Future.fromCompletionStage(stock.stock("abc"), context);
answer.onSuccess(units -> {
    // back on the event loop, whichever thread completed the stage
});
```

Para llevar el MDC u otros thread-locals a esos intentos, registra un [propagador de contexto](async.md#context).

## Reintenta solo lo que es seguro repetir :id=idempotency

Un retry vuelve a mandar la misma petición. Eso es seguro con `GET`, `PUT` y `DELETE`, que dan el mismo resultado al repetirse, y no con un `POST` que crea un pedido o cobra una tarjeta: un timeout no te dice si el primer intento llegó. Para esos, o no pongas `@Retry`, o manda una clave de idempotencia que el servicio use para descartar duplicados. El breaker y el timeout son seguros en cualquier petición.

## Elegir los números :id=numbers

- **Intentos y esperas**: dos o tres intentos suelen bastar; más solo añaden carga a un servicio que ya tiene problemas. Deja `maxDuration` por debajo del timeout de quien llama.
- **Timeout**: un poco por encima de la respuesta más lenta normal del servicio (su percentil 99), no de su media.
- **Breaker**: los valores por defecto juzgan una ventana de 100 llamadas y abren con un 50 % de fallas. Para un servicio al que llamas unas pocas veces por minuto, baja `windowSize` y `minimumCalls`, o usa una ventana por tiempo, o el breaker nunca se abrirá.
- Cámbialos por entorno sin tocar el código: `instances.inventory.circuitBreaker.minimumCalls=20` en un archivo properties, o la variable de entorno equivalente ([Configuración](configuration.md)).
