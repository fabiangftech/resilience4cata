# Micronaut

Use o resilience4cata em uma aplicação Micronaut 5: os beans anotados são protegidos pelo código gerado, o
registry é configurado a partir do `application.yml`, e o módulo de gerenciamento do Micronaut ganha um health
indicator, um endpoint e métricas.

O módulo `resilience4cata-micronaut` (disponível desde 0.5.0) não adiciona nada ao caminho da chamada: não há
advice `@Around` nem interceptor. Um bean protegido *é* a classe que o processador de anotações gerou, então
uma chamada custa o que custa sem o Micronaut.

**Requisitos:** Micronaut 5.2 ou mais recente (o módulo é compilado contra o Micronaut core 5.2.0, e seus testes rodam tanto
no core 5.2.0 quanto na plataforma 5.2.2) e **Java 25**, que o próprio Micronaut 5 exige. Este módulo é a única exceção à
baseline Java 21 do resilience4cata: ele é compilado com `--release 25`; todos os outros módulos continuam no Java 21.
Para o Micronaut 4 e o Java 21, veja [Micronaut 4](#micronaut-4).

## Instalação :id=install

Adicione o módulo e, como para qualquer uso das anotações, o processador de anotações
([instalação](../start/installation.md)). O módulo traz `resilience4cata-core` e
`resilience4cata-config`. A opção de compilador `-Ar4c.inject=micronaut` torna as subclasses geradas das
classes anotadas beans do Micronaut ([classes anotadas](#classes)); ela não é necessária se você só anota
interfaces.

<!-- tabs:start -->

#### **Gradle**

```groovy
plugins {
    id 'io.micronaut.application' version '5.0.2' // adds micronaut-inject-java to the processor path
}

dependencies {
    implementation platform('dev.resilience4cata:resilience4cata-bom:1.3.0')
    annotationProcessor platform('dev.resilience4cata:resilience4cata-bom:1.3.0')

    implementation 'dev.resilience4cata:resilience4cata-micronaut'
    compileOnly 'dev.resilience4cata:resilience4cata-annotations'
    annotationProcessor 'dev.resilience4cata:resilience4cata-processor'

    implementation 'dev.resilience4cata:resilience4cata-micrometer'   // optional: metrics
    implementation 'io.micronaut:micronaut-management'                // optional: health and endpoint
    testImplementation 'dev.resilience4cata:resilience4cata-testkit'  // optional: ManualClock
}

tasks.withType(JavaCompile).configureEach {
    options.compilerArgs.add('-Ar4c.inject=micronaut') // annotated classes become Micronaut beans
}
```

#### **Gradle (Kotlin)**

```kotlin
plugins {
    id("io.micronaut.application") version "5.0.2" // adds micronaut-inject-java to the processor path
}

dependencies {
    val r4cBom = platform("dev.resilience4cata:resilience4cata-bom:1.3.0")
    implementation(r4cBom)
    annotationProcessor(r4cBom)

    implementation("dev.resilience4cata:resilience4cata-micronaut")
    compileOnly("dev.resilience4cata:resilience4cata-annotations")
    annotationProcessor("dev.resilience4cata:resilience4cata-processor")

    implementation("dev.resilience4cata:resilience4cata-micrometer")   // optional: metrics
    implementation("io.micronaut:micronaut-management")                // optional: health and endpoint
    testImplementation("dev.resilience4cata:resilience4cata-testkit")  // optional: ManualClock
}

tasks.withType<JavaCompile>().configureEach {
    options.compilerArgs.add("-Ar4c.inject=micronaut") // annotated classes become Micronaut beans
}
```

#### **Maven**

```xml
<!-- with micronaut-parent as the parent, and resilience4cata-bom imported in <dependencyManagement> -->
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-micronaut</artifactId>
</dependency>
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-annotations</artifactId>
  <scope>provided</scope>
</dependency>

<!-- in the maven-compiler-plugin configuration -->
<annotationProcessorPaths combine.children="append">
  <!-- micronaut-parent already lists micronaut-inject-java: append ours -->
  <path>
    <groupId>dev.resilience4cata</groupId>
    <artifactId>resilience4cata-processor</artifactId>
    <version>1.3.0</version>
  </path>
</annotationProcessorPaths>
<compilerArgs combine.children="append">
  <arg>-Ar4c.inject=micronaut</arg>
</compilerArgs>
```

<!-- tabs:end -->

Sem o plugin Gradle do Micronaut, coloque você mesmo `io.micronaut:micronaut-inject-java` em `annotationProcessor`,
com o BOM da plataforma Micronaut. **A ordem dos dois processadores não importa**: o do Micronaut nunca reivindica
anotações e o nosso reivindica apenas as suas, então cada um vê tudo (o build do módulo compila as mesmas fontes
nas duas ordens e compara a saída). O Lombok, se você o usa, vai primeiro, como diz a própria documentação do
Micronaut ([com Lombok](annotated-classes.md#with-lombok)).

> Sem o processador de anotações nada é gerado, então criar um bean de uma classe anotada falha com
> [`R4C-MN-007`](../errors.md#r4c-mn-007), e um `@ResilientBean` com [`R4C-RT-003`](../errors.md#r4c-rt-003), em vez
> de executá-los sem proteção. A verificação lê arquivos de classe (as anotações têm retenção `CLASS`), então ela não
> roda em uma native image. `resilience4cata.micronaut.allow-missing-processor=true` a desliga.

### Micronaut 4 :id=micronaut-4

Para uma aplicação Micronaut 4.10 no Java 21, dependa de `resilience4cata-micronaut4` (desde a 1.3.0) em vez de
`resilience4cata-micronaut`; a BOM gerencia os dois. É a mesma integração, compilada a partir das mesmas fontes para
o Micronaut 4.10 e o Java 21, então este guia vale igual: os mesmos pacotes, propriedades, beans, códigos de erro,
indicador de saúde e endpoint. Coloque só um dos dois módulos no classpath.

```groovy
implementation 'dev.resilience4cata:resilience4cata-micronaut4'   // in place of resilience4cata-micronaut
```

Duas diferenças, ambas pelo que falta ao Micronaut 4:

- O compilador do Micronaut 4 não pega o tipo de bean que `@ResilientBean` define, então escreva-o ao lado com
  `@Bean(typed = ...)`; sem ele, a inicialização falha com [`R4C-MN-001`](../errors.md#r4c-mn-001), que diz isso.

<!-- not-compiled: só Micronaut 4; os testes do resilience4cata-micronaut4 compilam assim as suas fixtures -->
```java
@Singleton
@Bean(typed = Payments.class)        // Micronaut 4: next to @ResilientBean
@ResilientBean(Payments.class)
final class HttpPayments implements Payments { ... }
```

- Quando uma classe anotada e uma subclasse anotada dela são beans, buscar a classe base sem qualificador é ambíguo
  (o Micronaut 5 resolve para a subclasse gerada da base). Marque a classe base com `@Primary`, que a sua subclasse
  gerada também carrega, ou injete-a com qualificador.

É testado na plataforma Micronaut 4.10.0, a mais antiga suportada, e na 4.10 mais recente, com os próprios testes do
módulo do Micronaut 5. A CI do projeto também constrói uma aplicação Micronaut 4 como imagem nativa e testa nela os
cenários compartilhados, as interfaces com `@ResilientBean`, a configuração vinda do YAML e os métodos `Mono` e `Flux`.

## Classes anotadas :id=classes

Anote a própria classe; este é o estilo recomendado, já que as chamadas em `this` também ficam protegidas:

<!-- snippet: micronaut-class -->
```java
@Singleton
public class OrderService {

    private final OrderRepository orders;

    public OrderService(OrderRepository orders) {
        this.orders = orders;
    }

    @Retry(maxAttempts = 3, delay = "100ms")
    @CircuitBreaker(name = "orders")
    public Order find(String id) {
        return orders.load(id);
    }

    public Order findAgain(String id) {
        return find(id); // a call on this: still retried
    }
}
```

O processador gera `OrderService$Resilient extends OrderService`. Com `-Ar4c.inject=micronaut` ele também
repete nela as anotações da própria classe (`@Singleton`, qualificadores como `@Named`, `@Requires`, `@Primary`,
`@Order`…). O processador do Micronaut então escreve uma definição de bean para a classe gerada, a integração deixa de fora
a que o Micronaut compilou para o próprio `OrderService`, e o Micronaut cria `OrderService$Resilient` onde quer que
teria criado `OrderService`:

- o bean continua sendo um `OrderService`, com seu escopo, qualificadores e requisitos (com `@RequestScope` ou
  `@Refreshable`, cada requisição ou refresh recebe sua própria instância da classe gerada, e todas compartilham as
  políticas nomeadas);
- as chamadas em `this` (`findAgain` chamando `find`) passam pelas políticas, ao contrário do `@Retryable` do próprio Micronaut;
- a injeção por construtor funciona como antes: os construtores gerados recebem o `ResilienceRegistry` (injetado por
  tipo) seguido dos parâmetros originais, com seus nomes e anotações (`@Inject` em um de vários
  construtores, `@Named`, `@Value`; veja [classes anotadas](annotated-classes.md#constructor-injection)). A injeção
  por campo e por método e `@PostConstruct` são herdados.

Sem a opção, o Micronaut criaria o `OrderService` sem proteção. O módulo percebe isso quando o bean é
criado e falha com [`R4C-MN-004`](../errors.md#r4c-mn-004). (Uma classe cujo construtor tem `@Inject` é um
caso especial: o construtor gerado repete `@Inject`, então sem a opção o Micronaut vê dois beans, a
classe e sua subclasse, e `R4C-MN-004` reporta o primeiro.)

**Sem a opção, com uma factory.** Deixe a classe sem anotação de escopo (e sem `@Inject`), para que o
Micronaut não a crie, e retorne a subclasse gerada a partir de um método `@Factory`:

<!-- snippet: micronaut-factory-class -->
```java
public class InvoiceClient { // no scope annotation: Micronaut does not create it itself

    private final String baseUrl;

    public InvoiceClient(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    @Retry(maxAttempts = 2)
    public String fetch(String number) {
        return baseUrl + "/invoices/" + number; // an HTTP call in a real application
    }
}
```

<!-- snippet: micronaut-factory -->
```java
@Factory
public class InvoiceFactory {

    @Singleton
    InvoiceClient invoiceClient(ResilienceRegistry registry, @Value("${invoices.url}") String url) {
        return new InvoiceClient$Resilient(registry, url); // typed InvoiceClient, the generated subclass inside
    }
}
```

Declare o tipo de retorno do método como a classe, não `InvoiceClient$Resilient`: a classe gerada ainda não existe
quando o processador do Micronaut lê a factory pela primeira vez. Um bean criado por factory não recebe injeção própria nem
AOP do Micronaut; com a opção, a classe mantém todos os recursos do Micronaut.

**AOP do Micronaut na classe.** As sobrescritas geradas repetem as anotações dos métodos que sobrescrevem, então
o around advice (`@Transactional`, `@Cacheable`, seus próprios bindings `@Around`) continua se aplicando, e o proxy do Micronaut
(uma subclasse `$Intercepted` de `OrderService$Resilient`) fica **em volta** das políticas: o advice roda uma vez para todas
as tentativas. Para transações isso significaria uma transação para todas as tentativas, e depois que uma tentativa que falhou
a marca como rollback-only, uma tentativa posterior bem-sucedida falha ao fazer commit. Por isso um método que tem retry ou hedge e é
`@Transactional` (o do Micronaut, ou o do Jakarta mapeado para ele, com uma propagação que entra em uma transação ou inicia uma)
falha com [`R4C-MN-005`](../errors.md#r4c-mn-005) quando o bean é criado. Corrija declarando a política em uma
interface que o bean implementa (o wrapper fica fora do proxy de transação: uma transação por tentativa), ou
movendo `@Transactional` para outro bean que o método com retry chama. Se uma transação compartilhada é o que você quer,
defina `resilience4cata.micronaut.allow-retry-inside-transaction=true`. `@CircuitBreaker`, `@Timeout`,
`@RateLimiter` e `@Bulkhead` executam a chamada uma vez e não são verificados.

## Interfaces anotadas :id=interfaces

<!-- snippet: micronaut-interface -->
```java
@Retry(maxAttempts = 3)
@Timeout("2s")
public interface StockClient {

    int available(String sku);
}
```

Marque a implementação com `@ResilientBean`, nomeando a interface:

<!-- snippet: micronaut-interface-bean -->
```java
@Singleton
@ResilientBean(StockClient.class) // the bean is replaced by StockClient$Resilient
public class HttpStockClient implements StockClient {

    @Override
    public int available(String sku) {
        return 42; // an HTTP call in a real application
    }
}
```

Quando o Micronaut cria o bean, um `BeanCreatedEventListener` o substitui por
`Resilient.of(StockClient.class, bean, registry)`. Injete a interface:

<!-- snippet: micronaut-inject-interface -->
```java
@Singleton
public class StockReport {

    private final StockClient stock; // the interface: the bean is StockClient$Resilient

    public StockReport(StockClient stock) {
        this.stock = stock;
    }

    public String line(String sku) {
        return sku + ": " + stock.available(sku);
    }
}
```

- `@ResilientBean(StockClient.class)` também limita os tipos do bean a `StockClient` (ele define
  `@Bean(typed = StockClient.class)`), porque o wrapper implementa apenas a interface: injetar
  `HttpStockClient` não encontra nenhum bean. Expô-lo como outros tipos faz a inicialização falhar com
  [`R4C-MN-001`](../errors.md#r4c-mn-001), e nomear uma interface que o bean não implementa, com
  [`R4C-MN-002`](../errors.md#r4c-mn-002).
- O wrapper substitui o bean como o Micronaut o construiu, proxy de AOP incluído, então o advice do Micronaut em
  `HttpStockClient` roda **dentro** das políticas: um método `@Transactional` com retry recebe uma nova transação por
  tentativa.
- As chamadas em `this` dentro de `HttpStockClient` não são protegidas (o wrapper está fora do objeto).
- Use `@Singleton`, `@Prototype` ou `@Context`. Os escopos de que o Micronaut cria proxies (`@Refreshable`, `@RequestScope`,
  `@ThreadLocal`) fazem a inicialização falhar com [`R4C-MN-003`](../errors.md#r4c-mn-003).
- Toda definição `@ResilientBean` é verificada quando o contexto inicia, então esses erros param a inicialização mesmo
  para beans criados depois. Por que um marcador e não um envolvimento automático: é explícito, e não precisa procurar classes para
  cada bean.

### Clientes HTTP declarativos :id=declarative-clients

O Micronaut gera a implementação de uma interface `@Client` declarativa, então as políticas vão na própria
interface, e `@ResilientBean` nomeia o tipo da própria interface:

<!-- snippet: micronaut-declarative-client -->
```java
@Client("/")
@ResilientBean(GreetingClient.class)
public interface GreetingClient {

    @Get("/usability/greeting")
    @Retry(maxAttempts = 3)
    String greeting();
}
```

Injete `GreetingClient` como de costume: o bean é `GreetingClient$Resilient`, em volta do cliente que o Micronaut
gerou. No Micronaut 4, adicione `@Bean(typed = GreetingClient.class)` ao lado de `@ResilientBean`, como em todo
`@ResilientBean` ([Micronaut 4](#micronaut-4)).

## Beans reativos :id=reactive

Os métodos de beans que retornam `Mono` ou `Flux` do Reactor são protegidos da mesma forma, com `resilience4cata-reactor` no class path (ele não faz parte de `resilience4cata-all`: [instalação](../start/installation.md)). Cada inscrição é uma chamada através das políticas; para um `Flux`, o retry e o fallback atuam apenas antes do primeiro elemento, e `@Timeout` é o tempo sem nenhum elemento ([Project Reactor](reactor.md)).

<!-- snippet: micronaut-reactive -->
```java
@Singleton
public class PriceService {

    private final PriceBackend backend;

    public PriceService(PriceBackend backend) {
        this.backend = backend;
    }

    @Retry(maxAttempts = 3, delay = "10ms")
    @Timeout("2s")
    public Mono<Integer> price(String sku) {
        return backend.price(sku);
    }

    @Retry(maxAttempts = 3, delay = "10ms")
    @Timeout("2s")                                  // to the first element, and between two
    @Fallback(method = "noTicks")
    public Flux<Integer> ticks(String sku) {
        return backend.ticks(sku);
    }

    protected Flux<Integer> noTicks(String sku) {
        return Flux.empty();
    }
}
```

Em um controller, retorne o `Mono` do bean como está. O Micronaut escreve server-sent events a partir de `Event<T>`, então mapeie os elementos de um `Flux` para eventos:

<!-- snippet: micronaut-reactive-endpoint -->
```java
@Get(uri = "/ticks/{sku}", produces = MediaType.TEXT_EVENT_STREAM)
Flux<Event<String>> ticks(String sku) {
    return quotes.ticks(sku).map(Event::of);   // Micronaut frames server-sent events from Event<T>
}
```

- **Uma falha de um `Mono`** passa pelos handlers `@Error` do controller como qualquer outra (um `CallTimeoutException` mapeado para 504, por exemplo). Um stream de server-sent events que falha antes do seu primeiro evento é respondido com 500 pelo Micronaut, quaisquer que sejam os handlers; depois do primeiro evento a resposta já começou, então uma falha encerra o stream.
- **Um cliente que se desconecta** cancela uma chamada `Mono`, ou um stream que já enviou um evento, através de todas as políticas: o `Mono` ou o `Flux` do delegate é cancelado e o bulkhead libera sua vaga. Antes do primeiro evento de um stream o Micronaut não percebe a desconexão, então a chamada continua até o seu `@Timeout`: dê um aos métodos de streaming.

Um `@Transactional` do Micronaut em volta de um método `Mono` ou `Flux` com retry de uma classe anotada faz a inicialização falhar, como para os outros métodos ([R4C-MN-005](../errors.md#r4c-mn-005)).

## Cada recurso, do jeito do Micronaut :id=features

Cada política aparece aqui em um bean do jeito que uma aplicação Micronaut o escreveria: uma classe anotada compilada
com `-Ar4c.inject=micronaut` ([classes anotadas](#classes)), ou uma interface anotada cuja implementação é marcada com
`@ResilientBean` ([interfaces anotadas](#interfaces)). As instâncias são ajustadas no `application.yml` sob
`resilience4cata.instances.<id>` ([configuração](#configuration)), e cada uma aparece nas métricas, no health indicator
e no endpoint `/resilience4cata` ([gerenciamento](#management)). A lista completa de atributos está na página de cada
política. Nos snippets, `RemoteApi` representa o seu cliente HTTP.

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
método repetido chama, ou declare o retry em uma interface ([classes anotadas](#classes)).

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
`r4c.circuitbreaker.transitions` o acompanham ([gerenciamento](#management)).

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
([Clientes HTTP declarativos](#declarative-clients)).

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
dentro das chaves YAML ([configuração](#configuration)).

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
com singletons preguiçosos as suas chaves só são verificadas nesse momento ([configuração](#configuration)).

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
events que falha antes do primeiro evento recebe 500, sejam quais forem os handlers ([beans reativos](#reactive)). Nos
testes, o bean `ManualClock` ([testes](#testing)) conduz as pausas do retry, os períodos do rate limiter, os timeouts e
os hedges sem dormir.

## Configuração :id=configuration

As políticas leem a configuração da aplicação sob `resilience4cata`, com as chaves da
[referência de configuração](../reference/configuration.md) em kebab-case ou camelCase:

<!-- snippet: micronaut-yaml -->
```yaml
resilience4cata:
  defaults:
    retry:
      delay: 50ms
    circuit-breaker:
      minimum-calls: 20
  configs:
    slow:
      retry.delay: 500ms
  instances:
    orders:
      circuit-breaker.failure-rate-threshold: 25
    '"dev.resilience4cata.micronaut.guide.StockClient#available(java.lang.String)"':
      timeout.value: 3s
```

- **Ids de instância** com algo além de letras, dígitos, `_` e `-` (o derivado `<type>#<method>(<parameter types>)`)
  contêm pontos, que o Micronaut leria como aninhamento: escreva o id entre aspas duplas dentro da chave YAML, como
  acima (`'"com.acme.StockClient#available(java.lang.String)"'`), ou dê um `name` à política.
- **Listas** (`retry-on`, `abort-on`, `record-on`, `ignore-on`) podem ser listas YAML ou valores separados por vírgula.
- **Placeholders** (`${…}`) são resolvidos.
- **A precedência é a do Micronaut**: linha de comando acima de propriedades de sistema acima de variáveis de ambiente acima de
  `application-<environment>.yml` acima de `application.yml`. As variáveis de ambiente usam os
  [nomes `R4C_` ou `RESILIENCE4CATA_`](configuration.md) de `resilience4cata-config`, lidos como estão em vez de
  passar pelo mapeamento do Micronaut. Um arquivo `resilience4cata.properties` no class path continua sendo lido, abaixo de todos
  eles.
- **Ambientes**: os do Micronaut (`application-prod.yml`) são o caminho natural; as próprias chaves
  `profiles.<name>.*` do resilience4cata também continuam funcionando, separadamente.
- A configuração é lida uma vez, na inicialização, como em todo o resto do resilience4cata: não há refresh, e os
  beans não são `@Refreshable`.

**Validação na inicialização.** A configuração e o registry são beans `@Context`, então uma chave desconhecida ou um valor
inválido para a inicialização com todos os problemas de uma vez, nomeando o arquivo onde foi definido (o Micronaut não guarda números
de linha):

```text
Bean definition [dev.resilience4cata.config.ResilienceConfig] could not be loaded: Error instantiating bean of type [dev.resilience4cata.config.ResilienceConfig]

Message: Invalid resilience4cata configuration (2 problems):
  [R4C-CFG-001] unknown key 'resilience4cata.defaults.retry.max-atempts' (application.yml): ... Did you mean 'resilience4cata.defaults.retry.max-attempts'?
  [R4C-CFG-002] invalid value 'soon' for 'resilience4cata.defaults.retry.delay' (application.yml): ...
```

Na inicialização, cada chave `resilience4cata.instances.<id>.*` deve corresponder a uma instância de política
([`R4C-CFG-013`](../errors.md#r4c-cfg-013)). O Micronaut cria singletons de forma preguiçosa por padrão, então as instâncias da
maioria dos beans ainda não existem nesse momento: uma chave sem correspondência é apenas registrada como aviso, que pode ser um alarme falso. Quando
o contexto cria seus singletons de forma antecipada (`eagerInitSingletons(true)`), as instâncias dos singletons existem e uma
chave sem correspondência para a inicialização, a menos que a aplicação tenha beans protegidos que não são singletons
(`@Prototype`, `@Refreshable`, escopo de requisição), cujas instâncias aparecem quando são criados: então continua sendo um
aviso. `resilience4cata.micronaut.verify-instances` (`fail`, `warn`, `off`) sobrescreve tudo isso.

## Personalizando o registry :id=beans

Personalize o builder do registry do jeito do Micronaut, com um `BeanCreatedEventListener`, por exemplo uma config nomeada
no código:

<!-- snippet: micronaut-customizer -->
```java
@Singleton
BeanCreatedEventListener<ResilienceRegistry.Builder> slowBackends() {
    return event -> event.getBean().retry("slow", retry -> retry.maxAttempts(5).delay(Duration.ofSeconds(1)));
}
```

Os listeners rodam em `@Order`, antes da configuração, então a configuração vence: `configs.slow.retry.delay` acima
sobrescreve o delay do listener e mantém seu `maxAttempts`. Uma chave `defaults.<policy>.*` substitui o
`<policy>Defaults(...)` de um listener para essa política.

Todo bean `EventListener` é registrado para o tipo de evento da sua assinatura genérica (um listener raw recebe todos os
eventos):

<!-- snippet: micronaut-listener -->
```java
@Singleton
EventListener<CircuitBreakerEvent.StateTransition> breakerAlerts(Alerts alerts) {
    return transition -> alerts.send(transition.id() + " is now " + transition.to());
}
```

Os listeners rodam na thread que causou o evento ([eventos](observability.md#events)). Um bean listener não pode
depender de um bean protegido: o registry precisa do listener, e o bean protegido precisa do registry.

Um bean `Ticker` (o `ManualClock` do testkit) se torna o relógio do registry. Para construir o registry você mesmo,
declare um bean com `@Replaces(ResilienceRegistry.class)`; o bean `ResilienceConfig` continua lá para aplicar
a configuração com `config.applyTo(builder)`.

## Métricas, health e o endpoint :id=management

- **Métricas**: com `resilience4cata-micrometer` no class path e um bean `MeterRegistry` (de
  `micronaut-micrometer-core`), os [medidores do Micrometer](micrometer.md) são registrados automaticamente. As chamadas
  bem-sucedidas não publicam eventos, então não custam nada.
- **Health**: com `micronaut-management`, o health indicator `resilience4cata` reporta cada circuit breaker
  (estado, taxas de falhas e de chamadas lentas, chamadas na janela). Ele continua **UP** com breakers abertos: um breaker aberto
  é a aplicação se protegendo de uma dependência que falha, não um motivo para reiniciá-la ou tirá-la do
  balanceamento de carga. Liste os breakers que devem torná-lo DOWN (UNKNOWN enquanto half-open) em
  `resilience4cata.micronaut.health.down-when-open` (`*` para todos). Ele não é nem `@Liveness` nem `@Readiness`, então
  conta apenas em `/health`.
- **Endpoint**: `GET /resilience4cata` retorna `registry.snapshot()` como JSON ([seu formato](observability.md#snapshots)), e `GET /resilience4cata/{instance}`
  as políticas de um id de instância. Os últimos eventos são um endpoint separado ([histórico de eventos](#events)). Como os próprios endpoints do Micronaut, ele
  é sensível por padrão: configure-o com `endpoints.resilience4cata.enabled` e
  `endpoints.resilience4cata.sensitive`.
- **Forçar a abertura de um breaker, ou reiniciá-lo**: `POST /resilience4cata/{instance}` com
  `{"circuitBreaker": "force-open"}` chama o `forceOpen()` do breaker, que rejeita toda chamada até um reset, e
  `{"circuitBreaker": "reset"}` o seu `reset()`, que o volta a fechado com a janela vazia. A resposta é o snapshot da
  instância depois da mudança: 404 quando nenhum circuit breaker tem esse id, 400 para outro valor. Como a operação
  de escrita do endpoint `loggers` do Micronaut, ela continua sensível quando as leituras não são, até que
  `endpoints.resilience4cata.write-sensitive` seja `false`.

### Histórico de eventos :id=events

A partir da 1.4.0, `resilience4cata.micronaut.events.buffer-size` acima de 0 guarda os últimos eventos de cada id de
instância num bean [`EventHistory`](observability.md#history) e acrescenta o endpoint `resilience4cataevents`:
`GET /resilience4cataevents` retorna os eventos de todas as instâncias e `GET /resilience4cataevents/{instance}` os
de uma, do mais antigo ao mais recente (404 quando nenhuma política tem esse id). Como o endpoint `resilience4cata`,
ele é sensível por padrão.

```yaml
resilience4cata:
  micronaut:
    events:
      buffer-size: 50
endpoints:
  resilience4cataevents:
    sensitive: false
```

Cada evento tem o seu `id`, `type` (`Retry.Retrying`, `CircuitBreaker.StateTransition`, …), `time` e campos
([o JSON](observability.md#history)). O padrão, 0, não guarda nada e não tem endpoint, porque o histórico faz toda
rejeição, retry e fallback alocar o seu evento e guarda as falhas que ele contém
([custo e memória](observability.md#history)). Um valor que não é um número de 0 ou mais faz a inicialização falhar
([`R4C-MN-006`](../errors.md#r4c-mn-006)). O histórico usa o bean `Ticker` da aplicação quando existe um. Um registry
seu (`@Replaces(ResilienceRegistry.class)`) construído a partir do `ResilienceRegistry.Builder` injetado o chama; um
construído com `ResilienceRegistry.builder()` precisa registrá-lo (`.listen(ResilienceEvent.class, history)`), senão o
endpoint fica vazio, e a inicialização registra um aviso.

### OpenTelemetry :id=opentelemetry

O módulo faz o bind apenas do Micrometer. Para exportar as [métricas do OpenTelemetry](opentelemetry.md) em vez disso, adicione
`dev.resilience4cata:resilience4cata-opentelemetry` e estes beans a uma `@Factory`, ao lado do seu bean
`OpenTelemetry`:

<!-- snippet: micronaut-opentelemetry -->
```java
@Singleton
@Bean(preDestroy = "close")
OpenTelemetryMetrics resilienceMetrics(OpenTelemetry openTelemetry) {
    return OpenTelemetryMetrics.create(openTelemetry);
}

@Singleton
BeanCreatedEventListener<ResilienceRegistry.Builder> resilienceCounters(OpenTelemetryMetrics metrics) {
    return event -> metrics.register(event.getBean()); // the counters' listener, before the registry is built
}

@Singleton
BeanCreatedEventListener<ResilienceRegistry> resilienceGauges(OpenTelemetryMetrics metrics) {
    return event -> {
        metrics.bindTo(event.getBean()); // the gauges, read at each collection
        return event.getBean();
    };
}
```

O primeiro listener registra o listener dos contadores no builder antes de o registry ser construído, o segundo faz o bind
dos gauges quando o registry é criado, e `preDestroy = "close"` remove os gauges quando o contexto para.
Com o Micrometer também no class path, defina `resilience4cata.micronaut.metrics.enabled=false` para que os eventos não
sejam contados duas vezes.

## Chaves de ativação :id=switches

| Propriedade | Padrão | Efeito |
|---|---|---|
| `resilience4cata.micronaut.verify-instances` | `warn` (`fail` com singletons antecipados) | `fail`, `warn` ou `off` para chaves de instância que não correspondem a nenhuma instância na inicialização |
| `resilience4cata.micronaut.exclude` | vazio | Nomes de classe totalmente qualificados de beans a deixar de lado: não são envolvidos, e R4C-MN-004 e R4C-MN-005 não são verificados. Ao contrário do `exclude` do Spring e do Quarkus, ele não consegue impedir que uma classe anotada seja substituída por sua subclasse gerada quando é compilada com `-Ar4c.inject=micronaut` (o Micronaut escolhe as definições de bean antes de ler a configuração). Para executar uma classe sem suas políticas em qualquer framework, desligue-as: `resilience4cata.instances.<id>.<policy>.enabled=false` |
| `resilience4cata.micronaut.allow-retry-inside-transaction` | `false` | Permite `@Retry`/`@Hedge` em métodos transacionais de classes anotadas (uma transação para todas as tentativas) em vez de falhar com R4C-MN-005 |
| `resilience4cata.micronaut.allow-missing-processor` | `false` | Cria um bean de uma classe anotada que não tem subclasse gerada (suas políticas não rodam) em vez de falhar com R4C-MN-007 |
| `resilience4cata.micronaut.health.enabled` | `true` | O health indicator |
| `resilience4cata.micronaut.health.down-when-open` | vazio | Ids de breakers (ou `*`) que tornam o health DOWN enquanto abertos |
| `resilience4cata.micronaut.metrics.enabled` | `true` | Registra os medidores do Micrometer |
| `resilience4cata.micronaut.context-propagation.enabled` | `true` | Leva o `PropagatedContext` do Micronaut ao trabalho que as policies iniciam em outra thread ([contexto](async.md#context-frameworks)) |

## Testes :id=testing

Dê ao contexto de teste um bean `ManualClock`: as pausas do retry, as esperas do bulkhead e do rate limiter e os timeouts o seguem,
então um teste nunca dorme ([guia de testes](testing.md)).

<!-- snippet: micronaut-test-clock -->
```java
@Factory
public class Clocks {

    @Singleton
    ManualClock manualClock() {
        return new ManualClock(); // retry pauses, waits and timeouts follow it instead of the system clock
    }
}
```

<!-- snippet: micronaut-test -->
```java
@Inject
OrderService orders;

@Inject
ManualClock clock; // the @Factory above, in src/test

@Inject
OrderRepository repository; // fails the first loads it is told to

@Test
void retriesWithoutSleeping() {
    repository.failures.set(2);

    assertThat(orders.find("42")).isEqualTo(new Order("42"));
    assertThat(clock.elapsed()).isPositive(); // the two pauses, taken on the manual clock
}
```

A classe de teste é anotada com `@MicronautTest` (de `micronaut-test-junit5`).

## Native images :id=native

Nada a adicionar para o resilience4cata:

- o processador de anotações escreve metadados de alcançabilidade do GraalVM para cada classe gerada
  (`META-INF/native-image/dev.resilience4cata.generated/…`), o que cobre `Resilient.of` para os beans
  `@ResilientBean`;
- com `-Ar4c.inject=micronaut`, as próprias definições de bean do Micronaut criam as subclasses geradas, sem
  reflexão;
- o endpoint serve `ResilienceSnapshot.toMap()`, que o core constrói sem reflexão.

O CI do projeto constrói uma native image GraalVM 25 de uma pequena aplicação (uma classe anotada, uma interface `@ResilientBean`
com fallback, configuração YAML, health, métricas do Micrometer e o endpoint sobre Netty, e métodos `Mono` e
`Flux` dos dois estilos) com o plugin Gradle do GraalVM e o processador de anotações `micronaut-graal` do Micronaut,
e roda seus testes dentro da imagem. Construa a sua com o plugin Gradle ou Maven do Micronaut, que também coloca
`application.yml` na imagem. As classes de exceção nomeadas na configuração externa (`retry-on: com.acme.Busy`) são
carregadas pelo nome: nomeie-as nas anotações, ou registre-as para reflexão. A
verificação de retry dentro de transação (`R4C-MN-005`) lê arquivos de classe, então uma native image a pula: ela roda no build e
nos testes na JVM. Server-sent events em uma native image precisam de uma entrada de reflexão que falta nos metadados do Netty, sem relação
com o resilience4cata: a primeira resposta chunked falhou com `Can't find '[touch]' in io.netty.util.ReferenceCountUtil`
até a aplicação registrar os métodos declarados dessa classe (`"allDeclaredMethods": true` no seu
`reachability-metadata.json`).

> [!MEASURED]
> Na native image dessa aplicação, o resilience4cata adiciona 1.9 MB de imagem, 5 ms de inicialização (32 ms contra 27 ms até
> a primeira requisição respondida) e 3–5 MB de RSS ([Footprint da native image](../benchmarks.md#native-footprint)).

## Custo por chamada :id=cost

Um bean de uma classe anotada é a sua subclasse gerada, e uma interface anotada é alcançada pelo seu wrapper gerado:
nenhum interceptador roda na chamada.

> [!MEASURED]
> AWS `c7g.xlarge` (Graviton3), JDK 25, Micronaut 5.2.2, resilience4cata 0.13.0 contra os interceptadores do
> resilience4j-micronaut 2.4.0 com configuração equivalente, nanossegundos por chamada com 1 / 4 threads.
> O resilience4cata aloca 0 B em todas as linhas. De
> [Beans de frameworks e uma comparação completa (2026-11-01)](../benchmarks.md#frameworks).

| Chamada | resilience4cata | resilience4j-micronaut |
|---|---:|---:|
| Retry, a primeira tentativa tem sucesso | 1.1 / 1.0 | 104.8 / 100.4 |
| Circuit breaker | 1.5 / 1.5 | 304.5 / 1500.7 |
| Bulkhead | 20.7 / 279.9 | 490.2 / 2797.8 |
| Retry, breaker, rate limiter e bulkhead | 62.1 / 268.2 | 1117.9 / 3474.8 |

Os próprios `@Retryable` e `@CircuitBreaker` do Micronaut, medidos na mesma execução, custam de 1,0 a 1,8 µs e de 2,3
a 3,6 KB por chamada.

## Limites :id=limits

- O Micronaut tem seus próprios `@Retryable`, `@CircuitBreaker` e `@Fallback` em `io.micronaut.retry.annotation`: verifique
  os imports, uma IDE pode escolher o errado. Não os combine com os do resilience4cata em um mesmo método.
- Interfaces anotadas: injete a interface; as chamadas em `this` dentro da implementação não são protegidas; uma
  interface anotada por `@ResilientBean`.
- As classes anotadas precisam de `-Ar4c.inject=micronaut` para serem criadas pelo Micronaut, ou de uma factory. Apenas a própria
  definição de bean da classe fica de fora: os beans de subclasses, os beans da classe vindos de métodos `@Factory` e o `@MockBean` de um teste
  continuam. Classes `@Factory` não podem ser anotadas.
- Mantenha as políticas fora das classes de configuração (`@ConfigurationProperties`, `@EachProperty`). O processador do Micronaut escreve
  seus metadados de configuração uma vez por rodada de compilação, e ele vê a subclasse gerada uma rodada depois, então
  avisa `Error occurred writing configuration metadata`, o que faz um build com `-Werror` falhar. Coloque a configuração em sua
  própria classe e as políticas em um bean que a recebe: `@EachBean(BackendConfig.class)` dá um bean protegido
  por entrada `@EachProperty`.
- Com classes anotadas, a AOP do Micronaut roda fora das políticas; um método transacional com retry ou hedge falha
  ([`R4C-MN-005`](../errors.md#r4c-mn-005)) a menos que seja permitido.
- Os métodos que o construtor chama em `this` rodam antes de as políticas serem configuradas
  ([classes anotadas](annotated-classes.md)).
- A única operação de escrita do endpoint é a de um breaker (`force-open`, `reset`); nenhum refresh da configuração. O
  [histórico de eventos](#events) fica desligado por padrão. Micronaut 4 e Java 21: [Micronaut 4](#micronaut-4).

**Comparado com `micronaut-retry` e resilience4j-micronaut.** Ambos funcionam através da AOP `@Around` do Micronaut: toda
chamada com advice passa por uma cadeia de interceptadores de método em tempo de execução, e a configuração é buscada por método.
As políticas do resilience4cata são código gerado que o Micronaut apenas instancia. [Custo por chamada](#cost) as
compara com o resilience4j-micronaut e com as anotações do próprio Micronaut.
