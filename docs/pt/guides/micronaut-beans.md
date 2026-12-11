# Micronaut: beans anotados

Quais beans o Micronaut protege com o código gerado, e como: classes anotadas, interfaces anotadas e clientes, e beans reativos.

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
`@ResilientBean` ([Micronaut 4](micronaut.md#micronaut-4)).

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
