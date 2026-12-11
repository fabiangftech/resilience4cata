# Spring Boot

Use o resilience4cata em uma aplicação Spring Boot 4: beans anotados são protegidos pelo código gerado, o
registry é configurado a partir do `application.yml`, e o Actuator ganha um health indicator, um endpoint e métricas.

O módulo `resilience4cata-spring` (disponível desde 0.4.0) é uma auto-configuração do Spring Boot. Ele não adiciona
nada ao caminho da chamada: não há proxies, aspectos nem interceptors. Um bean protegido *é* a classe que o
annotation processor gerou, então uma chamada custa o que custaria sem o Spring.

**Requisitos:** Spring Boot 4.1 ou mais recente (testado na 4.1.0, a mais antiga suportada, e na versão 4.1
mais recente) e Java 21. Para o Spring Boot 3.5, veja [Spring Boot 3](#spring-boot-3).

## Instalação :id=install

Adicione o módulo e, como em qualquer uso das anotações, o annotation processor
([instalação](../start/installation.md)). O módulo traz `resilience4cata-core` e
`resilience4cata-config`.

<!-- tabs:start -->

#### **Gradle**

```groovy
dependencies {
    implementation platform('dev.resilience4cata:resilience4cata-bom:1.3.0')
    annotationProcessor platform('dev.resilience4cata:resilience4cata-bom:1.3.0')

    implementation 'dev.resilience4cata:resilience4cata-spring'
    compileOnly 'dev.resilience4cata:resilience4cata-annotations'
    annotationProcessor 'dev.resilience4cata:resilience4cata-processor'

    implementation 'dev.resilience4cata:resilience4cata-micrometer'   // optional: metrics
    testImplementation 'dev.resilience4cata:resilience4cata-testkit'  // optional: ManualClock
}
```

#### **Gradle (Kotlin)**

```kotlin
dependencies {
    val r4cBom = platform("dev.resilience4cata:resilience4cata-bom:1.3.0")
    implementation(r4cBom)
    annotationProcessor(r4cBom)

    implementation("dev.resilience4cata:resilience4cata-spring")
    compileOnly("dev.resilience4cata:resilience4cata-annotations")
    annotationProcessor("dev.resilience4cata:resilience4cata-processor")

    implementation("dev.resilience4cata:resilience4cata-micrometer")   // optional: metrics
    testImplementation("dev.resilience4cata:resilience4cata-testkit")  // optional: ManualClock
}
```

#### **Maven**

```xml
<!-- with resilience4cata-bom imported in <dependencyManagement> -->
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-spring</artifactId>
</dependency>
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-annotations</artifactId>
  <scope>provided</scope>
</dependency>

<!-- in the maven-compiler-plugin configuration -->
<annotationProcessorPaths>
  <path>
    <groupId>dev.resilience4cata</groupId>
    <artifactId>resilience4cata-processor</artifactId>
    <version>1.3.0</version>
  </path>
  <!-- annotationProcessorPaths replaces discovery: list the other processors you use too,
       for example Spring Boot's configuration processor if you have @ConfigurationProperties.
       Its version comes from Spring Boot's dependency management (maven-compiler-plugin 3.12+;
       older versions of the plugin need a <version>). -->
  <path>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-configuration-processor</artifactId>
  </path>
</annotationProcessorPaths>
```

<!-- tabs:end -->

> Sem o annotation processor nada é gerado, então a inicialização falha com
> [`R4C-SPR-006`](../errors.md#r4c-spr-006): um bean cuja classe ou interface tem anotações do resilience4cata mas nenhuma
> classe gerada rodaria sem proteção. A verificação lê os class files dos tipos dos beans (as anotações têm
> retenção `CLASS`). Para uma native image ela roda durante o processamento AOT do Spring, no build, que falha do
> mesmo jeito (a partir da 1.2.0); a imagem em si não consegue ler class files.
> `resilience4cata.spring.allow-missing-processor=true` a desliga.

### Spring Boot 3 :id=spring-boot-3

Para uma aplicação Spring Boot 3.5, dependa de `resilience4cata-spring-boot3` (desde a 1.3.0) em vez de
`resilience4cata-spring`; a BOM gerencia os dois. É a mesma auto-configuração, compilada a partir das mesmas fontes
para o Spring Boot 3.5 e o Java 21, então tudo neste guia vale igual: os mesmos pacotes, propriedades, beans,
códigos de erro e endpoint. O indicador de saúde é o do Spring Boot 3 (`spring-boot-actuator`), e o Spring Boot 3 não tem
grupos de serviços HTTP: crie você mesmo os clientes `@HttpExchange` ([Clientes de serviço HTTP](#http-service-clients)).
Coloque só um dos dois módulos no classpath.

```groovy
implementation 'dev.resilience4cata:resilience4cata-spring-boot3'   // in place of resilience4cata-spring
```

É testado no Spring Boot 3.5.0, o mais antigo suportado, e na versão 3.5 mais recente, com os próprios testes do
módulo do Spring Boot 4, e a CI do projeto roda os cenários compartilhados de imagem nativa numa aplicação Spring
Boot 3.

## Classes anotadas :id=classes

Anote a própria classe. Este é o estilo recomendado no Spring:

<!-- snippet: spring-class -->
```java
@Service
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

O processor gera `OrderService$Resilient extends OrderService`, e a integração faz o Spring
instanciá-la sempre que uma bean definition nomeia `OrderService` (component scanning, `@Import`,
`registerBean`). Assim:

- o bean continua sendo um `OrderService`: ele é injetado pela sua classe, suas interfaces, `@Qualifier`, `List<…>`, e
  mantém seu nome, escopo e `@Primary` (no escopo de request ou de sessão, cada request ou sessão recebe sua própria
  instância da classe gerada, e todas compartilham as policies nomeadas);
- chamadas em `this` (`findAgain` chamando `find`) passam pelas policies, ao contrário do Spring AOP e do próprio
  `@Retryable` do Spring;
- a injeção por construtor funciona como antes: os construtores gerados recebem o `ResilienceRegistry` (injetado por
  tipo) seguido dos parâmetros originais, com seus nomes e anotações (`@Autowired` em um de vários
  construtores, `@Qualifier`, `@Value`; veja [classes anotadas](annotated-classes.md#constructor-injection)).
  A injeção por campo e por setter e o `@PostConstruct` são herdados.

Um método `@Bean` que devolve `new OrderService(...)` produziria um bean sem proteção, então a inicialização falha
com [`R4C-SPR-001`](../errors.md#r4c-spr-001): registre a classe em vez disso, ou devolva
`new OrderService$Resilient(registry, ...)` a partir do método.

**Proxies sobre a classe.** A classe gerada não é `final`, então o Spring ainda pode colocar um proxy baseado em classe
em volta dela (`@Transactional`, `@Cacheable`, `@Async`, beans com escopo). O proxy fica fora das policies. Para
transações, isso significaria uma única transação para todas as tentativas, e depois que uma tentativa falha a marca
como rollback-only, uma tentativa posterior bem-sucedida falha ao fazer commit com `UnexpectedRollbackException`. Por isso, um método que
tem retry ou hedge e é transacional ao mesmo tempo (`@Transactional` do Spring ou do Jakarta, com uma propagação que
se junta a uma transação ou inicia uma) **interrompe a inicialização** com [`R4C-SPR-004`](../errors.md#r4c-spr-004). Corrija
declarando a policy em uma interface que o bean implementa (o wrapper da interface fica fora do
proxy de transação: uma transação por tentativa), ou movendo o `@Transactional` para outro bean que o
método com retry chama. Se uma única transação compartilhada é o que você quer, defina
`resilience4cata.spring.allow-retry-inside-transaction=true`. `@CircuitBreaker`, `@Timeout`, `@RateLimiter`
e `@Bulkhead` executam a chamada uma vez e não são verificados. O override gerado repete as anotações do
método que ele sobrescreve, então um `@Transactional` do Jakarta no nível do método (que o Spring lê apenas no método invocado)
se aplica e é verificado como o do Spring.

## Interfaces anotadas :id=interfaces

<!-- snippet: spring-interface -->
```java
@Retry(maxAttempts = 3)
@Timeout("2s")
public interface StockClient {

    int available(String sku);
}
```

<!-- snippet: spring-interface-bean -->
```java
@Component
public class HttpStockClient implements StockClient {

    @Override
    public int available(String sku) {
        return 42; // an HTTP call in a real application
    }
}
```

Um bean que implementa uma interface anotada é substituído, uma vez inicializado, por
`Resilient.of(StockClient.class, bean, registry)`. Injete a interface:

<!-- snippet: spring-inject-interface -->
```java
@Component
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

- O tipo do bean passa a ser o wrapper, que implementa apenas `StockClient`: injetar `HttpStockClient` falha,
  como com proxies JDK, e o relatório de inicialização diz para injetar a interface.
- O wrapper é aplicado depois de todos os outros post-processors, então ele envolve os proxies deles: uma chamada com retry através de um
  proxy `@Transactional` recebe uma nova transação por tentativa.
- Chamadas em `this` dentro de `HttpStockClient` não são protegidas (o wrapper fica fora do objeto).
- Um bean com escopo de request ou de sessão é envolvido uma vez, em volta do seu scoped proxy: cada chamada chega à
  instância do request ou da sessão atual.
- Um bean que implementa duas interfaces anotadas, sem que nenhuma estenda a outra, faz a inicialização falhar com
  [`R4C-SPR-003`](../errors.md#r4c-spr-003). Um bean que já é uma classe gerada (um método `@Bean` que
  devolve `Resilient.of(...)` ele mesmo) é deixado como está.
- Um bean do qual um `BeanPostProcessor` da aplicação depende é criado antes que o post-processor do wrapper
  exista, então ficaria sem envolver: a inicialização falha com [`R4C-SPR-005`](../errors.md#r4c-spr-005). Injete-o
  nesse post-processor através de `ObjectProvider<StockClient>` ou `@Lazy`. Classes anotadas não são afetadas.

### Clientes de serviço HTTP :id=http-service-clients

Um cliente de serviço HTTP do Spring (`@HttpExchange`, registrado com `@ImportHttpServices`) é uma interface
anotada cuja implementação o Spring cria como um proxy. Coloque as políticas na interface: o proxy é um bean que a
implementa, então é envolvido como qualquer outro.

<!-- snippet: spring-http-service -->
```java
@HttpExchange("/prices")
public interface PriceService {

    @GetExchange("/{sku}")
    @Retry(maxAttempts = 3, delay = "0", retryOn = {HttpServerErrorException.class, ResourceAccessException.class})
    @CircuitBreaker(windowSize = 4, minimumCalls = 4, failureRateThreshold = 50, waitInOpen = "1h",
            recordOn = {HttpServerErrorException.class, ResourceAccessException.class})
    @Timeout("3s") // generous: the first request starts a cold client and server
    @Fallback(method = "fallback")
    String price(@PathVariable String sku);

    /** The backend could not be reached, even after the retries. */
    default String fallback(String sku, ResourceAccessException unreachable) {
        return "unknown";
    }

    /** The breaker is open. */
    default String fallback(String sku, CallNotPermittedException open) {
        return "breaker open";
    }
}
```

<!-- snippet: spring-http-service-import -->
```java
@Configuration(proxyBeanMethods = false)
@ImportHttpServices(group = "prices", types = PriceService.class)
static class Clients {
}
```

- O `RestClient` lança `HttpServerErrorException` para uma resposta 5xx e `ResourceAccessException` para um erro de
  E/S ou um timeout de leitura: essas são repetidas e são falhas para o breaker. Uma resposta 4xx
  (`HttpClientErrorException`) não é nenhuma das duas coisas.
- Os fallbacks são métodos default da interface; a classe gerada os chama pelo proxy do Spring.

No Spring Boot 3, que não tem grupos de serviços HTTP (`@ImportHttpServices`), ou para construir você mesmo o
cliente, crie-o com `HttpServiceProxyFactory` e declare-o como bean: ele é envolvido do mesmo jeito.

<!-- snippet: spring-http-service-proxy-factory -->
```java
@Configuration(proxyBeanMethods = false)
static class Clients {

    @Bean
    PriceService priceService(Environment environment) {
        RestClient rest = RestClient.create(environment.getRequiredProperty("prices.url"));
        return HttpServiceProxyFactory.builderFor(RestClientAdapter.create(rest)).build()
                .createClient(PriceService.class);
    }
}
```

### Spring Cloud OpenFeign :id=openfeign

Uma interface `@FeignClient` funciona do mesmo jeito: o Spring Cloud constrói o proxy do Feign por meio de um
factory bean, e a integração envolve o que o factory bean retorna.

<!-- snippet: spring-openfeign-client -->
```java
@FeignClient(name = "prices", url = "${prices.url}")
public interface PriceClient {

    @GetMapping("/prices/{sku}")
    @Retry(maxAttempts = 3, delay = "0", abortOn = FeignClientException.class)
    @CircuitBreaker(windowSize = 4, minimumCalls = 4, waitInOpen = "1h", ignoreOn = FeignClientException.class)
    @Timeout("3s") // above the client's read timeout (spring.cloud.openfeign.client.config.prices.read-timeout)
    @Fallback(method = "fallback")
    String price(@PathVariable("sku") String sku);

    /** No answer, even after the retries. */
    default String fallback(String sku, RetryableException unreachable) {
        return "unknown";
    }

    /** The breaker is open. */
    default String fallback(String sku, CallNotPermittedException open) {
        return "breaker open";
    }
}
```

<!-- snippet: spring-openfeign-enable -->
```java
@Configuration(proxyBeanMethods = false)
@EnableFeignClients(clients = PriceClient.class)
static class Clients {
}
```

- O Feign lança `FeignClientException` para uma resposta 4xx, `FeignServerException` para uma 5xx e
  `RetryableException` para um erro de E/S ou um timeout de leitura. `abortOn` e `ignoreOn` deixam as respostas 4xx
  fora do retry e do breaker.
- O retryer próprio do Spring Cloud OpenFeign fica desligado a menos que você configure um (`Retryer.NEVER_RETRY`).
  Mantenha-o desligado, ou cada tentativa do `@Retry` repetirá a requisição por conta própria.
- Coloque o timeout de leitura do cliente (`spring.cloud.openfeign.client.config.prices.read-timeout`) abaixo do
  `@Timeout`: assim uma resposta lenta termina como `RetryableException`, é repetida, e o fallback responde depois da
  última tentativa.
- Deixe `spring.cloud.openfeign.circuitbreaker.enabled` desligado, o seu padrão: o breaker do resilience4cata ocupa
  o seu lugar. Com ele ligado, o Spring Cloud CircuitBreaker envolve cada falha em `NoFallbackAvailableException`,
  então `abortOn`, `ignoreOn` e o parâmetro de exceção do fallback deixam de ver as exceções do Feign: uma resposta
  4xx é repetida, e uma resposta lenta chega a quem chamou em vez de ir para o fallback.
- Testado com o Spring Cloud OpenFeign 5.1 no Spring Boot 4.2, e com a 4.3 no Spring Boot 3.5.16 e 3.5.0. Cada
  release train do Spring Cloud suporta uma linha do Spring Boot e verifica isso ao iniciar; nenhum suporta o Spring
  Boot 4.1.
- Numa imagem nativa, deixe `spring.cloud.openfeign.lazy-attributes-resolution` desligado: o processamento AOT do
  Spring Cloud OpenFeign não o suporta. Os atributos do cliente, `url` entre eles, ficam então fixados em tempo de
  build; um `RequestInterceptor` ainda pode mudar o destino em execução (`RequestTemplate.target`). A CI do projeto
  executa um cliente OpenFeign numa imagem nativa do Spring Boot 4.2 ([AOT e native images](#aot)).
- Sem Spring, envolva um cliente Feign com `Resilient.of` ([Feign](http-calls.md#feign)).

## Beans reativos :id=reactive

Beans cujos métodos devolvem `Mono` ou `Flux` do Reactor são protegidos da mesma forma, tanto classes anotadas quanto interfaces, com `resilience4cata-reactor` no class path (ele não faz parte de `resilience4cata-all`: [instalação](../start/installation.md)). Cada assinatura é uma chamada através das policies; para um `Flux`, o retry e o fallback atuam apenas antes do primeiro elemento, e `@Timeout` é o tempo sem elemento ([Project Reactor](reactor.md)).

<!-- snippet: spring-reactive-bean -->
```java
@Retry(name = "ticks", maxAttempts = 3, delay = "5ms", backoff = Backoff.FIXED, jitter = Jitter.NONE)
@Timeout("300ms")
@Bulkhead(name = "ticks", maxConcurrent = 1)
public Flux<String> ticks(String sku) {
    return backend.ticks(sku);
}
```

No WebFlux, devolva o `Mono` ou o `Flux` do bean a partir do controller como ele é; um `Flux` pode ser transmitido como server-sent events:

<!-- snippet: spring-reactive-endpoint -->
```java
@GetMapping(value = "/ticks/{sku}", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
Flux<String> ticks(@PathVariable String sku) {
    return quotes.ticks(sku);   // the bean's Flux as it is: server-sent events
}
```

- **O contexto do Reactor** que um `WebFilter` escreve (tracing, o `ReactiveSecurityContextHolder` do Spring Security, um id de request) chega a cada tentativa e ao fallback.
- **Uma falha antes do primeiro elemento** passa pelos seus `@ExceptionHandler`s como qualquer outra (uma `CallTimeoutException` mapeada para 504, por exemplo). Depois do primeiro elemento de um stream a resposta já começou, então uma falha encerra o stream.
- **Um cliente que se desconecta** cancela a chamada através de cada policy: o `Mono` ou `Flux` do delegate é cancelado e o bulkhead libera sua vaga.
- **Um `@Transactional` reativo** em volta de um método `Mono` ou `Flux` com retry ou hedge de uma classe anotada faz a inicialização falhar, como para outros métodos ([R4C-SPR-004](../errors.md#r4c-spr-004)).

## Cada recurso, do jeito do Spring :id=features

Cada policy desta seção está num bean Spring realista: uma [classe anotada](#classes), com os valores que os
operadores ajustam no `application.yml`, sob `resilience4cata.instances.<name>`. Uma chave ali vence o valor da
anotação (a menos que a anotação diga `locked = true`), então a anotação guarda defaults sensatos e o YAML o que muda
por ambiente; [configuração](#configuration) explica as chaves, os ids e a precedência, e a página de cada policy
lista todos os seus atributos. Todo este código roda nos testes do módulo, numa única aplicação Spring MVC com o YAML
mostrado.

### Retry :id=feature-retry

Faça retry do que pode dar certo na próxima vez. Com o `RestClient` ou o `RestTemplate` do Spring, isso é uma
`ResourceAccessException` (um erro de I/O) ou uma `HttpServerErrorException` (um 5xx), não uma
`HttpClientErrorException` (um 4xx), que só falharia de novo; e só operações que podem ser repetidas com segurança. Um
método com retry de uma classe anotada não pode ser `@Transactional`: todas as tentativas compartilhariam uma
transação, então a inicialização falha com [`R4C-SPR-004`](../errors.md#r4c-spr-004) ([classes anotadas](#classes)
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
`resilience4cata.spring.health.down-when-open` ([actuator](#actuator)). Os defaults (uma janela de 100 chamadas, todas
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
`verify-instances` em [configuração](#configuration).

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

## Configuração :id=configuration

As policies leem as propriedades da aplicação sob `resilience4cata`, com as chaves da
[referência de configuração](../reference/configuration.md) em kebab-case ou camelCase:

<!-- snippet: spring-yaml -->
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
    "[dev.resilience4cata.spring.guide.StockClient#available(java.lang.String)]":
      timeout.value: 3s
```

- **Ids de instância** com algo além de letras, dígitos, `_` e `-` (o derivado `<type>#<method>(<parameter types>)`)
  vão entre colchetes, como o Spring escreve chaves de mapa: `"[com.acme.StockClient#available(java.lang.String)]"` em YAML,
  `resilience4cata.instances[com.acme.StockClient#available(java.lang.String)].timeout.value=3s` em
  `.properties`.
- **Listas** (`retry-on`, `abort-on`, `record-on`, `ignore-on`) podem ser listas YAML ou valores separados por vírgula.
- **Placeholders** (`${…}`) são resolvidos.
- **A precedência é a do Spring**: argumentos de linha de comando e propriedades de teste acima de propriedades de sistema, acima de variáveis
  de ambiente, acima de `application-<profile>.yml`, acima de `application.yml`. As variáveis de ambiente usam os
  [nomes `R4C_` ou `RESILIENCE4CATA_`](configuration.md) do `resilience4cata-config`. Um arquivo
  `resilience4cata.properties` no class path continua sendo lido, abaixo de todos eles.
- **Profiles**: documentos de profile do Spring (`application-prod.yml`, `spring.config.activate.on-profile`) são
  o caminho natural; as próprias chaves `profiles.<name>.*` do resilience4cata também continuam funcionando
  (`resilience4cata.profiles.active: ${spring.profiles.active:}` as une).
- A configuração é lida uma vez, na inicialização, como em todo o resto do resilience4cata: não há refresh.

**Validação na inicialização.** Uma chave desconhecida ou um valor inválido interrompe a inicialização com todos os problemas de uma vez, com
o arquivo e a linha onde foi definido:

```text
***************************
APPLICATION FAILED TO START
***************************

Description:

Invalid resilience4cata configuration (1 problem):

    [R4C-CFG-001] unknown key 'resilience4cata.defaults.retry.max-atempts' (class path resource [application.yml] - 4:20). Did you mean 'resilience4cata.defaults.retry.max-attempts'? ...
```

Uma vez que os singletons existem, toda chave `resilience4cata.instances.<id>.*` deve corresponder a uma instância de policy, ou a
inicialização falha com [`R4C-CFG-013`](../errors.md#r4c-cfg-013). Com beans lazy ou pipelines construídos depois, defina
`resilience4cata.spring.verify-instances=warn` (o padrão com `spring.main.lazy-initialization=true`).

O módulo traz metadados de configuração do Spring Boot para as chaves `defaults` e os switches abaixo, que as IDEs
que os leem usam para completá-los e documentá-los.

## Customizers e listeners :id=beans

Um bean `ResilienceRegistryCustomizer` ajusta o builder do registry, por exemplo uma config nomeada em código:

<!-- snippet: spring-customizer -->
```java
@Bean
ResilienceRegistryCustomizer slowBackends() {
    return builder -> builder.retry("slow", retry -> retry.maxAttempts(5).delay(Duration.ofSeconds(1)));
}
```

Os customizers rodam em `@Order`, antes das propriedades, então as propriedades prevalecem: `configs.slow.retry.delay` acima
sobrescreve o delay do customizer e mantém seu `maxAttempts`. Uma chave `defaults.<policy>.*` substitui o
`<policy>Defaults(...)` de um customizer para essa policy.

Todo bean `EventListener` é registrado para o tipo de evento da sua assinatura genérica (um listener raw recebe todos os
eventos):

<!-- snippet: spring-listener -->
```java
@Bean
EventListener<CircuitBreakerEvent.StateTransition> breakerAlerts(Alerts alerts) {
    return transition -> alerts.send(transition.id() + " is now " + transition.to());
}
```

Os listeners rodam na thread que causou o evento ([eventos](observability.md#events)). Um bean listener não deve
depender de um bean protegido: o registry precisa do listener, e o bean protegido precisa do registry.

Um bean `Ticker` (o `ManualClock` do testkit) se torna o relógio do registry. Uma aplicação que define seu próprio
bean `ResilienceRegistry` substitui o auto-configurado (customizers e beans listener então não são
aplicados); o bean `ResilienceConfig` continua lá para construí-lo com `config.applyTo(builder)`.

## Métricas, health e o endpoint :id=actuator

- **Métricas**: com `resilience4cata-micrometer` no class path e um bean `MeterRegistry` (o do Spring Boot
  Actuator), os [meters do Micrometer](micrometer.md) são registrados automaticamente. Chamadas bem-sucedidas não publicam
  eventos, então não custam nada. Não há observações por chamada (`ObservationRegistry`): uma por chamada
  alocaria e leria o relógio em cada sucesso.
- **Health**: o health indicator `resilience4cata` reporta cada circuit breaker (estado, taxas de falha e de chamadas
  lentas, chamadas na janela). Ele fica **UP** com breakers abertos: um breaker aberto é a aplicação se protegendo
  de uma dependência com falhas, não um motivo para reiniciá-la ou tirá-la do balanceamento de carga. Liste os
  breakers que devem deixá-lo DOWN (UNKNOWN enquanto half-open) em
  `resilience4cata.spring.health.down-when-open` (`*` para todos). Ele não faz parte dos grupos de liveness ou readiness
  a menos que você o adicione.
- **Endpoint**: `GET /actuator/resilience4cata` devolve `registry.snapshot()` como JSON ([seu formato](observability.md#snapshots)), e
  `GET /actuator/resilience4cata/{instance}` as policies de um id de instância. Os últimos eventos são um endpoint separado
  ([histórico de eventos](#events)). Exponha-o como qualquer endpoint: `management.endpoints.web.exposure.include=health,resilience4cata`.
- **Forçar a abertura de um breaker, ou reiniciá-lo**: `POST /actuator/resilience4cata/{instance}` com
  `{"circuitBreaker": "force-open"}` chama o `forceOpen()` do breaker, que rejeita toda chamada até um reset, e
  `{"circuitBreaker": "reset"}` o seu `reset()`, que o volta a fechado com a janela vazia. A resposta é o snapshot da
  instância depois da mudança: 404 quando nenhum circuit breaker tem esse id, 400 para outro valor. O acesso ao
  endpoint é somente leitura por padrão, então a operação só responde com
  `management.endpoint.resilience4cata.access=unrestricted`. Mantenha-a atrás da segurança do actuator.

### Histórico de eventos :id=events

A partir da 1.4.0, `resilience4cata.spring.events.buffer-size` acima de 0 guarda os últimos eventos de cada id de
instância num bean [`EventHistory`](observability.md#history) e acrescenta o endpoint `resilience4cataevents`, somente
leitura: `GET /actuator/resilience4cataevents` devolve os eventos de todas as instâncias e
`GET /actuator/resilience4cataevents/{instance}` os de uma, do mais antigo ao mais recente (404 quando nenhuma policy
tem esse id).

```properties
resilience4cata.spring.events.buffer-size=50
management.endpoints.web.exposure.include=health,resilience4cata,resilience4cataevents
```

```json
{"events": [
  {"id": "payments", "type": "Retry.Retrying", "time": "2027-01-12T09:30:01.204Z", "attempt": 1, "delay": "PT0.2S",
   "failure": {"type": "java.net.ConnectException", "message": "Connection refused"}},
  {"id": "payments", "type": "CircuitBreaker.StateTransition", "time": "2027-01-12T09:30:01.731Z", "from": "CLOSED", "to": "OPEN"}
]}
```

O padrão, 0, não guarda nada e não tem endpoint: os endpoints de eventos do Resilience4j vêm ligados por padrão, estes
não, porque o histórico faz toda rejeição, retry e fallback alocar o seu evento e guarda as falhas que ele contém
([custo e memória](observability.md#history)). Um tamanho negativo faz a inicialização falhar
([`R4C-SPR-007`](../errors.md#r4c-spr-007)). O histórico usa o bean `Ticker` da aplicação quando existe um, então
segue um relógio manual nos testes; um bean `EventHistory` seu o substitui. Com um bean `ResilienceRegistry` seu,
registre o histórico nele (`.listen(ResilienceEvent.class, history)`): senão o endpoint fica vazio, e a inicialização
registra um aviso.

### OpenTelemetry :id=opentelemetry

A auto-configuração vincula apenas o Micrometer. Para exportar as [métricas do OpenTelemetry](opentelemetry.md) em vez disso,
adicione `dev.resilience4cata:resilience4cata-opentelemetry` e três beans ao lado do seu bean `OpenTelemetry`:

<!-- snippet: spring-opentelemetry -->
```java
@Bean
OpenTelemetryMetrics resilienceMetrics(OpenTelemetry openTelemetry) {
    return OpenTelemetryMetrics.create(openTelemetry); // closed with the context
}

@Bean
ResilienceRegistryCustomizer resilienceCounters(OpenTelemetryMetrics metrics) {
    return metrics::register; // the counters' listener, before the registry is built
}

@Bean
SmartInitializingSingleton resilienceGauges(OpenTelemetryMetrics metrics, ResilienceRegistry registry) {
    return () -> metrics.bindTo(registry); // the gauges, read at each collection
}
```

O customizer registra o listener dos contadores antes de o registry ser construído, os gauges são vinculados quando todo
singleton existe, e o bean de métricas é fechado junto com o contexto, o que remove os gauges. Com o Micrometer também no
class path, defina `resilience4cata.spring.metrics.enabled=false` para que os eventos não sejam contados duas vezes.

## Switches :id=switches

| Propriedade | Padrão | Efeito |
|---|---|---|
| `resilience4cata.spring.wrap` | `true` | Substituir beans de interfaces anotadas pelo seu wrapper |
| `resilience4cata.spring.exclude` | vazio | Nomes de beans a deixar em paz: sem subclasse, sem wrapper, sem verificações |
| `resilience4cata.spring.allow-retry-inside-transaction` | `false` | Permitir `@Retry`/`@Hedge` em métodos transacionais de classes anotadas (uma transação para todas as tentativas) em vez de falhar com R4C-SPR-004 |
| `resilience4cata.spring.allow-missing-processor` | `false` | Iniciar mesmo quando um bean tem anotações do resilience4cata mas nenhuma classe gerada (suas policies não rodam) em vez de falhar com R4C-SPR-006 |
| `resilience4cata.spring.verify-instances` | `fail` (`warn` com inicialização lazy) | `fail`, `warn` ou `off` para chaves de instância que não correspondem a nada |
| `resilience4cata.spring.health.down-when-open` | vazio | Ids de breakers (ou `*`) que deixam o health DOWN enquanto abertos |
| `resilience4cata.spring.metrics.enabled` | `true` | Registrar os meters do Micrometer |
| `resilience4cata.spring.context-propagation.enabled` | `false` | Registrar um `MicrometerContextPropagator` quando `io.micrometer:context-propagation` está no class path ([contexto](async.md#context-frameworks)) |
| `management.health.resilience4cata.enabled` | `true` | O health indicator |

## Testes :id=testing

Declare um bean `ManualClock`: pausas de retry, esperas do bulkhead e do rate limiter e timeouts o seguem, então um teste
nunca dorme ([guia de testes](testing.md)).

<!-- snippet: spring-test -->
```java
@TestConfiguration
static class TestClock {

    @Bean
    ManualClock clock() {
        return new ManualClock(); // retry pauses, waits and timeouts follow it instead of the system clock
    }
}

@Autowired
OrderService orders;

@Autowired
ManualClock clock;

@Autowired
OrderRepository repository; // fails the first loads it is told to

@Test
void retriesWithoutSleeping() {
    repository.failures.set(2);

    assertThat(orders.find("42")).isEqualTo(new Order("42"));
    assertThat(clock.elapsed()).isPositive(); // the two pauses, taken on the manual clock
}
```

Dublês de teste de beans protegidos:

- `@MockitoBean` substitui o bean pelo mock puro, sem as policies, para uma interface ou classe anotada.
- `@MockitoSpyBean` em uma interface anotada também injeta o spy puro, então `verify(spy)` funciona; em uma classe
  anotada o spy mantém as policies.
- Um contexto de teste compartilhado por várias classes de teste compartilha um registry, então um breaker aberto continua aberto entre elas:
  reinicie-o com `registry.circuitBreaker(id).reset()`, ou use `@DirtiesContext`.

## AOT e native images :id=aot

O Spring AOT (a etapa de processamento de um build de native image, ou de uma aplicação JVM otimizada por AOT) funciona:

- a troca de classes anotadas acontece enquanto as bean definitions são processadas, então o código gerado chama
  `new OrderService$Resilient(...)` diretamente, e o post-processor que as trocou fica de fora do
  contexto otimizado;
- beans de interface continuam sendo envolvidos em tempo de execução com `Resilient.of`, que encontra `StockClient$Resilient` pelo
  nome. O annotation processor escreve metadados de alcançabilidade do GraalVM para cada classe gerada
  (`META-INF/native-image/dev.resilience4cata.generated/…`), então nenhum runtime hint do Spring é necessário;
- as propriedades são lidas em tempo de execução, mas as condições são fixadas em tempo de build, como em todo o Spring AOT:
  `resilience4cata.spring.metrics.enabled`, `management.health.resilience4cata.enabled`, a exposição do
  endpoint, e `resilience4cata.spring.exclude` para classes anotadas.

O Spring Boot 4 precisa do GraalVM 25 ou mais recente para native images. A CI do projeto constrói uma native image de uma pequena
aplicação (uma classe anotada, uma interface envolvida com um fallback, configuração YAML, o health do Actuator, métricas
e o endpoint do resilience4cata sobre Tomcat, e métodos `Mono` e `Flux` dos dois estilos servidos pelo Spring MVC) com
os plugins Gradle do Spring Boot e do GraalVM, e roda seus testes dentro da imagem.

> [!MEASURED]
> Na native image dessa aplicação, o resilience4cata adiciona 1.9 MB de imagem, 11 ms de inicialização (78 ms contra 67 ms
> até a primeira requisição respondida) e 9–11 MB de RSS ([Footprint da native image](../benchmarks.md#native-footprint)).

## Custo por chamada :id=cost

Um bean protegido é a subclasse ou o wrapper gerado, então uma chamada pelo Spring custa o mesmo que a política sem
ele: nenhum aspecto nem proxy roda na chamada.

> [!MEASURED]
> AWS `c7g.xlarge` (Graviton3), Spring Boot 4.1.2, resilience4cata 0.13.0 contra os aspectos do
> resilience4j-spring-boot4 2.4.0 com configuração equivalente, nanossegundos por chamada com 1 / 4 threads.
> O resilience4cata aloca 0 B em todas as linhas. De
> [Beans de frameworks e uma comparação completa (2026-11-01)](../benchmarks.md#frameworks).

| Chamada | resilience4cata | Aspectos do Resilience4j |
|---|---:|---:|
| Retry, a primeira tentativa tem sucesso | 1.1 / 1.1 | 1346.0 / 1530.9 |
| Circuit breaker | 1.5 / 1.4 | 1737.0 / 2142.5 |
| Bulkhead | 20.4 / 280.4 | 1687.7 / 4411.2 |
| Retry, breaker, rate limiter e bulkhead | 62.1 / 289.6 | 6104.4 / 8317.4 |

Os aspectos do Resilience4j também alocam de 1,6 a 6,3 KB por chamada: o pointcut deles é dinâmico, e avaliá-lo
carrega uma classe pelo nome a cada chamada.

## Limites :id=limits

- Interfaces anotadas mudam o tipo do bean para o wrapper: injete a interface. Chamadas em `this` dentro da
  implementação não são protegidas. Uma interface anotada por bean.
- Métodos `@Bean` devem devolver a própria classe gerada; uma classe `@Configuration` completa com métodos `@Bean`
  não pode ser anotada ([`R4C-SPR-002`](../errors.md#r4c-spr-002)).
- Com classes anotadas, proxies baseados em classe como `@Transactional` rodam fora das policies; um método transacional com retry ou
  hedge faz a inicialização falhar ([`R4C-SPR-004`](../errors.md#r4c-spr-004)) a menos que permitido. A
  verificação lê os class files, então uma native image a pula: ela roda no build e nos testes na JVM.
- Métodos que o construtor chama em `this` rodam antes de as policies serem configuradas
  ([classes anotadas](annotated-classes.md)).
- Sem observações por chamada, sem hot reload da configuração. O [histórico de eventos](#events) fica desligado por padrão.
- Os restarts do Spring Boot DevTools funcionam: cada restart usa as classes geradas do novo class loader de restart, e
  o trabalho que a biblioteca executa depois (a próxima tentativa de um retry, um timeout assíncrono) roda com esse loader. Um restart constrói um
  novo registry, então as policies recomeçam (breakers fechados, janelas vazias). Uma mudança nas anotações passa a valer
  quando o build que o DevTools observa roda o annotation processor de novo (o build do Gradle ou do Maven faz isso).
