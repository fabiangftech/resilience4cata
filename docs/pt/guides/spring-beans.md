# Spring Boot: beans anotados

Quais beans o Spring Boot protege com o código gerado, e como: classes anotadas, interfaces anotadas e clientes, e beans reativos.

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
  executa um cliente OpenFeign numa imagem nativa do Spring Boot 4.2 ([AOT e native images](spring-testing.md#aot)).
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
