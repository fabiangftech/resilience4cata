# Micronaut: cada política

Cada política sobre um bean realista do Micronaut, com os valores que se ajustam na configuração.

Cada política aparece aqui em um bean do jeito que uma aplicação Micronaut o escreveria: uma classe anotada compilada
com `-Ar4c.inject=micronaut` ([classes anotadas](micronaut-beans.md#classes)), ou uma interface anotada cuja implementação é marcada com
`@ResilientBean` ([interfaces anotadas](micronaut-beans.md#interfaces)). As instâncias são ajustadas no `application.yml` sob
`resilience4cata.instances.<id>` ([configuração](micronaut-configuration.md#configuration)), e cada uma aparece nas métricas, no health indicator
e no endpoint `/resilience4cata` ([gerenciamento](micronaut-observability.md#management)). A lista completa de atributos está na página de cada
política. Nos snippets, `RemoteApi` representa o seu cliente HTTP. Cada seção mostra a política sozinha, com o seu YAML quando tem um, e depois combinada com as políticas que costumam acompanhá-la.

### Retry :id=feature-retry

Coloque `@Retry` no método do bean que faz a chamada remota. Em uma classe anotada, as chamadas em `this` também são
repetidas (`products`, abaixo), ao contrário do `@Retryable` do próprio Micronaut. Dê um `name` à política para
ajustá-la sob `resilience4cata.instances.<name>`: essas chaves vencem os valores da anotação, a menos que ela seja
`locked`. Cada nova tentativa é contada em `r4c.retry.retries` ([Retry](../policies/retry.md)).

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

Não coloque `@Transactional` no mesmo método de uma classe anotada: a transação do Micronaut envolveria todas as
tentativas, então a inicialização falha com [`R4C-MN-005`](../errors.md#r4c-mn-005). Mova a transação para o bean que o
método repetido chama, ou declare o retry em uma interface ([classes anotadas](micronaut-beans.md#classes)).

**Combinada.** Uma consulta de estoque pelo cliente HTTP do Micronaut, que pode perder a conexão ou travar.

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

`HttpClientResponseException` é uma subclasse de `HttpClientException`, e `abortOn` vence `retryOn`: uma resposta de erro como um 404 não é repetida, e uma conexão recusada ou derrubada é. O timeout fica dentro do retry, então cada tentativa tem seu próprio segundo, e `CallTimeoutException`, que não é um `HttpClientException`, está em `retryOn` para que uma tentativa travada seja repetida. Para repetir alguns status, como um 503, use um [classificador](classifiers.md).

A partir dos valores padrão: [Retry](../policies/retry.md#simple-to-complete). Passo a passo: [Combinar políticas](combining.md#retry).

### Circuit breaker :id=feature-circuit-breaker

Um breaker é compartilhado pelo nome, então os métodos e beans que chamam uma mesma dependência devem usar o mesmo
`name`. Aqui ele é declarado em uma interface e a implementação é um `@ResilientBean`: injete `PaymentGateway`, e o bean
que você recebe é o wrapper gerado. Enquanto o breaker está aberto, as chamadas falham na hora com
`CallNotPermittedException`, sem chegar ao provedor ([Circuit breaker](../policies/circuit-breaker.md)).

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

`GET /resilience4cata/payments` mostra o estado do breaker, e `POST /resilience4cata/payments` com
`{"circuitBreaker": "force-open"}` ou `{"circuitBreaker": "reset"}` o abre ou fecha manualmente. O health indicator o
lista e continua UP enquanto ele está aberto, a menos que `payments` esteja em
`resilience4cata.micronaut.health.down-when-open`; o gauge `r4c.circuitbreaker.state` e o contador
`r4c.circuitbreaker.transitions` o acompanham ([gerenciamento](micronaut-observability.md#management)).

**Combinada.** Um serviço de armazém que cai de vez em quando, com um retry na frente e uma resposta para quando o breaker está aberto.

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

O breaker fica dentro do retry, então registra cada tentativa: com o serviço fora, as duas tentativas da segunda chamada são a terceira e a quarta falha, e o breaker abre. A partir daí o fallback responde "unknown" sem chamar o serviço. Ele recebe só `CallNotPermittedException`, então enquanto o breaker está fechado uma falha continua chegando a quem chama.

A partir dos valores padrão: [Circuit breaker](../policies/circuit-breaker.md#simple-to-complete). Passo a passo: [Combinar políticas](combining.md#circuit-breaker).

### Rate limiter :id=feature-rate-limiter

Um rate limiter em um bean singleton é uma única cota para toda a instância da aplicação: cada requisição, controller e
job que chama o bean compartilha as suas permissões. Uma chamada acima da cota falha na hora com
`RateLimitExceededException`, que [um handler](#feature-rejections) transforma em `429 Too Many Requests`; com
`maxWait`, a chamada espera a próxima permissão em vez disso ([Rate limiter](../policies/rate-limiter.md)). As rejeições
são contadas em `r4c.calls.rejected` com `kind=ratelimiter`.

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

A cota é por JVM: com três réplicas do serviço, o provedor vê até o triplo de chamadas. Divida `permits` pelo número de
réplicas no `application-<ambiente>.yml` de cada ambiente (`resilience4cata.instances.geocoding.rate-limiter.permits`).

**Combinada.** Um provedor de notificações push que falha de vez em quando, com uma cota de três chamadas por segundo.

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

O limiter fica dentro do retry, então cada tentativa pega uma permissão, repetições incluídas: uma chamada que precisou de duas tentativas usou duas das três. Uma chamada acima da cota falha na hora com `RateLimitExceededException`, e `abortOn` impede que o retry tente de novo depois da espera. Por um controller ela vira um 429 ([abaixo](#feature-rejections)).

A partir dos valores padrão: [Rate limiter](../policies/rate-limiter.md#simple-to-complete). Passo a passo: [Combinar políticas](combining.md#rate-limiter).

### Bulkhead :id=feature-bulkhead

Um bulkhead limita quantas requisições estão ao mesmo tempo dentro de uma dependência lenta, para que ela não ocupe
todas as threads do executor bloqueante do Micronaut. É um semáforo na thread de quem chama, sem pool de threads
próprio. Um bulkhead cheio rejeita na hora com `BulkheadFullException` (503 com [os handlers abaixo](#feature-rejections)),
ou espera até `maxWait` ([Bulkhead](../policies/bulkhead.md)). Os gauges `r4c.bulkhead.concurrent.calls` e
`r4c.bulkhead.max.concurrent` mostram o quanto ele está perto de encher.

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

**Combinada.** Um serviço de armazenamento atrás de um bulkhead e de um breaker, com um mesmo nome para os dois.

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

O breaker fica fora do bulkhead e nunca registra um `BulkheadFullException`: uma rajada que enche as duas vagas é a sua própria carga e não o abre, e as falhas do armazenamento abrem. Com um mesmo `name`, as duas políticas são ajustadas em `resilience4cata.instances.exports`.

A partir dos valores padrão: [Bulkhead](../policies/bulkhead.md#simple-to-complete). Passo a passo: [Combinar políticas](combining.md#bulkhead).

### Adaptive limit :id=feature-adaptive-limit

Quando você não sabe quantas chamadas simultâneas uma dependência aguenta, `@AdaptiveLimit` encontra o limite a partir
da latência das chamadas e rejeita o excesso na hora com `AdaptiveLimitFullException`. Use um `@Timeout` junto: um
timeout dentro do limite indica que a dependência está sobrecarregada ([Adaptive limit](../policies/adaptive-limit.md)).
Em um método assíncrono, um future pendente ocupa a sua vaga até completar, então o limite conta chamadas em andamento,
não threads. O gauge `r4c.adaptivelimit.limit` mostra onde o limite está.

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

Uma interface `@Client` declarativa do Micronaut pode carregar as políticas ela mesma
([Clientes HTTP declarativos](micronaut-beans.md#declarative-clients)).

**Combinada.** Sugestões de busca, onde uma lista vazia é melhor que um erro quando o serviço está saturado.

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

Uma chamada acima do limite atual recebe na hora a lista vazia do fallback, sem chegar ao serviço, e as chamadas em andamento seguem. O timeout dentro do limite avisa quando o serviço está sobrecarregado. O fallback recebe só `AdaptiveLimitFullException`: as outras falhas não são assunto dele.

A partir dos valores padrão: [Adaptive limit](../policies/adaptive-limit.md#simple-to-complete). Passo a passo: [Combinar políticas](combining.md#adaptive-limit).

### Timeout :id=feature-timeout

Um `@Timeout` síncrono interrompe a thread que chama quando a chamada demora demais. Em um controller essa thread precisa
ser do executor bloqueante, nunca do event loop do Netty: anote o controller com `@ExecuteOn(TaskExecutors.BLOCKING)`
([abaixo](#feature-rejections)). Já em um método assíncrono, o future falha com `CallTimeoutException` e o future que o
método devolveu é cancelado. Se o seu cliente HTTP tem um timeout de leitura próprio, deixe-o abaixo do `@Timeout`
([Timeout](../policies/timeout.md)).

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

Um timeout não tem `name`: o id da instância é `<tipo>#<método>(<tipos dos parâmetros>)`, escrito entre aspas duplas
dentro das chaves YAML ([configuração](micronaut-configuration.md#configuration)).

**Combinada.** Um serviço de clima: no máximo duas tentativas, cada uma limitada, e um total que o compilador confere.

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

O timeout fica dentro do retry, então cada tentativa tem seu próprio segundo, e o `retryOn` padrão (`Exception`) repete um `CallTimeoutException`: um serviço travado custa duas tentativas cortadas, e então quem chama recebe o `CallTimeoutException`. `@TimeBudget` soma o pior caso quando a classe compila, e de novo com os valores do YAML quando o bean é criado ([orçamento de tempo](../policies/README.md#time-budget)).

A partir dos valores padrão: [Timeout](../policies/timeout.md#simple-to-complete). Passo a passo: [Combinar políticas](combining.md#timeout).

### Hedge :id=feature-hedge

`@Hedge` precisa de um método assíncrono e de uma chamada idempotente: quando a primeira tentativa não responde depois
de `delay`, ele inicia uma segunda e fica com o primeiro sucesso. Um controller pode devolver o `CompletableFuture` como
está, então nenhuma thread espera por nenhuma das tentativas. Os hedges são limitados por um orçamento, que o snapshot do
endpoint mostra, e contados em `r4c.hedge.hedged` e `r4c.hedge.won` ([Hedge](../policies/hedge.md)).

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

**Combinada.** Tarifas lidas de réplicas, atrás de um breaker.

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

O breaker fica dentro do hedge, então cada tentativa, a do hedge incluída, passa por ele. Enquanto está aberto, nenhuma réplica é chamada e o fallback responde.

A partir dos valores padrão: [Hedge](../policies/hedge.md#simple-to-complete). Passo a passo: [Combinar políticas](combining.md#hedge).

### Fallback :id=feature-fallback

Em uma classe anotada, o método de fallback roda no próprio bean, então pode usar os colaboradores injetados do bean,
aqui uma lista local dos mais vendidos. Ele vê o resultado final: a última falha quando as tentativas se esgotam, ou uma
rejeição. Use `skipOn` para as falhas que devem continuar sendo erros, como uma requisição inválida
([Fallback](../policies/fallback.md)). Uma classe handler (`@Fallback(SomeHandler.class)`) é criada com o seu construtor
sem argumentos, não pelo Micronaut, então nada é injetado nela.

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

**Combinada.** Um serviço de perfis que às vezes está lento e às vezes fora, com uma resposta diferente para cada caso.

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

As sobrecargas escolhem pelo tipo de exceção: um `CallTimeoutException` recebe uma resposta menor, e um `CallNotPermittedException` diz que o serviço está pausado. Nenhuma sobrecarga recebe outras falhas, como um erro de I/O, então elas chegam a quem chama.

A partir dos valores padrão: [Fallback](../policies/fallback.md#simple-to-complete). Passo a passo: [Combinar políticas](combining.md#fallback).

### Combinando e ordenando :id=feature-combining

Empilhe as anotações em um método. A ordem em que você as escreve não importa: as políticas se aninham na
[ordem padrão](../policies/README.md#default-order), então cada tentativa do retry passa pelo breaker e tem o seu próprio
timeout, e o bulkhead ocupa uma vaga só enquanto o método roda. `@PolicyOrder` muda isso para um método: com
`{TIMEOUT, RETRY}`, um único prazo cobre todas as tentativas e pausas
([mudando a ordem](../policies/README.md#changing-the-order)). O fallback sempre fica por fora.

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

Os dois métodos compartilham o breaker `carrier`, então as falhas de qualquer um deles o abrem para ambos.

### Pipeline :id=feature-pipeline

Para uma chamada que você não pode anotar (uma classe final de um fornecedor, uma lambda, uma política escolhida em tempo
de execução), injete o `ResilienceRegistry` e construa um `Pipeline` uma única vez, no construtor do bean. O id dele é o
id da instância: aceita as chaves `resilience4cata.instances.<id>` como uma política anotada, e aparece com esse id no
endpoint e nas métricas ([API Pipeline](pipeline.md)). As instâncias dele existem quando o Micronaut cria o bean, então
com singletons preguiçosos as suas chaves só são verificadas nesse momento ([configuração](micronaut-configuration.md#configuration)).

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

### Rejeições como status HTTP :id=feature-rejections

Chame os beans protegidos a partir de controllers que rodam no executor bloqueante, porque as pausas do retry, as
esperas do bulkhead e os timeouts síncronos bloqueiam a thread:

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

Depois mapeie as exceções uma única vez, para toda a aplicação, com beans `ExceptionHandler`. As quatro rejeições
compartilham a superclasse `CallRejectedException`, e o Micronaut escolhe o handler cujo tipo é o mais próximo da
exceção, então o handler de `RateLimitExceededException` vence o geral. A mensagem nomeia a instância.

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

Os métodos `@Error(exception = ...)` de um controller fazem o mesmo, só para aquele controller. Um stream de server-sent
events que falha antes do primeiro evento recebe 500, sejam quais forem os handlers ([beans reativos](micronaut-beans.md#reactive)). Nos
testes, o bean `ManualClock` ([testes](micronaut-testing.md#testing)) conduz as pausas do retry, os períodos do rate limiter, os timeouts e
os hedges sem dormir.

### Prazos por requisição :id=feature-deadlines

*A partir da 1.4.0.*

Um [prazo](deadlines.md) aberto onde a requisição chega alcança cada bean anotado que a requisição chama, então uma
chamada aninhada recebe só o tempo que resta a quem chamou. Um prazo pertence à thread que o abre, e o Micronaut roda
uma ação com `@ExecuteOn(TaskExecutors.BLOCKING)` em outra thread que os seus filtros de servidor: um prazo aberto num
filtro não a alcançaria. Abra-o em volta da ação, com um around advice. A anotação:

<!-- snippet: micronaut-request-deadline-annotation -->
```java
@Around
@Retention(RUNTIME)
@Target({TYPE, METHOD})
public @interface RequestDeadline {
}
```

O seu interceptor lê, da requisição atual, o cabeçalho em que o cliente diz quanto vai esperar:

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

E o controller a usa:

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

Dentro do prazo, um `@Timeout` espera no máximo o tempo que resta, um `@Retry` não começa nenhuma tentativa quando não resta tempo depois da sua espera
(desiste com `reason=deadline` em `r4c.retry.gave.up`), e uma chamada que começa sem tempo falha com
`DeadlineExceededException` sem chegar ao método. As tentativas que um retry assíncrono começa depois, quando a ação já
retornou, mantêm o prazo. O tempo conta a partir do início da ação, não da chegada da requisição.
`DeadlineExceededException` é uma `CallRejectedException`, que os handlers [acima](#feature-rejections) respondem com
503; um handler mais próximo responde 504:

<!-- snippet: micronaut-request-deadline-status -->
```java
@Singleton // a subclass of CallRejectedException: closer than its 503 handler
ExceptionHandler<DeadlineExceededException, HttpResponse<?>> outOfTime() {
    return (request, e) -> HttpResponse.status(HttpStatus.GATEWAY_TIMEOUT).body(e.getMessage());
}
```

O mesmo código roda no [Micronaut 4](micronaut.md#micronaut-4). **Não para ações reativas:** uma ação que retorna um
`Mono` ou um `Flux` roda as suas políticas quando é inscrita, quando o interceptor já retornou, e essas políticas ainda
não leem prazos ([prazos](deadlines.md#small-print)).
