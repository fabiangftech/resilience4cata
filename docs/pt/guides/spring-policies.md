# Spring Boot: cada política

Cada política sobre um bean realista do Spring Boot, com os valores que se ajustam na configuração.

## Cada recurso, do jeito do Spring :id=features

Cada policy desta seção está num bean Spring realista: uma [classe anotada](spring-beans.md#classes), com os valores que os
operadores ajustam no `application.yml`, sob `resilience4cata.instances.<name>`. Uma chave ali vence o valor da
anotação (a menos que a anotação diga `locked = true`), então a anotação guarda defaults sensatos e o YAML o que muda
por ambiente; [configuração](spring-configuration.md#configuration) explica as chaves, os ids e a precedência, e a página de cada policy
lista todos os seus atributos. Todo este código roda nos testes do módulo, numa única aplicação Spring MVC com o YAML
mostrado.

### Retry :id=feature-retry

Faça retry do que pode dar certo na próxima vez. Com o `RestClient` ou o `RestTemplate` do Spring, isso é uma
`ResourceAccessException` (um erro de I/O) ou uma `HttpServerErrorException` (um 5xx), não uma
`HttpClientErrorException` (um 4xx), que só falharia de novo; e só operações que podem ser repetidas com segurança. Um
método com retry de uma classe anotada não pode ser `@Transactional`: todas as tentativas compartilhariam uma
transação, então a inicialização falha com [`R4C-SPR-004`](../errors.md#r4c-spr-004) ([classes anotadas](spring-beans.md#classes)
mostra as correções). Com Micrometer, os retries são contados por `r4c.retry.retries` e as chamadas que desistem por
`r4c.retry.gave.up`, ambas com a tag `name` ([Retry](../policies/retry.md) tem todos os atributos).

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

### Circuit breaker :id=feature-circuit-breaker

Dê um `name` ao breaker: a configuração dele fica sob uma chave YAML curta, e o actuator o mostra com esse id
(`GET /actuator/resilience4cata/inventory` devolve o estado e as taxas). Enquanto ele está aberto, as chamadas falham
na hora com `CallNotPermittedException` sem chegar ao cliente: mapeie para 503 ([abaixo](#feature-rejections)) ou
adicione um fallback. O health indicator o lista mas continua UP enquanto ele está aberto, a menos que você o nomeie em
`resilience4cata.spring.health.down-when-open` ([actuator](spring-observability.md#actuator)). Os defaults (uma janela de 100 chamadas, todas
necessárias antes de as taxas contarem) servem para endpoints movimentados; com menos tráfego, reduza `window-size` e
`minimum-calls` ([Circuit breaker](../policies/circuit-breaker.md)).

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

### Rate limiter :id=feature-rate-limiter

Um rate limiter mantém a aplicação dentro de uma cota, como as chamadas por segundo que a API de um parceiro permite.
Ele conta as chamadas de uma JVM, então com várias réplicas da aplicação dê a cada uma a sua parte da cota. Com
`max-wait: 0s` (o default) uma chamada acima da cota falha na hora com `RateLimitExceededException`, que o advice
[abaixo](#feature-rejections) transforma em 429; um `max-wait` maior faz quem chama esperar por uma permissão,
segurando a thread do request enquanto isso. As rejeições são contadas por `r4c.calls.rejected` com
`kind=ratelimiter` ([Rate limiter](../policies/rate-limiter.md)).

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

### Bulkhead :id=feature-bulkhead

Um bulkhead limita as chamadas que rodam ao mesmo tempo num método, para que uma dependência lenta não tome todas as
threads de request do Tomcat ou, com `spring.threads.virtual.enabled=true`, não se acumule sem limite. Numa aplicação
web deixe `max-wait` em 0: um request que espera por uma vaga segura a sua thread. Um bulkhead cheio lança
`BulkheadFullException`, uma `CallRejectedException` (503 [abaixo](#feature-rejections)); o gauge
`r4c.bulkhead.concurrent.calls` e o endpoint mostram o quanto ele está ocupado ([Bulkhead](../policies/bulkhead.md)).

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

### Adaptive limit :id=feature-adaptive-limit

Use-o no lugar de um bulkhead quando você não consegue escolher o número: um cluster de busca compartilhado com outras
aplicações, um serviço com autoscaling. O limite começa em `initial-limit` e depois se move entre `min-limit` e
`max-limit` conforme a latência muda; uma chamada acima do limite atual falha na hora com `AdaptiveLimitFullException`
(503 [abaixo](#feature-rejections)). O limite atual é o gauge `r4c.adaptivelimit.limit` e aparece na resposta do
endpoint (`GET /actuator/resilience4cata/search`). Como um bulkhead, ele limita uma JVM
([Adaptive limit](../policies/adaptive-limit.md)).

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

### Timeout :id=feature-timeout

Um `@Timeout` síncrono interrompe a thread que executa a chamada, aqui uma thread de request, e a chamada só para se
reagir à interrupção; o flag é limpo antes de a `CallTimeoutException` ser lançada. Por isso mantenha os timeouts de
conexão e de leitura do próprio cliente HTTP, com `@Timeout` como limite superior. Um fallback irmão que recebe
`CallTimeoutException` trata apenas timeouts. Num método que devolve um `CompletableFuture` nada é interrompido: o
future falha com `CallTimeoutException` e o future do cliente é cancelado; devolvido por um controller Spring MVC, a
falha ainda chega ao seu `@ExceptionHandler` (504 [abaixo](#feature-rejections)). `@Timeout` não tem `name`, então a
sua chave YAML é o id derivado do método, entre colchetes ([Timeout](../policies/timeout.md)).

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

### Hedge :id=feature-hedge

Hedge é para leituras idempotentes de réplicas cujas respostas mais lentas demoram muito mais que as normais: quando a
primeira tentativa não responde depois de `delay`, uma segunda começa, a primeira resposta vence e o future da outra
tentativa é cancelado. O método precisa devolver um `CompletableFuture` (ou um `Mono`); devolva-o do controller como
ele é. Defina `delay` no YAML a partir da latência que você mede, e acompanhe `r4c.hedge.hedged` e `r4c.hedge.won`.
Como um retry, um hedge num método `@Transactional` de uma classe anotada faz a inicialização falhar com
[`R4C-SPR-004`](../errors.md#r4c-spr-004) ([Hedge](../policies/hedge.md)).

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

### Fallback :id=feature-fallback

O fallback é a camada mais externa, então vê o resultado final: a última falha quando os retries desistem, e cada
rejeição e cada timeout. Escreva-o como um método irmão do bean (não `private`): ele roda no bean, então pode usar os
colaboradores injetados. Uma classe handler (`@Fallback(value = …)`) é criada pelo seu construtor sem argumentos, não
pelo Spring, então nada é injetado nela. Deixe passar com `skipOn` as falhas que os seus `@ExceptionHandler`s devem
ver, como um 4xx que indica um bug; cada fallback que responde é contado por `r4c.fallback.applied`
([Fallback](../policies/fallback.md)).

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

### Combinando e ordenando :id=feature-combining

Um stack típico numa chamada a outro serviço. Por padrão o breaker fica dentro do retry e registra cada tentativa;
`@PolicyOrder({CIRCUIT_BREAKER, RETRY})` faz com que ele registre cada operação uma só vez, e um breaker aberto passa
a rejeitar a chamada antes da primeira tentativa. O fallback continua o mais externo, qualquer que seja a ordem.
Policies com o mesmo `name` compartilham uma entrada YAML, com uma chave por policy
([mudando a ordem](../policies/README.md#changing-the-order)).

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

Para código que você não pode anotar (um SDK de terceiros, um cliente gerado), injete o bean `ResilienceRegistry` e
construa um [`Pipeline`](pipeline.md) uma vez, no construtor; ele é imutável e thread-safe, então cada chamada o
reutiliza. As policies dele são as do registry: `resilience4cata.instances.geocoder.*` as configura, e elas aparecem no
endpoint, nas métricas e no health indicator como as anotadas. Um pipeline construído depois da inicialização (no
primeiro uso, num bean `@Lazy`) ainda não existe quando as chaves de instância são verificadas: veja
`verify-instances` em [configuração](spring-configuration.md#configuration).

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

### Rejeições como status HTTP :id=feature-rejections

Sem tratamento, uma rejeição é um 500 como qualquer outra exceção. Um `@RestControllerAdvice` dá a cada uma o seu
status: `CallRejectedException`, a classe pai de toda rejeição (breaker aberto, bulkhead ou adaptive limit cheio, rate
limiter), vira 503; a subclasse `RateLimitExceededException`, 429 com `Retry-After`; e `CallTimeoutException`, 504,
também para um `CompletableFuture` devolvido por um controller. O Spring escolhe o `@ExceptionHandler` mais
específico, qualquer que seja a ordem dos métodos. Rejeições não têm stack trace (cada policy lança a mesma instância
repetidas vezes), e `id()` nomeia a instância que rejeitou a chamada. Um `@Fallback` no método trata a rejeição antes
de o advice vê-la.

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
