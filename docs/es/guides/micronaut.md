# Micronaut

Usa resilience4cata en una aplicación Micronaut 5: el código generado protege los beans anotados, el registro se
configura desde `application.yml` y el módulo de gestión de Micronaut obtiene un indicador de salud, un endpoint y
métricas.

El módulo `resilience4cata-micronaut` (disponible desde 0.5.0) no añade nada al camino de la llamada: no hay
advice `@Around` ni interceptores. Un bean protegido *es* la clase que generó el procesador de anotaciones, así que
una llamada cuesta lo mismo que sin Micronaut.

**Requisitos:** Micronaut 5.2 o posterior (el módulo se compila contra Micronaut core 5.2.0, y sus tests se
ejecutan tanto en core 5.2.0 como en la plataforma 5.2.2) y **Java 25**, que el propio Micronaut 5 exige. Este módulo es la única excepción a la base Java
21 de resilience4cata: se compila con `--release 25`; todos los demás módulos siguen en Java 21. Para Micronaut 4 y Java 21, mira
[Micronaut 4](#micronaut-4).

## Instalación :id=install

Añade el módulo y, como para cualquier uso de las anotaciones, el procesador de anotaciones
([instalación](../start/installation.md)). El módulo trae `resilience4cata-core` y `resilience4cata-config`. La
opción del compilador `-Ar4c.inject=micronaut` convierte las subclases generadas de las clases anotadas en beans de
Micronaut ([clases anotadas](#classes)); no hace falta si solo anotas interfaces.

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

Sin el plugin de Gradle de Micronaut, pon tú mismo `io.micronaut:micronaut-inject-java` en `annotationProcessor`,
con el BOM de la plataforma Micronaut. **El orden de los dos procesadores no importa**: el de Micronaut nunca
reclama anotaciones y el nuestro solo reclama las suyas, así que cada uno lo ve todo (el build del módulo compila
las mismas fuentes en los dos órdenes y compara el resultado). Lombok, si lo usas, va primero, como dice la propia
documentación de Micronaut ([con Lombok](annotated-classes.md#con-lombok)).

> Sin el procesador de anotaciones no se genera nada, así que crear un bean de una clase anotada falla con
> [`R4C-MN-007`](../errors.md#r4c-mn-007), y un `@ResilientBean` con [`R4C-RT-003`](../errors.md#r4c-rt-003), en vez de
> ejecutarlos sin protección. La comprobación lee los archivos de clase (las anotaciones tienen retención `CLASS`),
> así que no se ejecuta en una imagen nativa. `resilience4cata.micronaut.allow-missing-processor=true` la desactiva.

### Micronaut 4 :id=micronaut-4

En una aplicación Micronaut 4.10 sobre Java 21, depende de `resilience4cata-micronaut4` (desde 1.3.0) en lugar de
`resilience4cata-micronaut`; la BOM gestiona ambos. Es la misma integración, compilada desde las mismas fuentes para
Micronaut 4.10 y Java 21, así que esta guía vale igual: los mismos paquetes, propiedades, beans, códigos de error,
indicador de salud y endpoint. Pon solo uno de los dos módulos en el classpath.

```groovy
implementation 'dev.resilience4cata:resilience4cata-micronaut4'   // in place of resilience4cata-micronaut
```

Dos diferencias, ambas por lo que le falta a Micronaut 4:

- El compilador de Micronaut 4 no toma el tipo de bean que fija `@ResilientBean`, así que escríbelo al lado con
  `@Bean(typed = ...)`; sin él, el arranque falla con [`R4C-MN-001`](../errors.md#r4c-mn-001), que lo indica.

<!-- not-compiled: solo Micronaut 4; los tests de resilience4cata-micronaut4 compilan así sus fixtures -->
```java
@Singleton
@Bean(typed = Payments.class)        // Micronaut 4: next to @ResilientBean
@ResilientBean(Payments.class)
final class HttpPayments implements Payments { ... }
```

- Cuando una clase anotada y una subclase anotada de ella son beans, buscar la clase base sin calificador es ambiguo
  (Micronaut 5 lo resuelve a la subclase generada de la base). Marca la clase base `@Primary`, que su subclase
  generada también lleva, o inyéctala con calificador.

Se prueba en la plataforma Micronaut 4.10.0, la más antigua soportada, y en la última 4.10, con los mismos tests
del módulo de Micronaut 5. La CI del proyecto también construye una aplicación Micronaut 4 como imagen nativa y
prueba en ella los escenarios compartidos, las interfaces con `@ResilientBean`, la configuración desde YAML y los
métodos `Mono` y `Flux`.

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
`@ResilientBean` ([Micronaut 4](#micronaut-4)).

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

## Cada funcionalidad, al estilo de Micronaut :id=features

Cada política se muestra aquí en un bean tal como lo escribiría una aplicación Micronaut: una clase anotada compilada
con `-Ar4c.inject=micronaut` ([clases anotadas](#classes)), o una interfaz anotada cuya implementación lleva
`@ResilientBean` ([interfaces anotadas](#interfaces)). Las instancias se ajustan en `application.yml` bajo
`resilience4cata.instances.<id>` ([configuración](#configuration)), y cada una aparece en las métricas, en el indicador
de salud y en el endpoint `/resilience4cata` ([gestión](#management)). La lista completa de atributos está en la página
de cada política. En los snippets, `RemoteApi` representa tu cliente HTTP.

### Retry :id=feature-retry

Pon `@Retry` en el método del bean que hace la llamada remota. En una clase anotada también se reintentan las llamadas
sobre `this` (`products`, abajo), a diferencia del `@Retryable` propio de Micronaut. Dale un `name` a la política para
ajustarla bajo `resilience4cata.instances.<name>`: esas claves ganan a los valores de la anotación salvo que esté
`locked`. Cada reintento se cuenta en `r4c.retry.retries` ([Retry](../policies/retry.md)).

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

No pongas `@Transactional` en el mismo método de una clase anotada: la transacción de Micronaut envolvería todos los
intentos, así que el arranque falla con [`R4C-MN-005`](../errors.md#r4c-mn-005). Mueve la transacción al bean al que
llama el método reintentado, o declara el retry en una interfaz ([clases anotadas](#classes)).

### Circuit breaker :id=feature-circuit-breaker

Un breaker se comparte por nombre, así que los métodos y beans que llaman a una misma dependencia deberían usar el
mismo `name`. Aquí se declara en una interfaz y la implementación es un `@ResilientBean`: inyecta `PaymentGateway` y el
bean que recibes es el wrapper generado. Mientras el breaker está abierto, las llamadas fallan al instante con
`CallNotPermittedException`, sin llegar al proveedor ([Circuit breaker](../policies/circuit-breaker.md)).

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

`GET /resilience4cata/payments` muestra el estado del breaker, y `POST /resilience4cata/payments` con
`{"circuitBreaker": "force-open"}` o `{"circuitBreaker": "reset"}` lo abre o lo cierra a mano. El indicador de salud lo
lista y sigue en UP mientras está abierto, salvo que `payments` esté en
`resilience4cata.micronaut.health.down-when-open`; el gauge `r4c.circuitbreaker.state` y el contador
`r4c.circuitbreaker.transitions` lo siguen ([gestión](#management)).

### Rate limiter :id=feature-rate-limiter

Un rate limiter en un bean singleton es una única cuota para toda la instancia de la aplicación: cada petición,
controlador y tarea que llama al bean comparte sus permisos. Una llamada por encima de la cuota falla al instante con
`RateLimitExceededException`, que [un handler](#feature-rejections) convierte en `429 Too Many Requests`; con `maxWait`
la llamada espera al siguiente permiso en su lugar ([Rate limiter](../policies/rate-limiter.md)). Los rechazos se
cuentan en `r4c.calls.rejected` con `kind=ratelimiter`.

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

La cuota es por JVM: con tres réplicas del servicio, el proveedor ve hasta el triple de llamadas. Divide `permits` entre
el número de réplicas en el `application-<entorno>.yml` de cada entorno
(`resilience4cata.instances.geocoding.rate-limiter.permits`).

### Bulkhead :id=feature-bulkhead

Un bulkhead limita cuántas peticiones están a la vez dentro de una dependencia lenta, para que no se quede con todos
los hilos del executor bloqueante de Micronaut. Es un semáforo en el hilo del llamador, sin pool de hilos propio. Un
bulkhead lleno rechaza al instante con `BulkheadFullException` (503 con [los handlers de abajo](#feature-rejections)),
o espera hasta `maxWait` ([Bulkhead](../policies/bulkhead.md)). Los gauges `r4c.bulkhead.concurrent.calls` y
`r4c.bulkhead.max.concurrent` muestran lo cerca que está de llenarse.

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

Cuando no sabes cuántas llamadas concurrentes aguanta una dependencia, `@AdaptiveLimit` encuentra el límite a partir de
la latencia de las llamadas y rechaza el exceso al instante con `AdaptiveLimitFullException`. Acompáñalo de un
`@Timeout`: un timeout dentro del límite le indica que la dependencia está sobrecargada
([Adaptive limit](../policies/adaptive-limit.md)). En un método asíncrono, un future pendiente ocupa su lugar hasta
completarse, así que el límite cuenta llamadas en curso, no hilos. El gauge `r4c.adaptivelimit.limit` muestra dónde
está el límite.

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

Una interfaz `@Client` declarativa de Micronaut puede llevar las políticas ella misma
([Clientes HTTP declarativos](#declarative-clients)).

### Timeout :id=feature-timeout

Un `@Timeout` síncrono interrumpe el hilo que llama cuando la llamada dura demasiado. En un controlador ese hilo tiene
que ser del executor bloqueante, nunca del event loop de Netty: anota el controlador con
`@ExecuteOn(TaskExecutors.BLOCKING)` ([abajo](#feature-rejections)). En un método asíncrono, en cambio, el future falla
con `CallTimeoutException` y el future que devolvió el método se cancela. Si tu cliente HTTP tiene su propio timeout de
lectura, ponlo por debajo del `@Timeout` ([Timeout](../policies/timeout.md)).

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

Un timeout no tiene `name`: su id de instancia es `<tipo>#<método>(<tipos de parámetros>)`, escrito entre comillas
dobles dentro de las claves YAML ([configuración](#configuration)).

### Hedge :id=feature-hedge

`@Hedge` necesita un método asíncrono y una llamada idempotente: cuando el primer intento no tiene respuesta tras
`delay`, lanza un segundo y se queda con el primer éxito. Un controlador puede devolver el `CompletableFuture` tal cual,
así que ningún hilo espera a ninguno de los intentos. Los hedges están limitados por un presupuesto, que muestra el
snapshot del endpoint, y se cuentan en `r4c.hedge.hedged` y `r4c.hedge.won` ([Hedge](../policies/hedge.md)).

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

En una clase anotada, el método de fallback se ejecuta en el propio bean, así que puede usar los colaboradores
inyectados del bean, aquí una lista local de los más vendidos. Ve el resultado final: el último fallo cuando los
reintentos se rinden, o un rechazo. Usa `skipOn` para los fallos que deben seguir siendo errores, como una petición
incorrecta ([Fallback](../policies/fallback.md)). Una clase handler (`@Fallback(SomeHandler.class)`) se crea con su
constructor sin argumentos, no la crea Micronaut, así que no recibe inyección.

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

### Combinar y ordenar :id=feature-combining

Apila las anotaciones en un método. El orden en que las escribes no importa: las políticas se anidan en el
[orden por defecto](../policies/README.md#default-order), así que cada intento del retry pasa por el breaker y tiene su
propio timeout, y el bulkhead ocupa un lugar solo mientras el método se ejecuta. `@PolicyOrder` lo cambia para un
método: con `{TIMEOUT, RETRY}`, un único plazo cubre todos los intentos y pausas
([cambiar el orden](../policies/README.md#changing-the-order)). El fallback siempre queda por fuera.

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

Los dos métodos comparten el breaker `carrier`, así que los fallos de cualquiera de ellos lo abren para ambos.

### Pipeline :id=feature-pipeline

Para una llamada que no puedes anotar (una clase final de un proveedor, una lambda, una política elegida en tiempo de
ejecución), inyecta el `ResilienceRegistry` y construye un `Pipeline` una sola vez, en el constructor del bean. Su id es
el id de instancia: acepta las claves `resilience4cata.instances.<id>` como una política anotada, y aparece con ese id
en el endpoint y en las métricas ([API Pipeline](pipeline.md)). Sus instancias existen cuando Micronaut ha creado el
bean, así que con singletons perezosos sus claves solo se comprueban entonces ([configuración](#configuration)).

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

### Rechazos como estados HTTP :id=feature-rejections

Llama a los beans protegidos desde controladores que se ejecutan en el executor bloqueante, porque las pausas del
retry, las esperas del bulkhead y los timeouts síncronos bloquean el hilo:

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

Después asocia las excepciones una sola vez, para toda la aplicación, con beans `ExceptionHandler`. Los cuatro rechazos
comparten la superclase `CallRejectedException`, y Micronaut elige el handler cuyo tipo es el más cercano a la
excepción, así que el handler de `RateLimitExceededException` gana al general. El mensaje nombra la instancia.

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

Los métodos `@Error(exception = ...)` de un controlador hacen lo mismo, solo para ese controlador. Un stream de
server-sent events que falla antes de su primer evento recibe un 500 sean cuales sean los handlers
([beans reactivos](#reactive)). En los tests, el bean `ManualClock` ([tests](#testing)) mueve las pausas del retry, los
periodos del rate limiter, los timeouts y los hedges sin dormir.

## Configuración :id=configuration

Las políticas leen la configuración de la aplicación bajo `resilience4cata`, con las claves de la
[referencia de configuración](../reference/configuration.md) en kebab-case o camelCase:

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

- **Los ids de instancia** que no sean letras, dígitos, `_` y `-` (el derivado
  `<tipo>#<método>(<tipos de parámetros>)`) contienen puntos, que Micronaut leería como anidamiento: escribe el id
  entre comillas dobles dentro de la clave YAML, como arriba (`'"com.acme.StockClient#available(java.lang.String)"'`),
  o da a la política un `name`.
- **Las listas** (`retry-on`, `abort-on`, `record-on`, `ignore-on`) pueden ser listas YAML o valores separados por
  comas.
- **Los placeholders** (`${…}`) se resuelven.
- **La precedencia es la de Micronaut**: línea de comandos sobre propiedades del sistema sobre variables de entorno
  sobre `application-<entorno>.yml` sobre `application.yml`. Las variables de entorno usan los
  [nombres `R4C_` o `RESILIENCE4CATA_`](configuration.md) de `resilience4cata-config`, leídos tal cual y no a través
  de la traducción de Micronaut. Un archivo `resilience4cata.properties` en el class path se sigue leyendo, por
  debajo de todos ellos.
- **Entornos**: los de Micronaut (`application-prod.yml`) son la vía natural; las claves propias
  `profiles.<nombre>.*` de resilience4cata siguen funcionando también, por separado.
- La configuración se lee una vez, al arrancar, como en todo resilience4cata: no hay refresco, y los beans no son
  `@Refreshable`.

**Validación al arrancar.** La configuración y el registro son beans `@Context`, así que una clave desconocida o un
valor incorrecto detienen el arranque con todos los problemas a la vez, nombrando el archivo donde se fijaron
(Micronaut no conserva números de línea):

```text
Bean definition [dev.resilience4cata.config.ResilienceConfig] could not be loaded: Error instantiating bean of type [dev.resilience4cata.config.ResilienceConfig]

Message: Invalid resilience4cata configuration (2 problems):
  [R4C-CFG-001] unknown key 'resilience4cata.defaults.retry.max-atempts' (application.yml): ... Did you mean 'resilience4cata.defaults.retry.max-attempts'?
  [R4C-CFG-002] invalid value 'soon' for 'resilience4cata.defaults.retry.delay' (application.yml): ...
```

Al arrancar, cada clave `resilience4cata.instances.<id>.*` debe corresponder a una instancia de política
([`R4C-CFG-013`](../errors.md#r4c-cfg-013)). Micronaut crea los singletons de forma perezosa por defecto, así que
las instancias de la mayoría de los beans aún no existen en ese momento: una clave sin correspondencia solo se
registra como advertencia, que puede ser una falsa alarma. Cuando el contexto crea sus singletons de forma
anticipada (`eagerInitSingletons(true)`), las instancias de los singletons existen y una clave sin correspondencia
detiene el arranque, salvo que la aplicación tenga beans protegidos que no son singletons (`@Prototype`,
`@Refreshable`, ámbito de petición), cuyas instancias aparecen cuando se crean: entonces sigue siendo una
advertencia. `resilience4cata.micronaut.verify-instances` (`fail`, `warn`, `off`) se impone a todos estos casos.

## Personalizar el registro :id=beans

Personaliza el builder del registro al estilo de Micronaut, con un `BeanCreatedEventListener`, por ejemplo una
configuración con nombre en código:

<!-- snippet: micronaut-customizer -->
```java
@Singleton
BeanCreatedEventListener<ResilienceRegistry.Builder> slowBackends() {
    return event -> event.getBean().retry("slow", retry -> retry.maxAttempts(5).delay(Duration.ofSeconds(1)));
}
```

Los listeners se ejecutan en `@Order`, antes de la configuración, así que la configuración gana:
`configs.slow.retry.delay` de arriba sobrescribe el retraso del listener y mantiene su `maxAttempts`. Una clave
`defaults.<política>.*` reemplaza el `<política>Defaults(...)` de un listener para esa política.

Cada bean `EventListener` se registra para el tipo de evento de su firma genérica (un listener sin tipo recibe
todos los eventos):

<!-- snippet: micronaut-listener -->
```java
@Singleton
EventListener<CircuitBreakerEvent.StateTransition> breakerAlerts(Alerts alerts) {
    return transition -> alerts.send(transition.id() + " is now " + transition.to());
}
```

Los listeners se ejecutan en el hilo que causó el evento ([eventos](observability.md#events)). Un bean listener no
debe depender de un bean protegido: el registro necesita el listener, y el bean protegido necesita el registro.

Un bean `Ticker` (el `ManualClock` del testkit) pasa a ser el reloj del registro. Para construir el registro tú
mismo, declara un bean con `@Replaces(ResilienceRegistry.class)`; el bean `ResilienceConfig` sigue ahí para
aplicar la configuración con `config.applyTo(builder)`.

## Métricas, salud y el endpoint :id=management

- **Métricas**: con `resilience4cata-micrometer` en el class path y un bean `MeterRegistry` (de
  `micronaut-micrometer-core`), los [medidores de Micrometer](micrometer.md) se registran automáticamente. Las
  llamadas exitosas no publican eventos, así que no cuestan nada.
- **Salud**: con `micronaut-management`, el indicador de salud `resilience4cata` informa de cada circuit breaker
  (estado, tasas de fallos y de llamadas lentas, llamadas en la ventana). Se mantiene **UP** con breakers abiertos:
  un breaker abierto es la aplicación protegiéndose de una dependencia que falla, no un motivo para reiniciarla ni
  sacarla del balanceo de carga. Lista los breakers que deben ponerlo en DOWN (UNKNOWN mientras están semiabiertos)
  en `resilience4cata.micronaut.health.down-when-open` (`*` para todos). No es `@Liveness` ni `@Readiness`, así
  que solo cuenta en `/health`.
- **Endpoint**: `GET /resilience4cata` devuelve `registry.snapshot()` como JSON ([su forma](observability.md#snapshots)), y
  `GET /resilience4cata/{instance}` las políticas de un id de instancia. Los últimos eventos son un endpoint aparte ([historial de eventos](#events)). Como los
  endpoints del propio Micronaut, es sensible por defecto: configúralo con `endpoints.resilience4cata.enabled` y
  `endpoints.resilience4cata.sensitive`.
- **Forzar la apertura de un breaker, o reiniciarlo**: `POST /resilience4cata/{instance}` con
  `{"circuitBreaker": "force-open"}` llama a `forceOpen()` del breaker, que rechaza todas las llamadas hasta un
  reinicio, y `{"circuitBreaker": "reset"}` a su `reset()`, que lo devuelve a cerrado con la ventana vacía. La
  respuesta es el snapshot de la instancia tras el cambio: 404 si ningún circuit breaker tiene ese id, 400 con otro
  valor. Como la operación de escritura del endpoint `loggers` de Micronaut, sigue siendo sensible aunque las
  lecturas no lo sean, hasta que `endpoints.resilience4cata.write-sensitive` sea `false`.

### Historial de eventos :id=events

Desde 1.4.0, `resilience4cata.micronaut.events.buffer-size` mayor que 0 guarda los últimos eventos de cada id de
instancia en un bean [`EventHistory`](observability.md#history) y agrega el endpoint `resilience4cataevents`:
`GET /resilience4cataevents` devuelve los eventos de todas las instancias y `GET /resilience4cataevents/{instance}`
los de una, del más antiguo al más reciente (404 si ninguna política tiene ese id). Como el endpoint
`resilience4cata`, es sensible por defecto.

```yaml
resilience4cata:
  micronaut:
    events:
      buffer-size: 50
endpoints:
  resilience4cataevents:
    sensitive: false
```

Cada evento tiene su `id`, `type` (`Retry.Retrying`, `CircuitBreaker.StateTransition`, …), `time` y sus campos
([el JSON](observability.md#history)). El valor por defecto, 0, no guarda nada y no tiene endpoint, porque el
historial hace que cada rechazo, retry y fallback asigne su evento y conserva las fallas que contiene
([costo y memoria](observability.md#history)). Un valor que no es un número de 0 o más hace fallar el arranque
([`R4C-MN-006`](../errors.md#r4c-mn-006)). El historial usa el bean `Ticker` de la aplicación cuando hay uno. Un
registro propio (`@Replaces(ResilienceRegistry.class)`) construido a partir del `ResilienceRegistry.Builder` inyectado
lo llama; uno construido con `ResilienceRegistry.builder()` debe registrarlo
(`.listen(ResilienceEvent.class, history)`), si no, el endpoint queda vacío, y el arranque registra una advertencia.

### OpenTelemetry :id=opentelemetry

El módulo solo vincula Micrometer. Para exportar en su lugar las [métricas de OpenTelemetry](opentelemetry.md),
añade `dev.resilience4cata:resilience4cata-opentelemetry` y estos beans a una `@Factory`, junto a tu bean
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

El primer listener registra el listener de los contadores en el builder antes de construir el registry, el segundo
vincula los gauges cuando se crea el registry, y `preDestroy = "close"` elimina los gauges cuando el contexto se
detiene. Si Micrometer también está en el class path, pon `resilience4cata.micronaut.metrics.enabled=false` para
que los eventos no se cuenten dos veces.

## Interruptores :id=switches

| Propiedad | Por defecto | Efecto |
|---|---|---|
| `resilience4cata.micronaut.verify-instances` | `warn` (`fail` con singletons anticipados) | `fail`, `warn` u `off` para claves de instancia que no corresponden a ninguna instancia al arrancar |
| `resilience4cata.micronaut.exclude` | vacío | Nombres completos de clases de beans que se dejan en paz: no se envuelven, y no se revisan R4C-MN-004 ni R4C-MN-005. A diferencia del `exclude` de Spring y de Quarkus, no puede evitar que una clase anotada se reemplace por su subclase generada cuando se compila con `-Ar4c.inject=micronaut` (Micronaut elige las definiciones de beans antes de leer la configuración). Para correr una clase sin sus políticas en cualquier framework, apágalas: `resilience4cata.instances.<id>.<policy>.enabled=false` |
| `resilience4cata.micronaut.allow-retry-inside-transaction` | `false` | Permite `@Retry`/`@Hedge` en métodos transaccionales de clases anotadas (una transacción para todos los intentos) en lugar de fallar con R4C-MN-005 |
| `resilience4cata.micronaut.allow-missing-processor` | `false` | Crea un bean de una clase anotada que no tiene subclase generada (sus políticas no se aplican) en lugar de fallar con R4C-MN-007 |
| `resilience4cata.micronaut.health.enabled` | `true` | El indicador de salud |
| `resilience4cata.micronaut.health.down-when-open` | vacío | Ids de breakers (o `*`) que ponen la salud en DOWN mientras están abiertos |
| `resilience4cata.micronaut.metrics.enabled` | `true` | Registrar los medidores de Micrometer |
| `resilience4cata.micronaut.context-propagation.enabled` | `true` | Llevar el `PropagatedContext` de Micronaut al trabajo que los policies arrancan en otro hilo ([contexto](async.md#context-frameworks)) |

## Pruebas :id=testing

Da al contexto de pruebas un bean `ManualClock`: las pausas de reintento, las esperas del bulkhead y del rate
limiter y los timeouts lo siguen, así que una prueba nunca duerme ([guía de pruebas](testing.md)).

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

La clase de prueba se anota con `@MicronautTest` (de `micronaut-test-junit5`).

## Imágenes nativas :id=native

No hay nada que añadir para resilience4cata:

- el procesador de anotaciones escribe metadatos de alcanzabilidad de GraalVM para cada clase generada
  (`META-INF/native-image/dev.resilience4cata.generated/…`), que cubren `Resilient.of` para los beans
  `@ResilientBean`;
- con `-Ar4c.inject=micronaut`, las propias definiciones de beans de Micronaut crean las subclases generadas, sin
  reflexión;
- el endpoint sirve `ResilienceSnapshot.toMap()`, que core construye sin reflexión.

El CI del proyecto construye una imagen nativa de GraalVM 25 de una aplicación pequeña (una clase anotada, una
interfaz `@ResilientBean` con fallback, configuración YAML, health, métricas de Micrometer y el endpoint sobre
Netty, y métodos `Mono` y `Flux` de los dos estilos) con el plugin de Gradle de GraalVM y el procesador de
anotaciones `micronaut-graal` de Micronaut, y corre sus tests dentro de la imagen. Construye la tuya con el plugin de Gradle o de Maven de Micronaut, que
además incluye `application.yml` en la imagen. Las clases de excepción nombradas en la configuración externa
(`retry-on: com.acme.Busy`) se cargan por nombre: nómbralas en las anotaciones, o regístralas para reflexión. La
revisión de reintentos dentro de transacciones (`R4C-MN-005`) lee archivos de clase, así que una imagen nativa la
omite: se ejecuta en el build y las pruebas en la JVM. Los server-sent events en una imagen nativa necesitan una
entrada de reflexión que falta en los metadatos de Netty, ajena a resilience4cata: la primera respuesta chunked
fallaba con `Can't find '[touch]' in io.netty.util.ReferenceCountUtil` hasta que la aplicación registró los métodos
declarados de esa clase (`"allDeclaredMethods": true` en su `reachability-metadata.json`).

> [!MEASURED]
> En la imagen nativa de esa aplicación, resilience4cata añade 1,9 MB de imagen, 5 ms de arranque (32 ms frente a
> 27 ms hasta la primera respuesta) y 3–5 MB de RSS ([Huella en una imagen nativa](../benchmarks.md#native-footprint)).

## Coste por llamada :id=cost

Un bean de una clase anotada es su subclase generada, y a una interfaz anotada se llega a través de su wrapper
generado: no se ejecuta ningún interceptor en la llamada.

> [!MEASURED]
> AWS `c7g.xlarge` (Graviton3), JDK 25, Micronaut 5.2.2, resilience4cata 0.13.0 frente a los interceptores de
> resilience4j-micronaut 2.4.0 con configuración equivalente, nanosegundos por llamada con 1 / 4 threads.
> resilience4cata asigna 0 B en todas las filas. De
> [Beans de framework y una comparación completa (2026-11-01)](../benchmarks.md#frameworks).

| Llamada | resilience4cata | resilience4j-micronaut |
|---|---:|---:|
| Retry, el primer intento tiene éxito | 1.1 / 1.0 | 104.8 / 100.4 |
| Circuit breaker | 1.5 / 1.5 | 304.5 / 1500.7 |
| Bulkhead | 20.7 / 279.9 | 490.2 / 2797.8 |
| Retry, breaker, rate limiter y bulkhead | 62.1 / 268.2 | 1117.9 / 3474.8 |

Los `@Retryable` y `@CircuitBreaker` del propio Micronaut, medidos en la misma corrida, cuestan de 1,0 a 1,8 µs y de
2,3 a 3,6 KB por llamada.

## Límites :id=limits

- Micronaut tiene sus propios `@Retryable`, `@CircuitBreaker` y `@Fallback` en `io.micronaut.retry.annotation`:
  revisa los imports, un IDE puede elegir el equivocado. No los combines con los de resilience4cata en un mismo
  método.
- Interfaces anotadas: inyecta la interfaz; las llamadas sobre `this` dentro de la implementación no están
  protegidas; una interfaz anotada por `@ResilientBean`.
- Las clases anotadas necesitan `-Ar4c.inject=micronaut` para que Micronaut las cree, o un factory. Solo se deja
  fuera la definición de bean de la propia clase: los beans de subclases, los beans de la clase que crean métodos
  `@Factory` y el `@MockBean` de un test se mantienen. Las clases `@Factory` no pueden anotarse.
- No pongas políticas en clases de configuración (`@ConfigurationProperties`, `@EachProperty`). El procesador de
  Micronaut escribe sus metadatos de configuración una vez por ronda de compilación, y ve la subclase generada una
  ronda después, así que avisa `Error occurred writing configuration metadata`, lo que hace fallar un build con
  `-Werror`. Pon la configuración en su propia clase y las políticas en un bean que la reciba:
  `@EachBean(BackendConfig.class)` da un bean protegido por cada entrada de `@EachProperty`.
- Con clases anotadas, la AOP de Micronaut se ejecuta fuera de las políticas; un método transaccional reintentado o
  con hedge falla ([`R4C-MN-005`](../errors.md#r4c-mn-005)) salvo que se permita.
- Los métodos que el constructor llama sobre `this` se ejecutan antes de que las políticas estén listas
  ([clases anotadas](annotated-classes.md)).
- La única operación de escritura del endpoint es la de un breaker (`force-open`, `reset`); sin refresco de la
  configuración. El [historial de eventos](#events) está apagado por defecto. Micronaut 4 y Java 21: [Micronaut 4](#micronaut-4).

**Comparado con `micronaut-retry` y resilience4j-micronaut.** Ambos funcionan mediante la AOP `@Around` de
Micronaut: cada llamada interceptada pasa en tiempo de ejecución por una cadena de interceptores de métodos, y la
configuración se busca por método. Las políticas de resilience4cata son código generado que Micronaut solo
instancia. [Coste por llamada](#cost) las compara con resilience4j-micronaut y con las anotaciones del propio
Micronaut.
