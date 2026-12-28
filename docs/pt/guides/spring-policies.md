# Spring Boot: cada política

Cada política sobre um bean realista do Spring Boot, com os valores que se ajustam na configuração.

Cada policy desta seção está num bean Spring realista: uma [classe anotada](spring-beans.md#classes), com os valores que os
operadores ajustam no `application.yml`, sob `resilience4cata.instances.<name>`. Uma chave ali vence o valor da
anotação (a menos que a anotação diga `locked = true`), então a anotação guarda defaults sensatos e o YAML o que muda
por ambiente; [configuração](spring-configuration.md#configuration) explica as chaves, os ids e a precedência, e a página de cada policy
lista todos os seus atributos. Todo este código roda nos testes do módulo, numa única aplicação Spring MVC com o YAML
mostrado. Em cada seção a política vai da anotação, ao seu YAML, a combinada com as políticas com que costuma ser usada.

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

**Combinada.** O endpoint de rastreio de uma transportadora que às vezes trava em vez de falhar.

<!-- snippet: spring-feature-retry-combined -->
```java
@Retry(name = "tracking", maxAttempts = 3, delay = "200ms",
        retryOn = {ResourceAccessException.class, HttpServerErrorException.class, CallTimeoutException.class})
@Timeout("1s")   // per attempt: a hung attempt is cut and the next one starts
public String track(String parcelId) {
    return carrier.track(parcelId);
}
```

O timeout fica dentro do retry, então cada tentativa tem seu próprio segundo: uma tentativa travada é interrompida, falha com `CallTimeoutException` e, como ele está em `retryOn`, a próxima tentativa começa. Um 4xx continua sem ser repetido.

A partir dos valores padrão: [Retry](../policies/retry.md#simple-to-complete). Passo a passo: [Combinar políticas](combining.md#timeout).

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

**Combinada.** Uma API de armazém que derruba conexões de vez em quando, e às vezes fica fora por minutos.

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

O breaker fica dentro do retry, então registra cada tentativa. Com `minimum-calls: 4` do YAML, duas chamadas falhas de duas tentativas cada o abrem. A chamada seguinte falha na hora com `CallNotPermittedException`, que um retry nunca repete, sem chegar ao cliente. As duas políticas se chamam `warehouse`, então suas chaves ficam sob uma única entrada.

A partir dos valores padrão: [Circuit breaker](../policies/circuit-breaker.md#simple-to-complete). Passo a passo: [Combinar políticas](combining.md#circuit-breaker).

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

**Combinada.** Um CRM que permite poucas chamadas por segundo (`rate-limiter.permits` sob `resilience4cata.instances.crm`) e responde 503 de vez em quando.

<!-- snippet: spring-feature-rate-limiter-combined -->
```java
@Retry(name = "crm", maxAttempts = 2, delay = "100ms", retryOn = HttpServerErrorException.class)
@RateLimiter(name = "crm")   // inside the retry: every attempt takes a permit
public String contact(String id) {
    return crm.contact(id);
}
```

O limiter fica dentro do retry, então cada tentativa pega uma permissão: uma chamada repetida depois de um 503 usa duas. Uma chamada acima da cota falha com `RateLimitExceededException`, que não está em `retryOn`, então não é repetida; atrás de um controller, [`ResilienceErrors`](#feature-rejections) a transforma em um 429.

A partir dos valores padrão: [Rate limiter](../policies/rate-limiter.md#simple-to-complete). Passo a passo: [Combinar políticas](combining.md#rate-limiter).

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

**Combinada.** Uma exportação que gera um arquivo grande: no máximo duas ao mesmo tempo, e nenhuma por mais de dez segundos.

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

O timeout fica fora do bulkhead (a ordem padrão), então uma vaga é ocupada só enquanto a exportação roda. Uma terceira exportação enquanto duas rodam recebe o fallback, que recebe só `BulkheadFullException`: um timeout continua chegando a quem chama como `CallTimeoutException`.

A partir dos valores padrão: [Bulkhead](../policies/bulkhead.md#simple-to-complete). Passo a passo: [Combinar políticas](combining.md#bulkhead).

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

**Combinada.** Uma busca de produtos num índice compartilhado, onde uma página vazia é melhor que um erro.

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

O timeout fica dentro do limite, então uma busca mais lenta que 500 ms conta como descarte e baixa o limite (`dropOn` inclui `CallTimeoutException` por padrão). Uma busca acima do limite atual é rejeitada na hora, e o fallback devolve uma página vazia em vez do 503 de [`ResilienceErrors`](#feature-rejections).

A partir dos valores padrão: [Adaptive limit](../policies/adaptive-limit.md#simple-to-complete). Passo a passo: [Combinar políticas](combining.md#adaptive-limit).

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

**Combinada.** Um serviço de impostos que às vezes trava, chamado de um request que precisa responder em três segundos.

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

O timeout fica dentro do retry, então cada tentativa tem seu próprio segundo e uma tentativa travada é repetida. `@TimeBudget` soma o pior caso, 2 × 1 s mais a espera de 200 ms, na compilação, e de novo com os valores do YAML quando o bean é criado ([orçamento de tempo](../policies/README.md#time-budget)).

A partir dos valores padrão: [Timeout](../policies/timeout.md#simple-to-complete). Passo a passo: [Combinar políticas](combining.md#timeout).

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

**Combinada.** Um nível de estoque lido de duas réplicas, com um teto por tentativa e uma resposta quando ambas falham.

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

O timeout fica dentro do hedge, então cada tentativa tem seus próprios 300 ms: a segunda, iniciada 50 ms depois da primeira, expira 50 ms depois dela. Vence a primeira tentativa que responder; quando ambas falharam ou expiraram, o fallback responde `-1`.

A partir dos valores padrão: [Hedge](../policies/hedge.md#simple-to-complete). Passo a passo: [Combinar políticas](combining.md#hedge).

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

**Combinada.** Um serviço de perfis que derruba conexões de vez em quando, onde um perfil de visitante é uma boa resposta e um 4xx é um bug.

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

O fallback é a camada mais externa, então roda quando as repetições desistem, com a última falha. Um 4xx não está em `retryOn`, então não é repetido, e `skipOn` o deixa passar pelo fallback até quem chama.

A partir dos valores padrão: [Fallback](../policies/fallback.md#simple-to-complete). Passo a passo: [Combinar políticas](combining.md#fallback).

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

### Prazos por requisição :id=feature-deadlines

*A partir da 1.4.0.*

Um [prazo](deadlines.md) aberto onde a requisição chega alcança cada bean anotado que a requisição chama, então uma
chamada aninhada recebe só o tempo que resta a quem chamou. O Spring MVC roda o controller na thread da cadeia de
filtros, então um filtro de servlet o abre, aqui a partir de um cabeçalho em que o cliente diz quanto vai esperar:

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

`call` deixa passar uma exceção verificada sem mudança, mas `doFilter` lança duas, então `call` declara o supertipo
comum delas, `Exception`: o primeiro `catch` as relança como estão. Dentro do prazo, um `@Timeout` espera no máximo o
tempo que resta, um `@Retry` não começa nenhuma tentativa quando não resta tempo depois da sua espera (desiste com
`reason=deadline` em `r4c.retry.gave.up`), e uma chamada que começa sem tempo falha com `DeadlineExceededException` sem chegar ao método.
Essa exceção é uma `CallRejectedException`, que o advice [acima](#feature-rejections) responde com 503; um handler
mais específico responde 504, como para um timeout:

<!-- snippet: spring-request-deadline-status -->
```java
@ExceptionHandler(DeadlineExceededException.class)   // more specific than CallRejectedException's 503
ProblemDetail outOfTime(DeadlineExceededException e) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.GATEWAY_TIMEOUT, e.getMessage());
}
```

Um controller que retorna o `CompletableFuture` de um bean assíncrono também recebe o prazo: as tentativas que o seu
retry começa depois em outras threads, quando o filtro já retornou, continuam com ele. O mesmo filtro funciona no
[Spring Boot 3](spring.md#spring-boot-3).

**Não com Spring WebFlux.** Um `WebFilter` retorna antes de o handler rodar, na thread que se inscrever depois, então
um prazo que ele abra não alcança nada; e as políticas dos métodos `Mono` e `Flux` ainda não leem prazos
([prazos](deadlines.md#small-print)). Um handler WebFlux que faz uma chamada anotada bloqueante em outro scheduler
pode ele mesmo abrir um prazo em volta dessa chamada.
