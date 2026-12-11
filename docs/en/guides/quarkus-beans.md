# Quarkus: annotated beans

Which beans Quarkus protects with the generated code, and how: annotated classes, annotated interfaces and clients, and reactive beans.

## Annotated classes :id=classes

Annotate the bean class itself:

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

The processor generates `OrderService$Resilient extends OrderService`. The extension vetoes `OrderService` and
makes `OrderService$Resilient` the bean in its place, with the class's scope, qualifiers and stereotypes. So:

- `@Inject OrderService` gets the generated class (behind ArC's client proxy, as any `@ApplicationScoped` bean);
  qualifiers, `@Named`, `@Alternative`/`@Priority` and `@Startup` keep working;
- calls on `this` (`findAgain` calling `find`) go through the policies, unlike CDI interceptors such as SmallRye
  Fault Tolerance's;
- field injection, initializer methods, `@PostConstruct` and observer methods are inherited; constructor injection
  works as well: the generated constructors take the `ResilienceRegistry` followed by the original parameters,
  with their annotations ([annotated classes](annotated-classes.md#constructor-injection)).

**Normal-scoped classes need a constructor without parameters.** `@ApplicationScoped`, `@RequestScoped` and
`@SessionScoped` beans are reached through a client proxy, which needs a non-private constructor without
parameters. Quarkus adds one to a class that has none, but not to the generated subclass of a class that has none,
so the build fails with [`R4C-QK-005`](../errors.md#r4c-qk-005). Use field injection as above, add a
package-private constructor without parameters (only the proxy uses it), or make the bean `@Singleton`.

A class with `@Produces` methods or fields cannot be replaced (producers are not inherited):
[`R4C-QK-004`](../errors.md#r4c-qk-004).

**Interceptors over the class.** CDI interceptors (`@Transactional`, `@Logged`, …) are applied by an ArC subclass
of the generated class, so they run outside the policies. For transactions that would mean one transaction for
every attempt, and after a failed attempt marks it rollback-only, a later successful attempt cannot commit. So a
method that is both retried or hedged and `@Transactional` (with a type that joins or starts a transaction) **fails
the build** with [`R4C-QK-002`](../errors.md#r4c-qk-002). Declare the policy on an interface instead (one
transaction per attempt, see below), move `@Transactional` to another bean that the method calls, or set
`quarkus.resilience4cata.allow-retry-inside-transaction=true` if one shared transaction is what you want.

## Annotated interfaces :id=interfaces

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

For every bean that implements an annotated interface, the extension registers a synthetic bean of the interface's
types, with the bean's qualifiers, created by `Resilient.of(PaymentsGateway.class, bean, registry)`. It is an
enabled alternative with a high priority, so it wins wherever the interface is injected:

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

- `@Inject CardPayments` (the class) still gets the bean itself, unprotected.
- The wrapper of an `@ApplicationScoped` bean is `@ApplicationScoped` too, behind its own client proxy, so the
  interface stays a normal-scoped bean (a test's `@InjectMock` on the interface works, and replaces the wrapper,
  policies included). The wrapper of a request- or session-scoped bean is a `@Singleton` that holds the bean's
  client proxy (those scopes keep working). Both are created at startup; the wrapper of a `@Dependent` bean is
  `@Dependent` too.
- CDI interceptors of the bean run **inside** the policies: a retried `@Transactional` method gets one
  transaction per attempt.
- Calls inside `CardPayments` on `this` are not protected (the wrapper is outside the object).
- A bean that implements two annotated interfaces, neither extending the other, fails the build with
  [`R4C-QK-003`](../errors.md#r4c-qk-003). Producer methods are not wrapped: return `Resilient.of(...)` from them
  yourself.

## REST clients :id=rest-client

Annotate a REST client interface like any other:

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
> In a Quarkus 4 native image, a REST client method that reads a `text/plain` answer into a primitive (`int`, `long`
> and so on) fails with `int has no String constructor`, with or without resilience4cata. Return the wrapper type
> (`Integer`) or a `String`; both work on the JVM and in a native image.

The REST client bean has the `@RestClient` qualifier. The extension adds a `@Default` bean around it, so injecting
the interface without a qualifier gets the protected client, and `@RestClient` still gets the raw one:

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

## Reactive beans :id=reactive

Bean methods that return Reactor's `Mono` or `Flux` are protected the same way, with `resilience4cata-reactor` on the class path (it is not part of `resilience4cata-all`: [installation](../start/installation.md)). Each subscription is one call through the policies; for a `Flux`, the retry and the fallback act before the first element only, and `@Timeout` is the time without an element ([Project Reactor](reactor.md)). Mutiny's `Uni` and `Multi` are not supported ([R4C-ASY-002](../errors.md#r4c-asy-002)): convert in the implementation (`uni.subscribeAsCompletionStage()`).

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

Quarkus REST does not subscribe to Reactor's types: an endpoint that returns a `Mono` writes the object as an entity and the call never runs. Convert to Mutiny in the resource; Mutiny takes a JDK `Flow.Publisher`, which Reactor's `JdkFlowAdapter` provides:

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

- **A failure of a `Uni`** goes through your `@ServerExceptionMapper`s like any other (a `CallTimeoutException` mapped to 504, say). A server-sent event stream has sent its headers before its first element, so a failure, even before the first event, ends the stream by closing the connection.
- **A client that disconnects** cancels the call through every policy, before a stream's first event too: the delegate's `Mono` or `Flux` is cancelled and the bulkhead frees its slot.

A `jakarta.transaction.Transactional` around a retried or hedged `Mono` or `Flux` method of an annotated class fails the build, as for other methods ([R4C-QK-002](../errors.md#r4c-qk-002)).
