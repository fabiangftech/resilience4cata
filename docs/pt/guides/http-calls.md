# Retry e circuit breaker para uma chamada HTTP

Uma receita completa para o caso mais comum: uma dependência HTTP, retentada quando está com dificuldades, cortada quando está fora do ar, e nunca retentada quando a própria requisição está errada.

As peças vêm de [Retry](../policies/retry.md), [Circuit breaker](../policies/circuit-breaker.md) e [Timeout](../policies/timeout.md); esta página as junta e explica cada escolha. Cada snippet é compilado e executado contra um servidor HTTP real nos testes do projeto.

## A interface :id=interface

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

- **Dois tipos de exceção para dois tipos de falha.** Um 5xx ou um 429 significa que o serviço está com dificuldades: vale outra tentativa, e é uma falha para o breaker. Um 4xx significa que a requisição está errada: outra tentativa recebe a mesma resposta, e o serviço está bem. Transformar códigos de status em exceções no cliente é o que permite que as anotações os diferenciem.
- **`@Retry`**: três tentativas, com uma espera aleatória abaixo de 200 ms e depois abaixo de 400 ms entre elas (backoff exponencial com full jitter, os padrões), e nunca mais de 3 s no total (`maxDuration`). `retryOn` mantém seu padrão, `Exception`, que cobre erros de conexão, `ServerError` e timeouts; `abortOn = ClientError.class` vence sobre ele.
- **`@CircuitBreaker`** com um `name`, de modo que todo método e todo wrapper que chama o mesmo serviço compartilham um breaker. `ignoreOn = ClientError.class`: um 4xx não conta nem como falha nem como sucesso, então quem envia requisições ruins não consegue abri-lo.
- **`@Timeout("1s")`** se aplica a cada tentativa, porque o timeout fica dentro do retry. Uma tentativa lenta é interrompida, contada como falha pelo breaker, e retentada.

## A implementação :id=implementation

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

O cliente apenas mapeia status para exceções; ele não sabe nada sobre retries. Qualquer cliente funciona da mesma forma: o `RestClient` do Spring, um cliente OpenAPI gerado, OkHttp.

## Conectando tudo :id=wiring

<!-- snippet: http-calls-wiring -->
```java
static InventoryClient connect(URI base, ResilienceRegistry registry) {
    HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build();
    return Resilient.of(InventoryClient.class, new HttpInventoryClient(http, base), registry);
}
```

Construa o `ResilienceRegistry` uma vez por aplicação e compartilhe-o: ele guarda o estado do breaker. Com [Spring Boot](spring.md), [Micronaut](micronaut.md) ou [Quarkus](quarkus.md) a integração faz isso por você. Dê ao cliente HTTP seu próprio connect timeout; `@Timeout` limita a tentativa inteira, incluindo o tempo para ler a resposta.

## O que acontece :id=what-happens

| O serviço responde | O que quem chama vê |
|---|---|
| 503, 503, depois 200 | o valor, após dois retries |
| 404 | `ClientError` imediatamente: uma requisição, nada registrado pelo breaker |
| 500 até o breaker abrir | `CallNotPermittedException` quando o breaker estiver aberto; o retry para em vez de chamar o serviço de novo |
| nada durante um segundo | a tentativa é interrompida e retentada; quando as tentativas ou o orçamento de 3 s acabam, `CallTimeoutException` |

Adicione `@Fallback` se quem chama deve receber um valor padrão em vez de uma exceção ([Fallback](../policies/fallback.md)).

## Com Feign :id=feign

Um cliente Feign também é uma interface, e o proxy que o Feign constrói é uma implementação como qualquer outra:
coloque as políticas na interface do Feign e envolva o proxy.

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

- **O Feign já transforma os códigos de status em exceções**: `FeignClientException` para uma resposta 4xx, `FeignServerException` para uma 5xx, e `RetryableException` para um erro de E/S ou um timeout de leitura. A interface não precisa de tipos de exceção próprios; `abortOn` e `ignoreOn` deixam as respostas 4xx fora do retry e do breaker, como acima.
- **`Retryer.NEVER_RETRY`**: o retryer padrão do Feign repete uma requisição que falhou dentro de cada tentativa, então os números do `@Retry` deixariam de ser os reais.
- **O timeout de leitura do Feign (1 s) fica abaixo do `@Timeout` (2 s)**: uma resposta lenta termina como `RetryableException`, é repetida, e depois da última tentativa o fallback responde.
- **O fallback é um método default** da interface do Feign; a classe gerada o chama no proxy do Feign, que o executa como qualquer método default.

As integrações com frameworks envolvem esses clientes por você: [clientes de serviço HTTP do Spring](spring-beans.md#http-service-clients), [Spring Cloud OpenFeign](spring-beans.md#openfeign), [clientes declarativos do Micronaut](micronaut-beans.md#declarative-clients) e [clientes REST do Quarkus](quarkus-beans.md#rest-client).

### AsyncFeign :id=feign-async

Um método que retorna um `CompletableFuture` executa as políticas de forma assíncrona. Construa o cliente com `AsyncFeign`:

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

Um future que falhou é julgado pela sua causa, então `abortOn`, `ignoreOn` e o fallback veem as exceções do Feign como acima ([Métodos assíncronos](async.md)).

### O wrapper de Reactor do Feign :id=feign-reactor

Com `feign-reactive-wrappers`, os métodos retornam um `Mono`:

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

- **`ReactorDecoder`** lê o tipo do valor do `Mono`; o decodificador padrão do Feign não.
- **O fallback é uma classe handler.** O proxy do `ReactorFeign` rejeita um método default que não retorna um tipo reativo, então um fallback irmão falharia ao ser executado.
- **Cada tentativa chama o método de novo** para obter um `Mono` novo, que envia uma requisição nova ([Project Reactor](reactor.md)).

### Imagens nativas :id=feign-native

O Feign implementa a interface com um proxy dinâmico do JDK, que uma imagem nativa só permite para interfaces
registradas em tempo de build, e lê os seus métodos por reflexão. Registre cada interface cliente em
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

Com o cliente padrão do Feign, `HttpURLConnection`, construa também a imagem com `--enable-http` (e
`--enable-https` para HTTPS). Sem isso cada requisição falha com uma `IOException`, e o fallback esconde a causa. A
CI do projeto executa clientes `Feign` e `AsyncFeign` envolvidos com `Resilient.of` numa imagem nativa.

## Com Retrofit :id=retrofit

Um serviço do Retrofit é uma interface, e `retrofit.create(...)` retorna uma implementação dela: coloque as policies
na interface do Retrofit e envolva esse objeto, como com o Feign. Retorne um `CompletableFuture<T>`, que o Retrofit
suporta sem adapter: a requisição roda dentro da chamada, então as policies veem o seu resultado.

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

O Retrofit falha com uma única `HttpException` para qualquer status, então um [classificador](classifiers.md) separa
um 5xx ou um 429, que vale a pena tentar de novo, de um 4xx:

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

- **`IGNORE` para um 4xx**: o retry para e quem chama recebe a `HttpException`; o breaker não a conta.
- **O read timeout do OkHttp (1 s) fica abaixo do `@Timeout` (2 s)**: uma resposta lenta termina como uma
  `IOException`, é tentada de novo, e depois da última tentativa o fallback responde.
- **Não `Call<T>`**: um método que retorna o `Call` do Retrofit só constrói a requisição; ela roda depois, quando
  você chama `execute()` ou `enqueue(...)`, fora das policies. Nada falha enquanto o método roda, então nada é
  tentado de novo. O mesmo vale para um call adapter que retorna um tipo preguiçoso, como os do RxJava.

## Com Vert.x :id=vertx

O `Future` do Vert.x não é um `CompletionStage`: um método que o retorna dá às policies um valor, não um resultado a
esperar, então nada é tentado de novo. Declare o método com `CompletionStage<T>` e converta com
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

- **O timeout da própria requisição**: cancelar o stage, como faz o `@Timeout` quando dispara, não para uma
  requisição do Vert.x. Dê à requisição um timeout abaixo do `@Timeout`, para que uma resposta lenta faça a tentativa
  falhar e seja tentada de novo.
- **Threads**: a primeira tentativa roda na thread de quem chama, o event loop se a chamada vem de um handler; ela só
  envia a requisição e retorna. As tentativas seguintes começam numa virtual thread, e o stage pode se completar em
  qualquer thread. Para continuar no event loop, converta de volta com o contexto:

<!-- snippet: http-calls-vertx-event-loop -->
```java
Context context = vertx.getOrCreateContext();
Future<Integer> answer = Future.fromCompletionStage(stock.stock("abc"), context);
answer.onSuccess(units -> {
    // back on the event loop, whichever thread completed the stage
});
```

Para levar o MDC ou outros thread-locals a essas tentativas, registre um [propagador de contexto](async.md#context).

## Retente apenas o que é seguro repetir :id=idempotency

Um retry envia a mesma requisição de novo. Isso é seguro para `GET`, `PUT` e `DELETE`, que dão o mesmo resultado quando repetidos, e não para um `POST` que cria um pedido ou cobra um cartão: um timeout não diz se a primeira tentativa foi concluída. Para esses, não adicione `@Retry`, ou envie uma chave de idempotência que o serviço use para descartar duplicatas. O breaker e o timeout são seguros em qualquer requisição.

## Escolhendo os números :id=numbers

- **Tentativas e atrasos**: duas ou três tentativas costumam bastar; mais só adicionam carga a um serviço que já está com dificuldades. Mantenha `maxDuration` abaixo do próprio timeout de quem chama.
- **Timeout**: um pouco acima da resposta normal mais lenta do serviço (seu percentil 99), não da média.
- **Breaker**: os padrões avaliam uma janela de 100 chamadas e abrem com 50% de falhas. Para um serviço que você chama algumas vezes por minuto, reduza `windowSize` e `minimumCalls`, ou use uma janela de tempo, ou o breaker nunca vai abrir.
- Mude-os por ambiente sem tocar no código: `instances.inventory.circuitBreaker.minimumCalls=20` em um arquivo de properties, ou a variável de ambiente correspondente ([Configuração](configuration.md)).
