# Quarkus: beans anotados

Qué beans protege Quarkus con el código generado, y cómo: clases anotadas, interfaces anotadas y clientes, y beans reactivos.

## Clases anotadas :id=classes

Anota la propia clase del bean:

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

El procesador genera `OrderService$Resilient extends OrderService`. La extensión veta `OrderService` y convierte
`OrderService$Resilient` en el bean en su lugar, con el ámbito, los calificadores y los estereotipos de la clase.
Así:

- `@Inject OrderService` recibe la clase generada (detrás del proxy de cliente de ArC, como cualquier bean
  `@ApplicationScoped`); los calificadores, `@Named`, `@Alternative`/`@Priority` y `@Startup` siguen funcionando;
- las llamadas sobre `this` (`findAgain` llamando a `find`) pasan por las políticas, a diferencia de los
  interceptores de CDI como los de SmallRye Fault Tolerance;
- la inyección por campo, los métodos inicializadores, `@PostConstruct` y los métodos observadores se heredan; la
  inyección por constructor también funciona: los constructores generados reciben el `ResilienceRegistry` seguido
  de los parámetros originales, con sus anotaciones
  ([clases anotadas](annotated-classes.md#constructor-injection)).

**Las clases de ámbito normal necesitan un constructor sin parámetros.** A los beans `@ApplicationScoped`,
`@RequestScoped` y `@SessionScoped` se llega a través de un proxy de cliente, que necesita un constructor no privado
sin parámetros. Quarkus añade uno a una clase que no lo tiene, pero no a la subclase generada de una clase que no lo
tiene, así que la construcción falla con [`R4C-QK-005`](../errors.md#r4c-qk-005). Usa inyección por campo como
arriba, añade un constructor package-private sin parámetros (solo lo usa el proxy), o haz el bean `@Singleton`.

Una clase con métodos o campos `@Produces` no puede sustituirse (los productores no se heredan):
[`R4C-QK-004`](../errors.md#r4c-qk-004).

**Interceptores sobre la clase.** Los interceptores de CDI (`@Transactional`, `@Logged`, …) los aplica una subclase
de ArC de la clase generada, así que se ejecutan fuera de las políticas. Para las transacciones eso significaría una
sola transacción para todos los intentos, y después de que un intento fallido la marque rollback-only, un intento
posterior exitoso no puede hacer commit. Por eso un método que es a la vez reintentado o con hedge y
`@Transactional` (con un tipo que se une a una transacción o la inicia) **detiene la construcción** con
[`R4C-QK-002`](../errors.md#r4c-qk-002). Declara la política en una interfaz (una transacción por intento, ver
abajo), mueve `@Transactional` a otro bean al que llame el método, o pon
`quarkus.resilience4cata.allow-retry-inside-transaction=true` si lo que quieres es una sola transacción compartida.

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

Para cada bean que implementa una interfaz anotada, la extensión registra un bean sintético con los tipos de la
interfaz y los calificadores del bean, creado por `Resilient.of(PaymentsGateway.class, bean, registry)`. Es una
alternativa habilitada con prioridad alta, así que gana dondequiera que se inyecte la interfaz:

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

- `@Inject CardPayments` (la clase) sigue recibiendo el propio bean, sin protección.
- El envoltorio de un bean `@ApplicationScoped` también es `@ApplicationScoped`, detrás de su propio proxy de
  cliente, así que la interfaz sigue siendo un bean de ámbito normal (un `@InjectMock` sobre la interfaz en un test
  funciona, y reemplaza al envoltorio, políticas incluidas). El envoltorio de un bean de ámbito de petición o de
  sesión es un `@Singleton` que guarda el proxy de cliente del bean (esos ámbitos siguen funcionando). Ambos se
  crean al arrancar; el envoltorio de un bean `@Dependent` también es `@Dependent`.
- Los interceptores de CDI del bean se ejecutan **dentro** de las políticas: un método `@Transactional` reintentado
  obtiene una transacción por intento.
- Las llamadas sobre `this` dentro de `CardPayments` no están protegidas (el envoltorio está fuera del objeto).
- Un bean que implementa dos interfaces anotadas, sin que una extienda a la otra, detiene la construcción con
  [`R4C-QK-003`](../errors.md#r4c-qk-003). Los métodos productores no se envuelven: devuelve tú mismo
  `Resilient.of(...)` desde ellos.

## Clientes REST :id=rest-client

Anota una interfaz de cliente REST como cualquier otra:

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
> En una imagen nativa de Quarkus 4, un método de un REST client que lee una respuesta `text/plain` como tipo primitivo
> (`int`, `long`, etc.) falla con `int has no String constructor`, con o sin resilience4cata. Devuelve el tipo envoltorio
> (`Integer`) o un `String`: los dos funcionan en la JVM y en una imagen nativa.

El bean del cliente REST tiene el calificador `@RestClient`. La extensión añade un bean `@Default` a su alrededor,
así que inyectar la interfaz sin calificador da el cliente protegido, y `@RestClient` sigue dando el original:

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

## Beans reactivos :id=reactive

Los métodos de beans que devuelven el `Mono` o el `Flux` de Reactor se protegen igual, con `resilience4cata-reactor` en el classpath (no forma parte de `resilience4cata-all`: [instalación](../start/installation.md)). Cada suscripción es una llamada a través de las políticas; en un `Flux`, el retry y el fallback solo actúan antes del primer elemento, y `@Timeout` es el tiempo sin un elemento ([Project Reactor](reactor.md)). `Uni` y `Multi` de Mutiny no están soportados ([R4C-ASY-002](../errors.md#r4c-asy-002)): convierte en la implementación (`uni.subscribeAsCompletionStage()`).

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

Quarkus REST no se suscribe a los tipos de Reactor: un endpoint que devuelve un `Mono` escribe el objeto como entidad y la llamada nunca se ejecuta. Convierte a Mutiny en el recurso; Mutiny recibe un `Flow.Publisher` del JDK, que da el `JdkFlowAdapter` de Reactor:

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

- **Un fallo de un `Uni`** pasa por tus `@ServerExceptionMapper` como cualquier otro (un `CallTimeoutException` asociado a 504, por ejemplo). Un stream de server-sent events ya envió sus cabeceras antes de su primer elemento, así que un fallo, incluso antes del primer evento, termina el stream cerrando la conexión.
- **Un cliente que se desconecta** cancela la llamada a través de todas las políticas, también antes del primer evento de un stream: el `Mono` o `Flux` del delegado se cancela y el bulkhead libera su lugar.

Un `jakarta.transaction.Transactional` alrededor de un método `Mono` o `Flux` con retry o hedge de una clase anotada hace fallar el build, como en los demás métodos ([R4C-QK-002](../errors.md#r4c-qk-002)).
