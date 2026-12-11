# Micronaut: beans anotados

Qué beans protege Micronaut con el código generado, y cómo: clases anotadas, interfaces anotadas y clientes, y beans reactivos.

## Clases anotadas :id=classes

Anota la clase misma; es el estilo recomendado, porque las llamadas sobre `this` también quedan protegidas:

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

El procesador genera `OrderService$Resilient extends OrderService`. Con `-Ar4c.inject=micronaut` además repite en
ella las anotaciones propias de la clase (`@Singleton`, calificadores como `@Named`, `@Requires`, `@Primary`,
`@Order`…). El procesador de Micronaut escribe entonces una definición de bean para la clase generada, la
integración deja fuera la que Micronaut compiló para el propio `OrderService`, y Micronaut crea
`OrderService$Resilient` dondequiera que habría creado `OrderService`:

- el bean sigue siendo un `OrderService`, con su ámbito, sus calificadores y sus requisitos (con `@RequestScope` o
  `@Refreshable`, cada petición o refresco tiene su propia instancia de la clase generada, y todas comparten las
  políticas con nombre);
- las llamadas sobre `this` (`findAgain` llamando a `find`) pasan por las políticas, a diferencia del `@Retryable`
  del propio Micronaut;
- la inyección por constructor funciona como antes: los constructores generados reciben el `ResilienceRegistry`
  (inyectado por tipo) seguido de los parámetros originales, con sus nombres y anotaciones (`@Inject` en uno de
  varios constructores, `@Named`, `@Value`; consulta [clases anotadas](annotated-classes.md#constructor-injection)).
  La inyección por campo y por método y `@PostConstruct` se heredan.

Sin la opción, Micronaut crearía el `OrderService` sin protección. El módulo lo detecta al crear el bean y falla
con [`R4C-MN-004`](../errors.md#r4c-mn-004). (Una clase cuyo constructor tiene `@Inject` es un caso especial: el
constructor generado repite `@Inject`, así que sin la opción Micronaut ve dos beans, la clase y su subclase, y
`R4C-MN-004` reporta el primero.)

**Sin la opción, con un factory.** Deja la clase sin anotación de ámbito (y sin `@Inject`), para que Micronaut no la
cree, y devuelve la subclase generada desde un método de un `@Factory`:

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

Declara como tipo de retorno del método la clase, no `InvoiceClient$Resilient`: la clase generada aún no existe
cuando el procesador de Micronaut lee el factory por primera vez. Un bean creado por un factory no recibe
inyección propia ni AOP de Micronaut; con la opción, la clase conserva todas las funciones de Micronaut.

**AOP de Micronaut en la clase.** Los métodos sobrescritos generados repiten las anotaciones de los métodos que
sobrescriben, así que el advice around (`@Transactional`, `@Cacheable`, tus propios bindings `@Around`) sigue
aplicándose, y el proxy de Micronaut (una subclase `$Intercepted` de `OrderService$Resilient`) queda **alrededor**
de las políticas: el advice se ejecuta una vez para todos los intentos. Con transacciones eso significaría una
transacción para todos los intentos, y después de que un intento fallido la marque rollback-only, un intento
posterior exitoso no podría hacer commit. Por eso un método que a la vez se reintenta o se cubre con hedge y es
`@Transactional` (el de Micronaut, o el de Jakarta traducido a él, con una propagación que se une a una transacción
o la inicia) falla con [`R4C-MN-005`](../errors.md#r4c-mn-005) al crear el bean. Corrígelo declarando la política
en una interfaz que implemente el bean (el envoltorio queda fuera del proxy de transacciones: una transacción por
intento), o moviendo `@Transactional` a otro bean al que llame el método reintentado. Si lo que quieres es una sola
transacción compartida, pon `resilience4cata.micronaut.allow-retry-inside-transaction=true`. `@CircuitBreaker`,
`@Timeout`, `@RateLimiter` y `@Bulkhead` ejecutan la llamada una sola vez y no se revisan.

## Interfaces anotadas :id=interfaces

<!-- snippet: micronaut-interface -->
```java
@Retry(maxAttempts = 3)
@Timeout("2s")
public interface StockClient {

    int available(String sku);
}
```

Marca la implementación con `@ResilientBean`, nombrando la interfaz:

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

Cuando Micronaut crea el bean, un `BeanCreatedEventListener` lo reemplaza por
`Resilient.of(StockClient.class, bean, registry)`. Inyecta la interfaz:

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

- `@ResilientBean(StockClient.class)` también limita los tipos del bean a `StockClient` (fija
  `@Bean(typed = StockClient.class)`), porque el envoltorio solo implementa la interfaz: inyectar `HttpStockClient`
  no encuentra ningún bean. Exponerlo con otros tipos detiene el arranque con
  [`R4C-MN-001`](../errors.md#r4c-mn-001), y nombrar una interfaz que el bean no implementa, con
  [`R4C-MN-002`](../errors.md#r4c-mn-002).
- El envoltorio reemplaza al bean tal como lo construyó Micronaut, proxy de AOP incluido, así que el advice de
  Micronaut sobre `HttpStockClient` se ejecuta **dentro** de las políticas: un método `@Transactional` reintentado
  obtiene una transacción nueva por intento.
- Las llamadas dentro de `HttpStockClient` sobre `this` no están protegidas (el envoltorio está fuera del objeto).
- Usa `@Singleton`, `@Prototype` o `@Context`. Los ámbitos que Micronaut envuelve en un proxy (`@Refreshable`,
  `@RequestScope`, `@ThreadLocal`) detienen el arranque con [`R4C-MN-003`](../errors.md#r4c-mn-003).
- Cada definición `@ResilientBean` se revisa al arrancar el contexto, así que estos errores detienen el arranque
  incluso para beans que se crean más tarde. Por qué una marca y no un envoltorio automático: es explícito y no
  necesita buscar una clase para cada bean.

### Clientes HTTP declarativos :id=declarative-clients

Micronaut genera la implementación de una interfaz `@Client` declarativa, así que las políticas van en la propia
interfaz, y `@ResilientBean` nombra el tipo de la propia interfaz:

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

Inyecta `GreetingClient` como siempre: el bean es `GreetingClient$Resilient`, alrededor del cliente que generó
Micronaut. En Micronaut 4, añade `@Bean(typed = GreetingClient.class)` junto a `@ResilientBean`, como en todo
`@ResilientBean` ([Micronaut 4](micronaut.md#micronaut-4)).

## Beans reactivos :id=reactive

Los métodos de beans que devuelven el `Mono` o el `Flux` de Reactor se protegen igual, con `resilience4cata-reactor` en el classpath (no forma parte de `resilience4cata-all`: [instalación](../start/installation.md)). Cada suscripción es una llamada a través de las políticas; en un `Flux`, el retry y el fallback solo actúan antes del primer elemento, y `@Timeout` es el tiempo sin un elemento ([Project Reactor](reactor.md)).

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

En un controlador, devuelve el `Mono` del bean tal cual. Micronaut escribe server-sent events a partir de `Event<T>`, así que convierte los elementos de un `Flux` en eventos:

<!-- snippet: micronaut-reactive-endpoint -->
```java
@Get(uri = "/ticks/{sku}", produces = MediaType.TEXT_EVENT_STREAM)
Flux<Event<String>> ticks(String sku) {
    return quotes.ticks(sku).map(Event::of);   // Micronaut frames server-sent events from Event<T>
}
```

- **Un fallo de un `Mono`** pasa por los handlers `@Error` del controlador como cualquier otro (un `CallTimeoutException` asociado a 504, por ejemplo). Un stream de server-sent events que falla antes de su primer evento recibe un 500 de Micronaut, sean cuales sean los handlers; después del primer evento la respuesta ya empezó, así que un fallo termina el stream.
- **Un cliente que se desconecta** cancela una llamada `Mono`, o un stream que ya envió un evento, a través de todas las políticas: el `Mono` o `Flux` del delegado se cancela y el bulkhead libera su lugar. Antes del primer evento de un stream Micronaut no detecta la desconexión, así que la llamada sigue hasta su `@Timeout`: dale uno a los métodos de streaming.

Un `@Transactional` de Micronaut alrededor de un método `Mono` o `Flux` con retry de una clase anotada hace fallar el arranque, como en los demás métodos ([R4C-MN-005](../errors.md#r4c-mn-005)).
