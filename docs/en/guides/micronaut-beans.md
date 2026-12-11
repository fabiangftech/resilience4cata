# Micronaut: annotated beans

Which beans Micronaut protects with the generated code, and how: annotated classes, annotated interfaces and clients, and reactive beans.

## Annotated classes :id=classes

Annotate the class itself; this is the recommended style, as calls on `this` are protected too:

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

The processor generates `OrderService$Resilient extends OrderService`. With `-Ar4c.inject=micronaut` it also
repeats the class's own annotations on it (`@Singleton`, qualifiers such as `@Named`, `@Requires`, `@Primary`,
`@Order`…). Micronaut's processor then writes a bean definition for the generated class, the integration leaves out
the one Micronaut compiled for `OrderService` itself, and Micronaut creates `OrderService$Resilient` wherever it
would have created `OrderService`:

- the bean is still an `OrderService`, with its scope, qualifiers and requirements (with `@RequestScope` or
  `@Refreshable`, each request or refresh gets its own instance of the generated class, and they all share the
  named policies);
- calls on `this` (`findAgain` calling `find`) go through the policies, unlike Micronaut's own `@Retryable`;
- constructor injection works as before: the generated constructors take the `ResilienceRegistry` (injected by
  type) followed by the original parameters, with their names and annotations (`@Inject` on one of several
  constructors, `@Named`, `@Value`; see [annotated classes](annotated-classes.md#constructor-injection)). Field
  and method injection and `@PostConstruct` are inherited.

Without the option, Micronaut would create the unprotected `OrderService`. The module notices it when the bean is
created and fails with [`R4C-MN-004`](../errors.md#r4c-mn-004). (A class whose constructor has `@Inject` is a
special case: the generated constructor repeats `@Inject`, so without the option Micronaut sees two beans, the
class and its subclass, and `R4C-MN-004` reports the first one.)

**Without the option, with a factory.** Leave the class without a scope annotation (and without `@Inject`), so
Micronaut does not create it, and return the generated subclass from a `@Factory` method:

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

Declare the method's return type as the class, not `InvoiceClient$Resilient`: the generated class does not exist
yet when Micronaut's processor first reads the factory. A factory-made bean gets no injection of its own and no
Micronaut AOP; with the option, the class keeps all of Micronaut's features.

**Micronaut AOP on the class.** The generated overrides repeat the annotations of the methods they override, so
around advice (`@Transactional`, `@Cacheable`, your own `@Around` bindings) still applies, and Micronaut's proxy
(an `$Intercepted` subclass of `OrderService$Resilient`) goes **around** the policies: the advice runs once for all
the attempts. For transactions that would mean one transaction for every attempt, and after a failed attempt
marks it rollback-only, a later successful attempt fails to commit. So a method that is both retried or hedged and
`@Transactional` (Micronaut's, or Jakarta's mapped onto it, with a propagation that joins or starts a transaction)
fails with [`R4C-MN-005`](../errors.md#r4c-mn-005) when the bean is created. Fix it by declaring the policy on an
interface the bean implements (the wrapper goes outside the transaction proxy: one transaction per attempt), or by
moving `@Transactional` to another bean that the retried method calls. If one shared transaction is what you want,
set `resilience4cata.micronaut.allow-retry-inside-transaction=true`. `@CircuitBreaker`, `@Timeout`,
`@RateLimiter` and `@Bulkhead` run the call once and are not checked.

## Annotated interfaces :id=interfaces

<!-- snippet: micronaut-interface -->
```java
@Retry(maxAttempts = 3)
@Timeout("2s")
public interface StockClient {

    int available(String sku);
}
```

Mark the implementation with `@ResilientBean`, naming the interface:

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

When Micronaut creates the bean, a `BeanCreatedEventListener` replaces it by
`Resilient.of(StockClient.class, bean, registry)`. Inject the interface:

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

- `@ResilientBean(StockClient.class)` also limits the bean's types to `StockClient` (it sets
  `@Bean(typed = StockClient.class)`), because the wrapper implements only the interface: injecting
  `HttpStockClient` finds no bean. Exposing it as other types fails the startup with
  [`R4C-MN-001`](../errors.md#r4c-mn-001), and naming an interface the bean does not implement with
  [`R4C-MN-002`](../errors.md#r4c-mn-002).
- The wrapper replaces the bean as Micronaut built it, AOP proxy included, so Micronaut's advice on
  `HttpStockClient` runs **inside** the policies: a retried `@Transactional` method gets a new transaction per
  attempt.
- Calls inside `HttpStockClient` on `this` are not protected (the wrapper is outside the object).
- Use `@Singleton`, `@Prototype` or `@Context`. Scopes that Micronaut proxies (`@Refreshable`, `@RequestScope`,
  `@ThreadLocal`) fail the startup with [`R4C-MN-003`](../errors.md#r4c-mn-003).
- Every `@ResilientBean` definition is checked when the context starts, so these mistakes stop the startup even
  for beans created later. Why a marker and no automatic wrapping: it is explicit, and needs no class lookup for
  every bean.

### Declarative HTTP clients :id=declarative-clients

Micronaut generates the implementation of a declarative `@Client` interface, so the policies go on the interface
itself, and `@ResilientBean` names the interface's own type:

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

Inject `GreetingClient` as usual: the bean is `GreetingClient$Resilient`, around the client Micronaut generated. On
Micronaut 4, add `@Bean(typed = GreetingClient.class)` next to `@ResilientBean`, as for every `@ResilientBean`
([Micronaut 4](micronaut.md#micronaut-4)).

## Reactive beans :id=reactive

Bean methods that return Reactor's `Mono` or `Flux` are protected the same way, with `resilience4cata-reactor` on the class path (it is not part of `resilience4cata-all`: [installation](../start/installation.md)). Each subscription is one call through the policies; for a `Flux`, the retry and the fallback act before the first element only, and `@Timeout` is the time without an element ([Project Reactor](reactor.md)).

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

In a controller, return the bean's `Mono` as it is. Micronaut writes server-sent events from `Event<T>`, so map a `Flux`'s elements to events:

<!-- snippet: micronaut-reactive-endpoint -->
```java
@Get(uri = "/ticks/{sku}", produces = MediaType.TEXT_EVENT_STREAM)
Flux<Event<String>> ticks(String sku) {
    return quotes.ticks(sku).map(Event::of);   // Micronaut frames server-sent events from Event<T>
}
```

- **A failure of a `Mono`** goes through the controller's `@Error` handlers like any other (a `CallTimeoutException` mapped to 504, say). A server-sent event stream that fails before its first event is answered with 500 by Micronaut, whatever the handlers; after the first event the response has started, so a failure ends the stream instead.
- **A client that disconnects** cancels a `Mono` call, or a stream that has sent an event, through every policy: the delegate's `Mono` or `Flux` is cancelled and the bulkhead frees its slot. Before a stream's first event Micronaut does not notice the disconnect, so the call goes on until its `@Timeout`: give streaming methods one.

A Micronaut `@Transactional` around a retried `Mono` or `Flux` method of an annotated class fails the startup, as for other methods ([R4C-MN-005](../errors.md#r4c-mn-005)).
