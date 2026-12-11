# Quarkus

Usa resilience4cata en una aplicación Quarkus: el código generado protege los beans anotados, el registro se
configura desde `application.properties`, y SmallRye Health y Micrometer lo ven.

La extensión `resilience4cata-quarkus` (disponible desde 0.5.0) es una extensión de Quarkus normal, con un módulo de
ejecución y uno de despliegue. No añade nada a la ruta de la llamada: no hay interceptores de CDI. Sus pasos de
construcción hacen que las clases generadas por el procesador de anotaciones sean los beans que recibe tu
aplicación, así que una llamada cuesta lo mismo que sin Quarkus, más el proxy de cliente de ArC cuando el bean es de
ámbito normal.

**Requisitos:** Quarkus 3.40 o posterior, Quarkus 4 incluido (la extensión se compila con 3.40.1, la línea LTS actual,
y sus tests se ejecutan con 3.40.1 y con Quarkus 4.0) y Java 21.

## Instalación :id=install

Añade la extensión y, como para cualquier uso de las anotaciones, el procesador de anotaciones
([instalación](../start/installation.md)). La extensión trae `resilience4cata-core` y `resilience4cata-config`;
Quarkus encuentra su módulo de despliegue por sí solo.

<!-- tabs:start -->

#### **Gradle**

```groovy
dependencies {
    implementation enforcedPlatform("io.quarkus.platform:quarkus-bom:${quarkusPlatformVersion}")
    implementation platform('dev.resilience4cata:resilience4cata-bom:1.3.0')
    annotationProcessor platform('dev.resilience4cata:resilience4cata-bom:1.3.0')

    implementation 'dev.resilience4cata:resilience4cata-quarkus'
    compileOnly 'dev.resilience4cata:resilience4cata-annotations'
    annotationProcessor 'dev.resilience4cata:resilience4cata-processor'

    implementation 'dev.resilience4cata:resilience4cata-micrometer'   // opcional: métricas, con quarkus-micrometer
    testImplementation 'dev.resilience4cata:resilience4cata-testkit'  // opcional: ManualClock
}
```

#### **Gradle (Kotlin)**

```kotlin
dependencies {
    implementation(enforcedPlatform("io.quarkus.platform:quarkus-bom:${quarkusPlatformVersion}"))
    val r4cBom = platform("dev.resilience4cata:resilience4cata-bom:1.3.0")
    implementation(r4cBom)
    annotationProcessor(r4cBom)

    implementation("dev.resilience4cata:resilience4cata-quarkus")
    compileOnly("dev.resilience4cata:resilience4cata-annotations")
    annotationProcessor("dev.resilience4cata:resilience4cata-processor")

    implementation("dev.resilience4cata:resilience4cata-micrometer")   // opcional: métricas, con quarkus-micrometer
    testImplementation("dev.resilience4cata:resilience4cata-testkit")  // opcional: ManualClock
}
```

#### **Maven**

```xml
<!-- con resilience4cata-bom importado en <dependencyManagement>, junto al BOM de Quarkus -->
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-quarkus</artifactId>
</dependency>
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-annotations</artifactId>
  <scope>provided</scope>
</dependency>

<!-- en la configuración de maven-compiler-plugin -->
<annotationProcessorPaths>
  <path>
    <groupId>dev.resilience4cata</groupId>
    <artifactId>resilience4cata-processor</artifactId>
    <version>1.3.0</version>
  </path>
  <!-- annotationProcessorPaths sustituye al descubrimiento: lista también los demás procesadores que uses -->
</annotationProcessorPaths>
```

<!-- tabs:end -->

> Sin el procesador de anotaciones no se genera nada, así que el build falla con
> [`R4C-QK-008`](../errors.md#r4c-qk-008) por cada bean cuya clase o interfaz tiene anotaciones de resilience4cata pero
> no tiene clase generada, en vez de ejecutarlo sin protección. `quarkus.resilience4cata.allow-missing-processor=true`
> la desactiva. Con el registro de depuración de la extensión (`quarkus.log.category."dev.resilience4cata".level=DEBUG`)
> la construcción lista cada bean que conecta.

Las clases generadas se buscan en el índice de la aplicación, como los beans: un jar de biblioteca con clases
anotadas necesita un índice de Jandex (o `quarkus.index-dependency`), igual que para sus beans.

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

## Cada funcionalidad, al estilo de Quarkus :id=features

Un bean por política, tal como lo escribe una aplicación Quarkus: una clase anotada servida por un recurso de
Quarkus REST, sus ajustes en `application.properties` y sus rechazos convertidos en estados HTTP. Los atributos están
en la página de cada política; esta sección trata de lo que cambia en Quarkus. Cada bean de abajo se ejecuta en los
tests del proyecto, sobre HTTP.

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

Quarkus REST ejecuta un método que devuelve un valor simple en un hilo worker, así que la pausa entre intentos
bloquea ese hilo, nunca el event loop; un método que devuelve un `CompletionStage` reintenta sin bloquear nada.
`abortOn` enumera los fallos que otro intento no puede arreglar, como un código de moneda erróneo. Ajusta los intentos por entorno en `application.properties` (un prefijo `%prod.` o `%dev.` también vale):

<!-- snippet: quarkus-feature-retry-properties -->
```properties
resilience4cata.instances.feature-rates.retry.max-attempts=4
```

`maxAttempts` cuenta la primera llamada, a diferencia del `maxRetries` de SmallRye ([comparación](#smallrye)). Un
método reintentado de una clase anotada no puede ser también `@Transactional`
([R4C-QK-002](../errors.md#r4c-qk-002)): pon `@Transactional` en el bean repositorio al que llama, para que cada
intento tenga su propia transacción ([clases anotadas](#classes)). Atributos: [Retry](../policies/retry.md).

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

Un bean `@Singleton` no tiene proxy de cliente, así que la inyección por constructor funciona sin el constructor sin
parámetros que necesita una clase anotada `@ApplicationScoped` ([R4C-QK-005](../errors.md#r4c-qk-005)). Mientras el
breaker está abierto, las llamadas fallan al instante con `CallNotPermittedException`, que
[un mapper](#feature-rejections) convierte en un 503. El readiness check de `/q/health/ready` muestra el estado de
cada breaker y sigue UP; añade el id del breaker a `quarkus.resilience4cata.health.down-when-open` solo si la
instancia no sirve de nada sin esa dependencia ([métricas y salud](#observability)). Atributos:
[Circuit breaker](../policies/circuit-breaker.md).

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

El limitador acota las llamadas que hace esta instancia de la aplicación, por ejemplo para no pasarse de la cuota de
un proveedor; con varias réplicas, cada una tiene sus propios permisos. Agotados los permisos, la llamada falla con
`RateLimitExceededException`, que se mapea a un 429 [más abajo](#feature-rejections). Un `maxWait` hace que la
llamada espere su permiso: en un hilo worker eso bloquea el hilo, así que para un endpoint en el event loop devuelve
un `CompletionStage`, cuya espera no bloquea nada. Atributos: [Rate limiter](../policies/rate-limiter.md).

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

Los endpoints bloqueantes comparten el pool de workers de Quarkus (`quarkus.thread-pool.max-threads`): un bulkhead
evita que una dependencia lenta se quede con todos sus hilos, y la llamada que pasa del límite falla al instante con
`BulkheadFullException` (un 503 con el [mapper](#feature-rejections)). Con un `maxWait`, una llamada síncrona espera
en su hilo worker. Sustituye al `@Bulkhead(10)` de SmallRye, sin `@Asynchronous` ([comparación](#smallrye)).
Atributos: [Bulkhead](../policies/bulkhead.md).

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

En lugar de un `maxConcurrent` fijo, el límite sigue la latencia de la dependencia entre `minLimit` y `maxLimit`; una
llamada que lo supera falla con `AdaptiveLimitFullException` (un 503 con el [mapper](#feature-rejections)). Un test
que llena el límite necesita conocerlo, así que fíjalo en el perfil `%test`:

<!-- snippet: quarkus-feature-adaptive-limit-properties -->
```properties
%test.resilience4cata.instances.feature-search.adaptive-limit.initial-limit=2
%test.resilience4cata.instances.feature-search.adaptive-limit.min-limit=2
%test.resilience4cata.instances.feature-search.adaptive-limit.max-limit=2
```

La tarjeta de la Dev UI muestra el límite actual mientras cargas la aplicación en modo dev ([Dev UI](#dev-ui)).
Atributos: [Adaptive limit](../policies/adaptive-limit.md).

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

Un timeout síncrono interrumpe el hilo que ejecuta la llamada, así que deja los métodos con `@Timeout` síncrono en
hilos worker (endpoints bloqueantes, lo predeterminado para un tipo de retorno simple), nunca en el event loop. El
fallback recibe un `CallTimeoutException`, así que solo responde a los timeouts y los demás fallos siguen llegando al
llamador. Un método que devuelve un `CompletionStage` o un `CompletableFuture` no se interrumpe: su stage falla con
`CallTimeoutException`, lo que encaja con un endpoint en el event loop:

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

Sin fallback, el [mapper](#feature-rejections) convierte el timeout en un 504. Atributos:
[Timeout](../policies/timeout.md).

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

Un hedge necesita un método asíncrono (`CompletionStage`, `CompletableFuture` o `Mono`): si el primer intento no ha
respondido tras `delay`, empieza un segundo y gana la primera respuesta. Usa hedge solo en lecturas, porque la
dependencia recibe la petición dos veces. Los intentos siguientes empiezan en un hilo virtual nuevo, sin los
`ThreadLocal` del llamador, así que no cuentes con beans `@RequestScoped` dentro del método; un bean
[`ContextPropagator`](async.md#context) lleva ahí el MDC y otros thread-locals. SmallRye
Fault Tolerance no tiene hedging. Atributos: [Hedge](../policies/hedge.md).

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

El método de fallback se comprueba al compilar: su nombre, sus parámetros y su tipo de retorno. No puede ser
`private`, porque lo llama la subclase generada; su parámetro de excepción elige los fallos a los que responde
(`Exception` aquí, así que los `Error` se propagan). También responde a los rechazos, como un breaker abierto, que
suele ser lo que quieres para un fragmento de página. Sustituye al `@Fallback(fallbackMethod = …)` de SmallRye
([comparación](#smallrye)). Atributos: [Fallback](../policies/fallback.md).

### Combinar y ordenar :id=feature-combining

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

Las políticas se anidan en un orden fijo, sea cual sea el orden de las anotaciones: Fallback → Retry →
CircuitBreaker → RateLimiter → AdaptiveLimit → Timeout → Bulkhead → método. Así, cada intento pasa por el breaker
(que registra cada intento fallido) y tiene su propio timeout. `@PolicyOrder` mueve las capas indicadas al lugar de
la más externa de ellas: `{TIMEOUT, RETRY}` da un único plazo para todos los intentos y pausas juntos. Cuando la
misma pila se repite en varios beans, dale un nombre con un [bundle](bundles.md). Los ajustes de cada instancia
siguen viniendo de `application.properties` ([configuración](#configuration)).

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

Para código que no puedes anotar (un cliente de terceros, una lambda), inyecta el `ResilienceRegistry` de la
extensión y construye un `Pipeline` una sola vez, en el constructor: es inmutable y thread-safe. El registry es el
mismo que usan los beans anotados, con la configuración de la aplicación, los listeners, las métricas y, en los
tests, el `ManualClock` ([tests](#testing)). `execute` declara la excepción comprobada de la llamada, y el id del
pipeline da nombre a sus instancias. Consulta [API Pipeline](pipeline.md).

### Rechazos como estados HTTP :id=feature-rejections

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

Sin un mapper, cada rechazo es un 500. Los métodos `@ServerExceptionMapper` fuera de una clase recurso se aplican a
todos los recursos, y gana el tipo más específico: `RateLimitExceededException` recibe su 429 con `Retry-After`, y
los demás `CallRejectedException` (breaker abierto, bulkhead o adaptive limit llenos) un 503.
`CallTimeoutException` no es un rechazo (la llamada se ejecutó): mapéalo a un 504. Los rechazos están
preasignados y no tienen stack trace, así que lanzarlos cuesta poco y no hay nada que registrar en el log. Un `Uni`
fallido pasa por los mismos mappers ([beans reactivos](#reactive)).

## Configuración :id=configuration

Las políticas leen la configuración de la aplicación bajo `resilience4cata.` (o `r4c.`), con las claves de la
[referencia de configuración](../reference/configuration.md) en camelCase o kebab-case:

<!-- snippet: quarkus-properties -->
```properties
resilience4cata.defaults.retry.delay=50ms
resilience4cata.defaults.circuit-breaker.minimum-calls=20
resilience4cata.configs.slow.retry.delay=500ms
resilience4cata.instances.orders.circuit-breaker.failure-rate-threshold=25
resilience4cata.instances."dev.resilience4cata.quarkus.guide.PaymentsGateway#charge(java.lang.String,long)".timeout.value=3s
%dev.resilience4cata.defaults.retry.max-attempts=2
```

- Los valores vienen de SmallRye Config, así que funciona cualquier fuente de Quarkus: `application.properties`,
  YAML (`quarkus-config-yaml`), `.env`, propiedades del sistema, `-D` y expresiones (`${…}`).
- **Los perfiles son los de Quarkus**: `%dev.`, `%test.`, `%prod.` y los tuyos. Las claves propias de
  resilience4cata `profiles.<nombre>.*` siguen funcionando también.
- **La precedencia es la de Quarkus**: propiedades del sistema sobre variables de entorno sobre
  `application.properties`. Las variables de entorno usan los
  [nombres `R4C_` o `RESILIENCE4CATA_`](configuration.md) de `resilience4cata-config` (SmallRye no puede
  convertirlos de vuelta en claves camelCase). Un fichero `resilience4cata.properties` en el classpath se sigue
  leyendo, por debajo de todos ellos.
- Los **ids de instancia** que no sean solo letras, dígitos, `_` y `-` (el derivado
  `<tipo>#<método>(<tipos de parámetros>)`) van entre comillas dobles, como arriba.
- La configuración se lee una vez, al arrancar, como en todo resilience4cata: no hay recarga.
- Las claves bajo `quarkus.resilience4cata.` son los [interruptores](#switches) propios de la extensión.

**Validación al arrancar.** El registro se crea cuando arranca la aplicación, así que una clave desconocida o un
valor incorrecto la detiene con todos los problemas a la vez, y el fichero y la línea donde se puso cada clave:

```text
ERROR [io.quarkus.runtime.Application] Failed to start application
dev.resilience4cata.config.ConfigException: Invalid resilience4cata configuration (1 problem):
  [R4C-CFG-001] unknown key 'resilience4cata.defaults.retry.maxAtempts' (application.properties:2). Did you mean 'resilience4cata.defaults.retry.maxAttempts'? ...
```

Al arrancar también se comprueban las claves `resilience4cata.instances.<id>.*` frente a las instancias de
políticas creadas hasta ese momento ([`R4C-CFG-013`](../errors.md#r4c-cfg-013)). Quarkus crea los beans de forma
perezosa, así que por defecto es una advertencia (`quarkus.resilience4cata.verify-instances=warn`): los envoltorios
de las interfaces se crean al arrancar, pero las clases anotadas solo cuando se usan por primera vez, salvo que sean
beans `@Startup`. Pon `fail` cuando todas las clases protegidas se crean al arrancar.

## Customizers y listeners :id=beans

Un bean `ResilienceRegistryCustomizer` ajusta el builder del registro, por ejemplo una configuración con nombre en
código:

<!-- snippet: quarkus-customizer -->
```java
@Singleton
public class ResilienceSetup implements ResilienceRegistryCustomizer {

    @Override
    public void customize(ResilienceRegistry.Builder builder) {
        builder.retry("slow", retry -> retry.maxAttempts(5).delay(Duration.ofSeconds(1)));
    }
}
```

Los customizers se ejecutan en orden de `@Priority`, antes de las propiedades, así que las propiedades ganan:
`resilience4cata.configs.slow.retry.delay` de arriba sustituye el retraso del customizer y mantiene su
`maxAttempts`.

Cada bean `EventListener` se registra para el tipo de evento de sus tipos de bean (un listener sin tipo recibe
todos los eventos):

<!-- snippet: quarkus-listener -->
```java
@Produces
@Singleton
EventListener<CircuitBreakerEvent.StateTransition> breakerAlerts(Alerts alerts) {
    return transition -> alerts.send(transition.id() + " is now " + transition.to());
}
```

Un bean `Ticker` (el `ManualClock` del testkit) pasa a ser el reloj del registro. Una aplicación que produce su
propio bean `ResilienceRegistry` sustituye al de la extensión (entonces no se aplican customizers, listeners ni
métricas); el bean `ResilienceConfig` sigue ahí para construirlo con `config.applyTo(builder)`.

## Métricas y salud :id=observability

- **Métricas**: con `quarkus-micrometer` (y un registro como `quarkus-micrometer-registry-prometheus`) y
  `resilience4cata-micrometer`, los [medidores de Micrometer](micrometer.md) se registran solos y aparecen en
  `/q/metrics`. Sin Micrometer pero con `quarkus-opentelemetry` y `resilience4cata-opentelemetry`, se registran en
  su lugar las [métricas de OpenTelemetry](opentelemetry.md) (se prefiere Micrometer cuando están los dos, como hace
  SmallRye Fault Tolerance). Las llamadas exitosas no publican eventos, así que no cuestan nada.
- **Salud**: con `quarkus-smallrye-health`, la comprobación de preparación `resilience4cata` (`/q/health/ready`)
  informa del estado y la tasa de fallos de cada circuit breaker. Se mantiene **UP** con breakers abiertos: un
  breaker abierto es la aplicación protegiéndose de una dependencia que falla, no un motivo para sacarla del
  balanceo de carga. Lista los breakers que deben ponerla en DOWN en
  `quarkus.resilience4cata.health.down-when-open` (`*` para todos).
- No hay endpoint HTTP (en modo dev está la [tarjeta de la Dev UI](#dev-ui)): `registry.snapshot().toMap()` lo tiene todo, si quieres exponerlo, y `ResilienceEvents` el [historial de eventos](#dev-ui).

## Dev UI :id=dev-ui

En modo dev (`quarkus dev`, o `./gradlew quarkusDev`), la Dev UI en `/q/dev-ui` tiene una tarjeta de
resilience4cata. Su página *Policies* lista cada instancia de política que el registry creó hasta el momento, y se
actualiza cada dos segundos mientras la página está visible:

| Política | Qué muestra la página |
|---|---|
| Circuit breakers | estado, tasas de fallas y de llamadas lentas, llamadas en la ventana (fallidas, lentas) |
| Bulkheads | llamadas concurrentes contra el máximo, llamadas en espera |
| Rate limiters | permisos disponibles contra los permisos por período |
| Adaptive limits | algoritmo, límite actual y sus cotas, llamadas en curso, latencia de la última ventana y latencia de largo plazo |
| Retries, hedges | intentos máximos (y espera), las llamadas del presupuesto y los reintentos o hedges permitidos, cuando hay presupuesto |
| Timeouts | el timeout |

La mayoría de las instancias se crean en la primera llamada a su método (las de una clase anotada, al crearse el
bean), así que una política aparece una vez que se usó. Un valor que todavía no tiene sentido, como una tasa de fallas
antes de `minimumCalls`, se muestra como un guion.

La página también puede forzar la apertura de un circuit breaker, deshabilitarlo o reiniciarlo, como hace
`registry.circuitBreaker(id)`: útil para ver cómo se comporta la aplicación con una dependencia caída. El enlace
*Guide* de la tarjeta abre esta sección.

Con `quarkus.resilience4cata.events.buffer-size` mayor que 0 (desde 1.4.0), la página *Events* de la tarjeta lista
los últimos eventos de cada instancia, del más reciente al más antiguo: hora, instancia, tipo de evento
(`Retry.Retrying`, `CircuitBreaker.StateTransition`, …), sus campos y su falla. El valor por defecto, 0, no guarda
ninguno, porque el historial hace que cada rechazo, retry y fallback asigne su evento y conserva las fallas que
contiene ([costo y memoria](observability.md#history)); fíjalo solo para el modo dev:

```properties
%dev.quarkus.resilience4cata.events.buffer-size=50
```

El historial es un bean, `ResilienceEvents`, cuyo `history()` es el [`EventHistory`](observability.md#history), o
`null` cuando el tamaño es 0: inyéctalo para servir los eventos desde tu propio endpoint en los demás modos. Con un
productor propio de `ResilienceRegistry`, registra `history()` en él (`.listen(ResilienceEvent.class, history)`): si no,
la página queda vacía, y el arranque registra una advertencia.

Nada de esto existe fuera del modo dev: los build steps que agregan la tarjeta y su servicio JsonRPC corren solo en
desarrollo local, así que un build de tests o de producción no tiene ninguno de los dos.

## SmallRye Fault Tolerance frente a resilience4cata :id=smallrye

Quarkus trae su propia tolerancia a fallos, [SmallRye Fault Tolerance](https://quarkus.io/guides/smallrye-fault-tolerance)
(`quarkus-smallrye-fault-tolerance`, MicroProfile Fault Tolerance). Las dos funcionan en la misma aplicación, pero
no en el mismo método.

**Elige SmallRye Fault Tolerance** cuando quieras la opción integrada y estándar: portabilidad de MicroProfile,
`@Asynchronous` y tipos de retorno de Mutiny, configuración que se puede cambiar en ejecución, y nada que añadir a
la construcción.

**Elige resilience4cata** cuando quieras que el mismo código funcione fuera de CDI (Java simple, pruebas sin
contenedor, Spring Boot), anotaciones y configuración comprobadas al compilar y al arrancar con errores con código,
configuraciones con nombre, bundles, ajustes por instancia, clasificadores y hedging, llamadas sobre `this`
protegidas en clases anotadas, o su [sobrecoste](../performance.md).

**Mecanismo.** SmallRye Fault Tolerance es un interceptor de CDI; resilience4cata es código generado que la
extensión convierte en el bean. Ninguno protege un `new CardPayments()` que no haya creado CDI.

**Imports.** Las dos bibliotecas llaman a sus anotaciones `@Retry`, `@CircuitBreaker`, `@Timeout`, `@Bulkhead` y
`@Fallback`, y los IDE importan la primera coincidencia. Un método (o clase) que lleva anotaciones de las dos detiene
la construcción con [`R4C-QK-001`](../errors.md#r4c-qk-001) cuando SmallRye Fault Tolerance está instalado (una
advertencia si no). Prefiere una biblioteca por módulo, o un [bundle](bundles.md) como `@ExternalCall` para que los
nombres simples no aparezcan.

**Equivalencias.** Los valores por defecto también difieren: consulta la
[referencia de configuración](../reference/configuration.md).

| SmallRye / MicroProfile Fault Tolerance | resilience4cata |
|---|---|
| `@Retry(maxRetries = 3)` (reintentos tras la primera llamada) | `@Retry(maxAttempts = 4)` (intentos, el primero incluido) |
| `@Retry(delay = 200, delayUnit = ChronoUnit.MILLIS)` | `@Retry(delay = "200ms", backoff = Backoff.FIXED)` (el backoff por defecto es exponencial) |
| `@Retry(jitter = 200)` (± una duración) | `@Retry(jitter = Jitter.FULL)` (`NONE`, `FULL` o `EQUAL`, una parte de cada retraso) |
| `@Retry(maxDuration = 180000)` | `@Retry(maxDuration = "3m")` |
| `@Retry(retryOn = …, abortOn = …)` | `@Retry(retryOn = …, abortOn = …)` |
| `@ExponentialBackoff` | `@Retry(backoff = Backoff.EXPONENTIAL, multiplier = 2, maxDelay = "10s")` |
| `@CircuitBreaker(requestVolumeThreshold = 20, failureRatio = 0.5)` | `@CircuitBreaker(windowSize = 20, minimumCalls = 20, failureRateThreshold = 50)` (un porcentaje) |
| `@CircuitBreaker(delay = 5000)` | `@CircuitBreaker(waitInOpen = "5s")` |
| `@CircuitBreaker(successThreshold = 1)` | `@CircuitBreaker(halfOpenCalls = 1)` |
| `@CircuitBreaker(failOn = …, skipOn = …)` | `@CircuitBreaker(recordOn = …, ignoreOn = …)` |
| `@Timeout(value = 2, unit = ChronoUnit.SECONDS)` | `@Timeout("2s")` |
| `@Bulkhead(10)` | `@Bulkhead(maxConcurrent = 10)` |
| `@Bulkhead(value = 10, waitingTaskQueue = 10)` con `@Asynchronous` | `@Bulkhead(maxConcurrent = 10, maxWait = "…")` (espera un tiempo, síncrono o asíncrono) |
| `@RateLimit(value = 100, window = 1, windowUnit = ChronoUnit.SECONDS)` | `@RateLimiter(permits = 100, period = "1s")` |
| `@Fallback(fallbackMethod = "cached")` | `@Fallback(method = "cached")` |
| `@Fallback(MyHandler.class)` | `@Fallback(MyHandler.class)` (un `FallbackHandler`) |
| `@Asynchronous` con `CompletionStage` | basta con un tipo de retorno `CompletionStage`/`CompletableFuture` |
| `quarkus.fault-tolerance."<id>".retry.max-retries=5` | `resilience4cata.instances.<id>.retry.maxAttempts=6` |
| `quarkus.fault-tolerance.global.retry.max-retries=5` | `resilience4cata.defaults.retry.maxAttempts=6` |

Cambiar un valor en ejecución, que SmallRye permite, no tiene equivalente: resilience4cata resuelve la
configuración una sola vez, por diseño.

## Interruptores :id=switches

| Propiedad | Fase | Por defecto | Efecto |
|---|---|---|---|
| `quarkus.resilience4cata.beans.enabled` | construcción | `true` | Convertir las clases generadas en los beans (las subclases sustituyen a las clases anotadas, los envoltorios representan a los beans de interfaces) |
| `quarkus.resilience4cata.beans.exclude` | construcción | vacío | Clases de beans (con nombre completo) que se dejan como están |
| `quarkus.resilience4cata.allow-retry-inside-transaction` | construcción | `false` | Permitir `@Retry`/`@Hedge` en métodos `@Transactional` de clases anotadas en lugar de fallar con R4C-QK-002 |
| `quarkus.resilience4cata.allow-missing-processor` | construcción | `false` | Compilar aunque un bean tenga anotaciones de resilience4cata sin clase generada (sus políticas no se aplican) en lugar de fallar con R4C-QK-008 |
| `quarkus.resilience4cata.health.enabled` | construcción | `true` | La comprobación de preparación, cuando SmallRye Health está presente |
| `quarkus.resilience4cata.metrics.enabled` | construcción | `true` | Vincular el registro a Micrometer u OpenTelemetry |
| `quarkus.resilience4cata.context-propagation.enabled` | construcción | `true` | Llevar el contexto de OpenTelemetry al trabajo que los policies arrancan en otro hilo ([contexto](async.md#context-frameworks)) |
| `quarkus.resilience4cata.verify-instances` | ejecución | `warn` | `fail`, `warn` u `off` para claves de instancia que no coinciden con nada al arrancar |
| `quarkus.resilience4cata.health.down-when-open` | ejecución | vacío | Ids de breakers (o `*`) que ponen la comprobación en DOWN mientras están abiertos |

## Pruebas :id=testing

Produce un bean `ManualClock` en tus fuentes de prueba: las pausas de los reintentos, las esperas del bulkhead y del
rate limiter y los timeouts lo siguen, así que una prueba nunca duerme ([guía de pruebas](testing.md)).

<!-- snippet: quarkus-test-clock -->
```java
@Singleton
public class TestClock {

    @Produces
    @Singleton
    ManualClock clock() {
        return new ManualClock(); // retry pauses, waits and timeouts follow it instead of the system clock
    }
}
```

<!-- snippet: quarkus-test -->
```java
@Inject
OrderService orders;

@Inject
ManualClock clock;

@Inject
OrderRepository repository; // fails the first loads it is told to

@Test
void retriesWithoutSleeping() {
    repository.failNext(2);
    long before = clock.elapsed().toNanos();

    assertThat(orders.find("42")).isEqualTo(new Order("42"));
    assertThat(clock.elapsed().toNanos()).isGreaterThan(before); // the two pauses, on the manual clock
}
```

Un bean de ámbito normal se inyecta como proxy de cliente: lee y cambia su estado con métodos, nunca a través de
sus campos.

## Imágenes nativas :id=native

El procesador escribe metadatos de alcanzabilidad de GraalVM para cada clase generada, y `core` inicializa sus hilos
en segundo plano en ejecución, así que una construcción nativa (`-Dquarkus.native.enabled=true`) no necesita
configuración adicional: el código generado por ArC instancia las clases anotadas, y `Resilient.of` los envoltorios
de interfaces, que encuentra gracias a esos metadatos. La configuración se lee en ejecución. La CI del proyecto
construye la aplicación de esta guía como imagen nativa (Mandrel, la distribución de GraalVM de Quarkus, para JDK 25) y la prueba por HTTP: una clase
anotada, envoltorios de interfaces y de clientes REST, la comprobación de disponibilidad, las métricas, y métodos
`Mono` y `Flux` servidos con `Uni` y `Multi` ([beans reactivos](#reactive)).

## Coste por llamada :id=cost

El bean es la subclase generada, o el wrapper generado de una interfaz anotada: no se ejecuta ningún interceptor de
CDI en la llamada.

> [!MEASURED]
> AWS `c7g.xlarge` (Graviton3), Quarkus 3.40.1, resilience4cata 0.13.0 frente al rival más rápido con configuración
> equivalente, nanosegundos por llamada con 1 / 4 threads. El rival más rápido son los decoradores de
> Resilience4j 2.4.0 llamados a mano desde un bean, sin interceptor, en todas las filas salvo el timeout síncrono,
> donde es SmallRye Fault Tolerance (Resilience4j no tiene). resilience4cata asigna 0 B en todas las filas. De
> [Beans de framework y una comparación completa (2026-11-01)](../benchmarks.md#frameworks).

| Llamada | resilience4cata | Rival más rápido |
|---|---:|---:|
| Retry, el primer intento tiene éxito | 1.1 / 1.1 | 22.9 / 51.5 |
| Circuit breaker | 1.5 / 1.5 | 101.6 / 897.6 |
| Bulkhead | 20.4 / 270.2 | 20.3 / 460.8 |
| Timeout, llamada síncrona | 24.2 / 23.2 | 1510.2 / 2246.9 |
| Retry, breaker, rate limiter y bulkhead | 62.0 / 329.3 | 217.2 / 1067.9 |

Los interceptores de SmallRye Fault Tolerance cuestan de 0,3 a 1,9 µs y de 0,6 a 2,2 KB por llamada. Con un thread los
bulkheads empatan: los dos toman un slot con dos operaciones atómicas.

## Límites :id=limits

- Modo dev: todavía no se ha comprobado si una recarga en caliente vuelve a ejecutar el procesador de anotaciones. Si
  un cambio en las anotaciones parece ignorarse, reinicia el modo dev.
- Las clases anotadas de ámbito normal necesitan un constructor sin parámetros (o inyección por campo); las clases
  anotadas no pueden declarar productores.
- Envoltorios de interfaces: las llamadas sobre `this` dentro de la implementación no están protegidas; una interfaz
  anotada por bean; los métodos productores no se envuelven.
- Con clases anotadas, los interceptores de CDI como `@Transactional` se ejecutan fuera de las políticas; un método
  transaccional reintentado o con hedge detiene la construcción ([`R4C-QK-002`](../errors.md#r4c-qk-002)) salvo
  que se permita.
- Sin endpoint HTTP (solo la [tarjeta de la Dev UI](#dev-ui) en modo dev), sin recarga en caliente de la configuración, sin métricas por llamada.
