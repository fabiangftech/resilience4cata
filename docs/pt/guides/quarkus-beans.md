# Quarkus: beans anotados

Quais beans o Quarkus protege com o código gerado, e como: classes anotadas, interfaces anotadas e clientes, e beans reativos.

## Classes anotadas :id=classes

Anote a própria classe do bean:

<!-- snippet: quarkus-class -->
```java
@ApplicationScoped
public class OrderService {

    @Inject
    OrderRepository orders;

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

O processor gera `OrderService$Resilient extends OrderService`. A extensão veta `OrderService` e
faz de `OrderService$Resilient` o bean no lugar dela, com o escopo, os qualifiers e os stereotypes da classe. Assim:

- `@Inject OrderService` recebe a classe gerada (atrás do client proxy do ArC, como qualquer bean `@ApplicationScoped`);
  qualifiers, `@Named`, `@Alternative`/`@Priority` e `@Startup` continuam funcionando;
- chamadas em `this` (`findAgain` chamando `find`) passam pelas policies, ao contrário de interceptors CDI como os do SmallRye
  Fault Tolerance;
- injeção por campo, métodos inicializadores, `@PostConstruct` e métodos observer são herdados; a injeção por construtor
  também funciona: os construtores gerados recebem o `ResilienceRegistry` seguido dos parâmetros originais,
  com suas anotações ([classes anotadas](annotated-classes.md#constructor-injection)).

**Classes com escopo normal precisam de um construtor sem parâmetros.** Beans `@ApplicationScoped`, `@RequestScoped` e
`@SessionScoped` são acessados através de um client proxy, que precisa de um construtor não privado sem
parâmetros. O Quarkus adiciona um a uma classe que não tem nenhum, mas não à subclasse gerada de uma classe que não tem nenhum,
então o build falha com [`R4C-QK-005`](../errors.md#r4c-qk-005). Use injeção por campo como acima, adicione um
construtor package-private sem parâmetros (só o proxy o usa), ou torne o bean `@Singleton`.

Uma classe com métodos ou campos `@Produces` não pode ser substituída (producers não são herdados):
[`R4C-QK-004`](../errors.md#r4c-qk-004).

**Interceptors sobre a classe.** Interceptors CDI (`@Transactional`, `@Logged`, …) são aplicados por uma subclasse do ArC
da classe gerada, então rodam fora das policies. Para transações, isso significaria uma única transação para
todas as tentativas, e depois que uma tentativa falha a marca como rollback-only, uma tentativa posterior bem-sucedida não consegue fazer commit. Por isso, um
método que tem retry ou hedge e é `@Transactional` ao mesmo tempo (com um tipo que se junta a uma transação ou inicia uma) **faz o build
falhar** com [`R4C-QK-002`](../errors.md#r4c-qk-002). Declare a policy em uma interface em vez disso (uma
transação por tentativa, veja abaixo), mova o `@Transactional` para outro bean que o método chama, ou defina
`quarkus.resilience4cata.allow-retry-inside-transaction=true` se uma única transação compartilhada é o que você quer.

## Interfaces anotadas :id=interfaces

<!-- snippet: quarkus-interface -->
```java
@Retry(maxAttempts = 3)
@Timeout("2s")
public interface PaymentsGateway {

    String charge(String order, long cents);
}
```

<!-- snippet: quarkus-interface-bean -->
```java
@ApplicationScoped
public class CardPayments implements PaymentsGateway {

    @Override
    public String charge(String order, long cents) {
        return "receipt-" + order; // a call to the payment provider in a real application
    }
}
```

Para cada bean que implementa uma interface anotada, a extensão registra um bean sintético com os tipos da
interface, com os qualifiers do bean, criado por `Resilient.of(PaymentsGateway.class, bean, registry)`. Ele é uma
alternative habilitada com prioridade alta, então prevalece onde quer que a interface seja injetada:

<!-- snippet: quarkus-inject-interface -->
```java
@ApplicationScoped
public class Checkout {

    @Inject
    PaymentsGateway payments; // the interface: the wrapper PaymentsGateway$Resilient around CardPayments

    public String pay(String order) {
        return payments.charge(order, 1999);
    }
}
```

- `@Inject CardPayments` (a classe) continua recebendo o próprio bean, sem proteção.
- O wrapper de um bean `@ApplicationScoped` também é `@ApplicationScoped`, atrás do seu próprio client proxy, então a
  interface continua sendo um bean de escopo normal (o `@InjectMock` de um teste na interface funciona e substitui o wrapper,
  policies incluídas). O wrapper de um bean com escopo de request ou de sessão é um `@Singleton` que contém o client
  proxy do bean (esses escopos continuam funcionando). Ambos são criados na inicialização; o wrapper de um bean `@Dependent` também é
  `@Dependent`.
- Os interceptors CDI do bean rodam **dentro** das policies: um método `@Transactional` com retry recebe uma
  transação por tentativa.
- Chamadas em `this` dentro de `CardPayments` não são protegidas (o wrapper fica fora do objeto).
- Um bean que implementa duas interfaces anotadas, sem que nenhuma estenda a outra, faz o build falhar com
  [`R4C-QK-003`](../errors.md#r4c-qk-003). Métodos producer não são envolvidos: devolva `Resilient.of(...)` a partir deles
  você mesmo.

## REST clients :id=rest-client

Anote uma interface de REST client como qualquer outra:

<!-- snippet: quarkus-rest-client -->
```java
@RegisterRestClient(configKey = "stock")
@Path("/stock")
@Retry(maxAttempts = 3, delay = "50ms")
public interface StockClient {

    @GET
    @Path("/{sku}")
    Integer available(@PathParam("sku") String sku);
}
```

> [!NOTE]
> Em uma imagem nativa do Quarkus 4, um método de REST client que lê uma resposta `text/plain` como tipo primitivo
> (`int`, `long` etc.) falha com `int has no String constructor`, com ou sem resilience4cata. Retorne o tipo wrapper
> (`Integer`) ou uma `String`: ambos funcionam na JVM e em uma imagem nativa.

O bean do REST client tem o qualifier `@RestClient`. A extensão adiciona um bean `@Default` em volta dele, então injetar
a interface sem qualifier recebe o client protegido, e `@RestClient` continua recebendo o puro:

<!-- snippet: quarkus-inject-rest-client -->
```java
@ApplicationScoped
public class StockReport {

    @Inject
    StockClient stock; // no @RestClient: the protected client

    public String line(String sku) {
        return sku + ": " + stock.available(sku);
    }
}
```

## Beans reativos :id=reactive

Métodos de beans que devolvem `Mono` ou `Flux` do Reactor são protegidos da mesma forma, com `resilience4cata-reactor` no class path (ele não faz parte de `resilience4cata-all`: [instalação](../start/installation.md)). Cada assinatura é uma chamada através das policies; para um `Flux`, o retry e o fallback atuam apenas antes do primeiro elemento, e `@Timeout` é o tempo sem elemento ([Project Reactor](reactor.md)). `Uni` e `Multi` do Mutiny não são suportados ([R4C-ASY-002](../errors.md#r4c-asy-002)): converta na implementação (`uni.subscribeAsCompletionStage()`).

<!-- snippet: quarkus-reactive -->
```java
@ApplicationScoped
public class PriceService {

    @Inject
    PriceBackend backend;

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

O Quarkus REST não assina os tipos do Reactor: um endpoint que devolve um `Mono` escreve o objeto como uma entidade e a chamada nunca roda. Converta para Mutiny no resource; o Mutiny aceita um `Flow.Publisher` do JDK, que o `JdkFlowAdapter` do Reactor fornece:

<!-- snippet: quarkus-reactive-endpoint -->
```java
@GET
@Path("/quotes/{sku}")
@Produces(MediaType.TEXT_PLAIN)
public Uni<String> quote(@PathParam("sku") String sku) {
    return Uni.createFrom().publisher(JdkFlowAdapter.publisherToFlowPublisher(quotes.quote(sku)));
}

@GET
@Path("/ticks/{sku}")
@Produces(MediaType.SERVER_SENT_EVENTS)
public Multi<String> ticks(@PathParam("sku") String sku) {
    return Multi.createFrom().publisher(JdkFlowAdapter.publisherToFlowPublisher(quotes.ticks(sku)));
}
```

- **Uma falha de um `Uni`** passa pelos seus `@ServerExceptionMapper`s como qualquer outra (uma `CallTimeoutException` mapeada para 504, por exemplo). Um stream de server-sent events já enviou seus headers antes do primeiro elemento, então uma falha, mesmo antes do primeiro evento, encerra o stream fechando a conexão.
- **Um cliente que se desconecta** cancela a chamada através de cada policy, inclusive antes do primeiro evento de um stream: o `Mono` ou `Flux` do delegate é cancelado e o bulkhead libera sua vaga.

Um `jakarta.transaction.Transactional` em volta de um método `Mono` ou `Flux` com retry ou hedge de uma classe anotada faz o build falhar, como para outros métodos ([R4C-QK-002](../errors.md#r4c-qk-002)).
