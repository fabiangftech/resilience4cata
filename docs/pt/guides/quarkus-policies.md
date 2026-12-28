# Quarkus: cada política

Cada política sobre um bean realista do Quarkus, com os valores que se ajustam na configuração.

Um bean por policy, como uma aplicação Quarkus o escreve: uma classe anotada servida por um recurso do Quarkus
REST, suas configurações no `application.properties` e suas rejeições convertidas em status HTTP. Os atributos
estão na página de cada policy; esta seção trata do que muda no Quarkus. Cada bean abaixo roda nos testes do
projeto, via HTTP. Cada política segue o mesmo caminho: a anotação, sua configuração e depois um passo combinado com as políticas com que costuma ser usada.

### Retry :id=feature-retry

<!-- snippet: quarkus-feature-retry -->
```java
@ApplicationScoped
public class ExchangeRates {

    @Inject
    PartnerApi partner;

    @Retry(name = "feature-rates", maxAttempts = 3, delay = "200ms", abortOn = IllegalArgumentException.class)
    public String rate(String currency) {
        return partner.get("/rates/" + currency);
    }
}
```

O Quarkus REST executa um método que retorna um valor simples numa thread worker, então a pausa entre tentativas
bloqueia essa thread, nunca o event loop; um método que retorna um `CompletionStage` faz retry sem bloquear nada.
`abortOn` lista as falhas que outra tentativa não resolve, como um código de moeda inválido. Ajuste as tentativas por ambiente no `application.properties` (um prefixo `%prod.` ou `%dev.` também funciona):

<!-- snippet: quarkus-feature-retry-properties -->
```properties
resilience4cata.instances.feature-rates.retry.max-attempts=4
```

`maxAttempts` conta a primeira chamada, ao contrário do `maxRetries` do SmallRye ([comparação](quarkus.md#smallrye)). Um
método com retry de uma classe anotada não pode ser também `@Transactional` ([R4C-QK-002](../errors.md#r4c-qk-002)):
coloque `@Transactional` no bean repositório que ele chama, para que cada tentativa tenha sua própria transação
([classes anotadas](quarkus-beans.md#classes)). Atributos: [Retry](../policies/retry.md).

**Combinada.** Uma cotação de câmbio que às vezes trava em vez de falhar.

<!-- snippet: quarkus-feature-retry-combined -->
```java
@ApplicationScoped
public class FxQuotes {

    @Inject
    PartnerApi partner;

    @Retry(name = "feature-fx", maxAttempts = 3, delay = "100ms", abortOn = IllegalArgumentException.class)
    @Timeout("1s")                          // per attempt: a hung attempt is interrupted, then retried
    public String quote(String pair) {
        return partner.get("/fx/" + pair);
    }
}
```

O timeout fica dentro do retry, então cada tentativa tem seu próprio segundo: uma tentativa travada é interrompida na sua thread worker, e a próxima começa. O `retryOn` padrão (`Exception`) inclui o `CallTimeoutException`; `abortOn` continua encerrando a chamada na hora diante de um par de moedas inválido.

A partir dos valores padrão: [Retry](../policies/retry.md#simple-to-complete). Passo a passo: [Combinar políticas](combining.md#retry).

### Circuit breaker :id=feature-circuit-breaker

<!-- snippet: quarkus-feature-circuit-breaker -->
```java
@Singleton // no client proxy: constructor injection needs no constructor without parameters
public class ShippingQuotes {

    private final PartnerApi partner;

    public ShippingQuotes(PartnerApi partner) {
        this.partner = partner;
    }

    @CircuitBreaker(name = "feature-shipping", windowSize = 10, minimumCalls = 5, failureRateThreshold = 50,
            waitInOpen = "30s")
    public String quote(String zip) {
        return partner.get("/shipping/" + zip);
    }
}
```

Um bean `@Singleton` não tem client proxy, então a injeção por construtor funciona sem o construtor sem parâmetros
de que uma classe anotada `@ApplicationScoped` precisa ([R4C-QK-005](../errors.md#r4c-qk-005)). Enquanto o breaker
está aberto, as chamadas falham na hora com `CallNotPermittedException`, que [um mapper](#feature-rejections)
converte em 503. O readiness check em `/q/health/ready` mostra o estado de cada breaker e continua UP; adicione o id
do breaker a `quarkus.resilience4cata.health.down-when-open` só se a instância não servir para nada sem essa
dependência ([métricas e health](quarkus-observability.md#observability)). Atributos: [Circuit breaker](../policies/circuit-breaker.md).

**Combinada.** Uma estimativa de entrega, em que a resposta habitual é melhor que um 503 enquanto a transportadora está fora.

<!-- snippet: quarkus-feature-circuit-breaker-combined -->
```java
@ApplicationScoped
public class DeliveryEstimates {

    @Inject
    PartnerApi partner;

    @CircuitBreaker(name = "feature-delivery", windowSize = 10, minimumCalls = 5, waitInOpen = "30s")
    @Fallback(method = "usualEstimate")
    public String estimate(String zip) {
        return partner.get("/delivery/" + zip);
    }

    String usualEstimate(String zip, CallNotPermittedException open) { // only while the breaker is open
        return zip + ": 3 to 5 days";
    }
}
```

As falhas continuam chegando a quem chama, aqui como um 500, e contam para o breaker. Quando ele abre, o fallback responde no lugar do 503 do mapper, sem chamar a transportadora: ele recebe só `CallNotPermittedException`.

A partir dos valores padrão: [Circuit breaker](../policies/circuit-breaker.md#simple-to-complete). Passo a passo: [Combinar políticas](combining.md#circuit-breaker).

### Rate limiter :id=feature-rate-limiter

<!-- snippet: quarkus-feature-rate-limiter -->
```java
@ApplicationScoped
public class SmsGateway {

    @Inject
    PartnerApi partner;

    @RateLimiter(name = "feature-sms", permits = 5, period = "1s") // the provider's quota
    public String send(String phone) {
        return partner.get("/sms/" + phone);
    }
}
```

O limiter limita as chamadas que esta instância da aplicação faz, por exemplo para respeitar a cota de um
provedor; com várias réplicas, cada uma tem suas próprias permissões. Esgotadas as permissões, a chamada falha com
`RateLimitExceededException`, mapeada para 429 [mais abaixo](#feature-rejections). Um `maxWait` faz a chamada
esperar pela permissão: numa thread worker isso bloqueia a thread, então para um endpoint no event loop retorne um
`CompletionStage`, cuja espera não bloqueia nada. Atributos: [Rate limiter](../policies/rate-limiter.md).

**Combinada.** Notificações push para um provedor com cota, em que uma mensagem acima da cota pode esperar numa fila.

<!-- snippet: quarkus-feature-rate-limiter-combined -->
```java
@ApplicationScoped
public class PushNotifications {

    @Inject
    PartnerApi partner;

    @CircuitBreaker(name = "feature-push")
    @RateLimiter(name = "feature-push", permits = 2, period = "1s")
    @Fallback(method = "queued")
    public String push(String device) {
        return partner.get("/push/" + device);
    }

    String queued(String device, RateLimitExceededException limited) { // over the quota: no 429
        return device + ": queued";
    }
}
```

Passadas as permissões, o fallback põe a mensagem na fila em vez do 429. O breaker fica fora do limiter, então uma chamada que ele rejeita não gasta permissão; o fallback recebe só `RateLimitExceededException`, então um breaker aberto continua respondendo 503.

A partir dos valores padrão: [Rate limiter](../policies/rate-limiter.md#simple-to-complete). Passo a passo: [Combinar políticas](combining.md#rate-limiter).

### Bulkhead :id=feature-bulkhead

<!-- snippet: quarkus-feature-bulkhead -->
```java
@ApplicationScoped
public class ReportRenderer {

    @Inject
    PartnerApi partner;

    @Bulkhead(name = "feature-reports", maxConcurrent = 2) // at most 2 worker threads in slow reports
    public String render(String id) {
        return partner.get("/reports/" + id);
    }
}
```

Endpoints bloqueantes compartilham o pool de workers do Quarkus (`quarkus.thread-pool.max-threads`): um bulkhead
impede que uma dependência lenta ocupe todas as suas threads, e a chamada além do limite falha na hora com
`BulkheadFullException` (um 503 com o [mapper](#feature-rejections)). Com um `maxWait`, uma chamada síncrona espera
na sua thread worker. Substitui o `@Bulkhead(10)` do SmallRye, sem `@Asynchronous` ([comparação](quarkus.md#smallrye)).
Atributos: [Bulkhead](../policies/bulkhead.md).

**Combinada.** Exportações que ocupam uma thread worker enquanto um serviço lento monta o arquivo.

<!-- snippet: quarkus-feature-bulkhead-combined -->
```java
@ApplicationScoped
public class ExportJobs {

    @Inject
    PartnerApi partner;

    @Bulkhead(name = "feature-exports", maxConcurrent = 1) // one export at a time
    @Timeout("5s")                                         // and never longer than 5 s in the slot
    public String export(String id) {
        return partner.get("/exports/" + id);
    }
}
```

Roda uma exportação por vez, e outra recebe um 503 na hora. O timeout fica fora do bulkhead (a ordem padrão), então limita o tempo na vaga: depois de cinco segundos ele interrompe a thread worker, a exportação responde 504 e a vaga fica livre para a próxima.

A partir dos valores padrão: [Bulkhead](../policies/bulkhead.md#simple-to-complete). Passo a passo: [Combinar políticas](combining.md#bulkhead).

### Adaptive limit :id=feature-adaptive-limit

<!-- snippet: quarkus-feature-adaptive-limit -->
```java
@ApplicationScoped
public class ProductSearch {

    @Inject
    PartnerApi partner;

    @AdaptiveLimit(name = "feature-search", maxLimit = 50) // learns how many concurrent searches the engine takes
    public String search(String query) {
        return partner.get("/search/" + query);
    }
}
```

Em vez de um `maxConcurrent` fixo, o limite acompanha a latência da dependência entre `minLimit` e `maxLimit`; uma
chamada além dele falha com `AdaptiveLimitFullException` (um 503 com o [mapper](#feature-rejections)). Um teste que
enche o limite precisa conhecê-lo, então fixe-o no perfil `%test`:

<!-- snippet: quarkus-feature-adaptive-limit-properties -->
```properties
%test.resilience4cata.instances.feature-search.adaptive-limit.initial-limit=2
%test.resilience4cata.instances.feature-search.adaptive-limit.min-limit=2
%test.resilience4cata.instances.feature-search.adaptive-limit.max-limit=2
```

O card da Dev UI mostra o limite atual enquanto você carrega a aplicação em modo dev ([Dev UI](quarkus-observability.md#dev-ui)).
Atributos: [Adaptive limit](../policies/adaptive-limit.md).

**Combinada.** Um serviço de geocodificação cuja capacidade muda, chamado com repetições.

<!-- snippet: quarkus-feature-adaptive-limit-combined -->
```java
@ApplicationScoped
public class GeoLookup {

    @Inject
    PartnerApi partner;

    @Retry(name = "feature-geo", maxAttempts = 3, delay = "100ms", abortOn = AdaptiveLimitFullException.class)
    @AdaptiveLimit(name = "feature-geo", maxLimit = 50)
    public String locate(String address) {
        return partner.get("/geo/" + address);
    }
}
```

Uma falha do serviço é repetida; uma rejeição do limite não, porque `abortOn` inclui `AdaptiveLimitFullException`: repetir uma chamada que o limite acabou de descartar somaria a carga que ele está descartando. A rejeição vira um 503 com o mapper.

A partir dos valores padrão: [Adaptive limit](../policies/adaptive-limit.md#simple-to-complete). Passo a passo: [Combinar políticas](combining.md#adaptive-limit).

### Timeout :id=feature-timeout

<!-- snippet: quarkus-feature-timeout -->
```java
@ApplicationScoped
public class Forecasts {

    @Inject
    PartnerApi partner;

    @Timeout("2s")                          // interrupts the worker thread
    @Fallback(method = "unavailable")
    public String today(String city) {
        return partner.get("/forecast/" + city);
    }

    String unavailable(String city, CallTimeoutException timeout) { // timeouts only: other failures propagate
        return city + ": no forecast right now";
    }

    @Timeout("2s")                          // fails the stage: nothing blocks
    public CompletionStage<String> week(String city) {
        return partner.getAsync("/forecast/" + city + "/week");
    }
}
```

Um timeout síncrono interrompe a thread que executa a chamada, então mantenha métodos com `@Timeout` síncrono em
threads worker (endpoints bloqueantes, o padrão para um tipo de retorno simples), nunca no event loop. O fallback
recebe uma `CallTimeoutException`, então responde só a timeouts e as outras falhas continuam chegando a quem chamou.
Um método que retorna um `CompletionStage` ou `CompletableFuture` não é interrompido: seu stage falha com
`CallTimeoutException`, o que combina com um endpoint no event loop:

<!-- snippet: quarkus-feature-timeout-endpoints -->
```java
@GET
@Path("/forecast/{city}")
public String today(@PathParam("city") String city) {               // blocking: a worker thread
    return forecasts.today(city);
}

@GET
@Path("/forecast/{city}/week")
public CompletionStage<String> week(@PathParam("city") String city) { // a stage: the event loop
    return forecasts.week(city);
}
```

Sem fallback, o [mapper](#feature-rejections) converte o timeout em 504. Atributos:
[Timeout](../policies/timeout.md).

**Combinada.** Rastreamento de encomendas, em que um erro vale outra tentativa mas uma resposta lenta não.

<!-- snippet: quarkus-feature-timeout-combined -->
```java
@ApplicationScoped
public class ParcelTracking {

    @Inject
    PartnerApi partner;

    @Retry(name = "feature-tracking", maxAttempts = 3, delay = "100ms", abortOn = CallTimeoutException.class)
    @Timeout("2s")
    public String track(String parcel) {
        return partner.get("/tracking/" + parcel);
    }
}
```

As falhas são repetidas. Um timeout encerra a chamada na hora, um 504 com o mapper, porque o retry fica em volta do timeout e `abortOn` inclui `CallTimeoutException`. O retry combinado acima faz o contrário e repete seus timeouts.

A partir dos valores padrão: [Timeout](../policies/timeout.md#simple-to-complete). Passo a passo: [Combinar políticas](combining.md#timeout).

### Hedge :id=feature-hedge

<!-- snippet: quarkus-feature-hedge -->
```java
@ApplicationScoped
public class ProductCatalog {

    @Inject
    PartnerApi partner;

    @Hedge(name = "feature-catalog", delay = "100ms") // a read: safe to send twice
    public CompletableFuture<String> product(String sku) {
        return partner.getAsync("/products/" + sku);
    }
}
```

Um hedge precisa de um método assíncrono (`CompletionStage`, `CompletableFuture` ou `Mono`): se a primeira tentativa
não respondeu depois de `delay`, uma segunda começa e a primeira resposta vence. Use hedge só em leituras, porque a
dependência recebe a requisição duas vezes. As tentativas seguintes começam numa nova virtual thread, sem os
`ThreadLocal`s de quem chamou, então não conte com beans `@RequestScoped` dentro do método; um bean
[`ContextPropagator`](async.md#context) leva até lá o MDC e outros thread-locals. O SmallRye
Fault Tolerance não tem hedging. Atributos: [Hedge](../policies/hedge.md).

**Combinada.** Um preço lido de réplicas, com um preço de tabela quando nenhuma responde.

<!-- snippet: quarkus-feature-hedge-combined -->
```java
@ApplicationScoped
public class PriceQuotes {

    @Inject
    PartnerApi partner;

    @Hedge(name = "feature-prices", delay = "100ms")
    @Timeout("1s")                          // per attempt: fails the stage, blocks nothing
    @Fallback(method = "listPrice")
    public CompletableFuture<String> price(String sku) {
        return partner.getAsync("/prices/" + sku);
    }

    String listPrice(String sku, Exception failure) {
        return sku + ": list price";
    }
}
```

O timeout fica dentro do hedge, então cada tentativa tem seu próprio segundo, e uma tentativa que nunca termina faz seu stage falhar sem bloquear nada. Quando todas as tentativas falharam, o fallback responde com o preço de tabela: para um método que devolve um `CompletableFuture`, o fallback pode devolver o valor diretamente.

A partir dos valores padrão: [Hedge](../policies/hedge.md#simple-to-complete). Passo a passo: [Combinar políticas](combining.md#hedge).

### Fallback :id=feature-fallback

<!-- snippet: quarkus-feature-fallback -->
```java
@ApplicationScoped
public class Recommendations {

    @Inject
    PartnerApi partner;

    @Fallback(method = "bestSellers")
    public String forUser(String user) {
        return partner.get("/recommendations/" + user);
    }

    String bestSellers(String user, Exception failure) { // not private: the generated subclass calls it
        return "best-sellers";
    }
}
```

O método de fallback é verificado na compilação: nome, parâmetros e tipo de retorno. Ele não pode ser `private`,
porque a subclasse gerada o chama; seu parâmetro de exceção escolhe as falhas a que responde (`Exception` aqui,
então `Error`s se propagam). Ele também responde a rejeições, como um breaker aberto, o que costuma ser o que você
quer para um fragmento de página. Substitui o `@Fallback(fallbackMethod = …)` do SmallRye ([comparação](quarkus.md#smallrye)).
Atributos: [Fallback](../policies/fallback.md).

**Combinada.** Avaliações de produto, em que uma seção vazia é melhor que um erro, mas só quando outra tentativa não adiantou.

<!-- snippet: quarkus-feature-fallback-combined -->
```java
@ApplicationScoped
public class Reviews {

    @Inject
    PartnerApi partner;

    @Fallback(method = "noReviewsYet")       // after the last attempt, not after the first failure
    @Retry(name = "feature-reviews", maxAttempts = 2, delay = "100ms")
    public String forProduct(String sku) {
        return partner.get("/reviews/" + sku);
    }

    String noReviewsYet(String sku, Exception failure) {
        return sku + ": no reviews yet";
    }
}
```

O fallback é a camada mais externa, então responde depois da última tentativa do retry: uma falha é repetida e as avaliações reais voltam; duas falhas dão a resposta do fallback.

A partir dos valores padrão: [Fallback](../policies/fallback.md#simple-to-complete). Passo a passo: [Combinar políticas](combining.md#fallback).

### Combinação e ordem :id=feature-combining

<!-- snippet: quarkus-feature-combining -->
```java
@ApplicationScoped
public class Inventory {

    @Inject
    PartnerApi partner;

    // Fallback → Retry → CircuitBreaker → Timeout → Bulkhead → method
    @Fallback(method = "unknown")
    @Retry(name = "feature-inventory", maxAttempts = 3, delay = "100ms")
    @CircuitBreaker(name = "feature-inventory", windowSize = 20, minimumCalls = 10)
    @Timeout("1s")
    @Bulkhead(name = "feature-inventory", maxConcurrent = 10)
    public String stock(String sku) {
        return partner.get("/stock/" + sku);
    }

    String unknown(String sku) {
        return sku + ": unknown";
    }

    // one 2 s timeout for every attempt and pause together, instead of 2 s per attempt
    @PolicyOrder({Layer.TIMEOUT, Layer.RETRY})
    @Timeout("2s")
    @Retry(name = "feature-reservations", maxAttempts = 5, delay = "1s", jitter = Jitter.NONE)
    public String reserve(String sku) {
        return partner.get("/reservations/" + sku);
    }
}
```

As policies se aninham numa ordem fixa, qualquer que seja a ordem das anotações: Fallback → Retry → CircuitBreaker →
RateLimiter → AdaptiveLimit → Timeout → Bulkhead → método. Assim, cada tentativa passa pelo breaker (que registra
cada tentativa que falhou) e tem seu próprio timeout. `@PolicyOrder` move as camadas listadas para o lugar da mais
externa delas: `{TIMEOUT, RETRY}` dá um único prazo para todas as tentativas e pausas juntas. Quando a mesma pilha se
repete em vários beans, dê um nome a ela com um [bundle](bundles.md). As configurações de cada instância continuam
vindo do `application.properties` ([configuração](quarkus-configuration.md#configuration)).

### Pipeline :id=feature-pipeline

<!-- snippet: quarkus-feature-pipeline -->
```java
@Singleton
public class TaxRates {

    private final PartnerApi partner;
    private final Pipeline<String> pipeline;

    public TaxRates(ResilienceRegistry registry, PartnerApi partner) { // the extension's registry
        this.partner = partner;
        this.pipeline = Pipeline.builder(registry, "feature-taxes", String.class)
                .retry(retry -> retry.maxAttempts(3).delay(Duration.ofMillis(100)))
                .circuitBreaker(breaker -> breaker.windowSize(20).minimumCalls(10))
                .fallback(failure -> "standard rate")
                .build();
    }

    public String rate(String country) {
        return pipeline.execute(() -> partner.get("/taxes/" + country));
    }
}
```

Para código que você não pode anotar (um cliente de terceiros, uma lambda), injete o `ResilienceRegistry` da
extensão e construa um `Pipeline` uma vez, no construtor: ele é imutável e thread-safe. O registry é o mesmo que os
beans anotados usam, com a configuração da aplicação, os listeners, as métricas e, nos testes, o `ManualClock`
([testes](quarkus-testing.md#testing)). `execute` declara a exceção checada da chamada, e o id do pipeline dá nome às suas
instâncias. Veja [API de Pipeline](pipeline.md).

### Rejeições como status HTTP :id=feature-rejections

<!-- snippet: quarkus-feature-rejections -->
```java
public class ResilienceExceptionMappers { // outside a resource: for every resource

    @ServerExceptionMapper
    public Response rateLimited(RateLimitExceededException e) {
        return Response.status(429).header("Retry-After", "1").entity("too many requests").build();
    }

    @ServerExceptionMapper // the other rejections: open breaker, full bulkhead, full adaptive limit
    public Response rejected(CallRejectedException e) {
        return Response.status(503).entity("temporarily unavailable").build();
    }

    @ServerExceptionMapper
    public Response timedOut(CallTimeoutException e) {
        return Response.status(504).entity("timed out").build();
    }
}
```

Sem um mapper, toda rejeição vira 500. Métodos `@ServerExceptionMapper` fora de uma classe de recurso valem para
todos os recursos, e o tipo mais específico vence: `RateLimitExceededException` recebe seu 429 com `Retry-After`, e
as outras `CallRejectedException`s (breaker aberto, bulkhead ou adaptive limit cheios) um 503.
`CallTimeoutException` não é uma rejeição (a chamada rodou): mapeie-a para 504. As rejeições são pré-alocadas e não
têm stack trace, então custam pouco para lançar e não há nada para logar. Um `Uni` que falha passa pelos mesmos
mappers ([beans reativos](quarkus-beans.md#reactive)).

### Prazos por requisição :id=feature-deadlines

*A partir da 1.4.0.*

Um [prazo](deadlines.md) aberto onde a requisição chega alcança cada bean anotado que a requisição chama, então uma
chamada aninhada recebe só o tempo que resta a quem chamou. Um prazo pertence à thread que o abre, e um
`ContainerRequestFilter` ou um `@ServerRequestFilter` roda antes do método do recurso e retorna: não consegue envolver
a chamada. Um interceptor CDI consegue, na thread que roda o método. O binding:

<!-- snippet: quarkus-request-deadline-binding -->
```java
@InterceptorBinding
@Retention(RUNTIME)
@Target({TYPE, METHOD})
public @interface RequestDeadline {
}
```

O interceptor lê o cabeçalho em que o cliente diz quanto vai esperar:

<!-- snippet: quarkus-request-deadline-interceptor -->
```java
@RequestDeadline
@Interceptor
@Priority(Interceptor.Priority.APPLICATION)
public class RequestDeadlineInterceptor {

    @Inject
    HttpHeaders headers;   // the current request's

    @AroundInvoke
    Object withinDeadline(InvocationContext context) throws Exception {
        String header = headers.getHeaderString("X-Request-Timeout");   // milliseconds, sent by the caller
        Duration allowed = header != null ? Duration.ofMillis(Long.parseLong(header)) : Duration.ofSeconds(2);
        return Deadline.after(allowed).call(context::proceed);   // on the thread that runs the resource method
    }
}
```

E o recurso o usa:

<!-- snippet: quarkus-request-deadline-resource -->
```java
@Path("/deadline-quotes")
@Produces(MediaType.TEXT_PLAIN)
@RequestDeadline   // every method runs inside the request's deadline
public class QuoteResource {

    @Inject
    QuoteService quotes;

    @GET
    @Path("/{sku}")
    public String quote(@PathParam("sku") String sku) {                   // blocking: a worker thread
        return quotes.quote(sku);
    }

    @GET
    @Path("/{sku}/async")
    public CompletionStage<String> quoteAsync(@PathParam("sku") String sku) { // later attempts keep the deadline
        return quotes.quoteAsync(sku);
    }
}
```

Dentro do prazo, um `@Timeout` espera no máximo o tempo que resta, um `@Retry` não começa nenhuma tentativa quando não resta tempo depois da sua espera
(desiste com `reason=deadline` em `r4c.retry.gave.up`), e uma chamada que começa sem tempo falha com
`DeadlineExceededException` sem chegar ao método. As tentativas que um retry assíncrono começa depois, quando o método
do recurso já retornou, mantêm o prazo. O tempo conta a partir do início do método, não da chegada da requisição.
`DeadlineExceededException` é uma `CallRejectedException`, que os mappers [acima](#feature-rejections) respondem com
503; um mapper mais específico responde 504:

<!-- snippet: quarkus-request-deadline-status -->
```java
@ServerExceptionMapper // a subclass of CallRejectedException: closer than its 503 mapper
public Response outOfTime(DeadlineExceededException e) {
    return Response.status(504).entity("out of time").build();
}
```

**Não para métodos `Mono` e `Flux`:** as suas políticas rodam quando o stream é inscrito, quando o interceptor já
retornou, e ainda não leem prazos ([prazos](deadlines.md#small-print)).
