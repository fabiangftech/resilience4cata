# Spring Boot

Usa resilience4cata en una aplicación Spring Boot 4: el código generado protege los beans anotados, el
registro se configura desde `application.yml` y Actuator obtiene un indicador de salud, un endpoint y métricas.

El módulo `resilience4cata-spring` (disponible desde 0.4.0) es una autoconfiguración de Spring Boot. No añade
nada al camino de la llamada: no hay proxies, aspectos ni interceptores. Un bean protegido *es* la clase que
generó el procesador de anotaciones, así que una llamada cuesta lo mismo que sin Spring.

**Requisitos:** Spring Boot 4.1 o posterior (probado en 4.1.0, la más antigua soportada, y en la última versión
4.1) y Java 21.
Para Spring Boot 3.5, mira [Spring Boot 3](#spring-boot-3).

## Instalación :id=install

Añade el módulo y, como para cualquier uso de las anotaciones, el procesador de anotaciones
([instalación](../start/installation.md)). El módulo trae `resilience4cata-core` y `resilience4cata-config`.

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

> Sin el procesador de anotaciones no se genera nada, así que el arranque falla con
> [`R4C-SPR-006`](../errors.md#r4c-spr-006): un bean cuya clase o interfaz tiene anotaciones de resilience4cata pero
> no tiene clase generada se ejecutaría sin protección. La comprobación lee los archivos de clase de los tipos de los
> beans (las anotaciones tienen retención `CLASS`). Para una imagen nativa se ejecuta durante el procesamiento AOT de
> Spring, en el build, que falla de la misma forma (desde 1.2.0); la imagen en sí no puede leer archivos de clase.
> `resilience4cata.spring.allow-missing-processor=true` la desactiva.

### Spring Boot 3 :id=spring-boot-3

En una aplicación Spring Boot 3.5, depende de `resilience4cata-spring-boot3` (desde 1.3.0) en lugar de
`resilience4cata-spring`; la BOM gestiona ambos. Es la misma autoconfiguración, compilada desde las mismas fuentes
para Spring Boot 3.5 y Java 21, así que todo lo de esta guía vale igual: los mismos paquetes, propiedades, beans,
códigos de error y endpoint. El indicador de salud es el de Spring Boot 3 (`spring-boot-actuator`), y Spring Boot 3 no
tiene grupos de servicios HTTP: crea tú los clientes `@HttpExchange` ([Clientes de servicio HTTP](#http-service-clients)).
Pon solo uno de los dos módulos en el classpath.

```groovy
implementation 'dev.resilience4cata:resilience4cata-spring-boot3'   // in place of resilience4cata-spring
```

Se prueba en Spring Boot 3.5.0, la más antigua soportada, y en la última versión 3.5, con los mismos tests del
módulo de Spring Boot 4, y la CI del proyecto ejecuta los escenarios compartidos de imagen nativa en una aplicación
Spring Boot 3.

## Clases anotadas :id=classes

Anota la clase misma. Es el estilo recomendado en Spring:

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

El procesador genera `OrderService$Resilient extends OrderService`, y la integración hace que Spring la
instancie dondequiera que una definición de bean nombre `OrderService` (escaneo de componentes, `@Import`,
`registerBean`). Así:

- el bean sigue siendo un `OrderService`: se inyecta por su clase, sus interfaces, `@Qualifier`, `List<…>`, y
  conserva su nombre, su ámbito y `@Primary` (en el ámbito de petición o de sesión, cada petición o sesión tiene
  su propia instancia de la clase generada, y todas comparten las políticas con nombre);
- las llamadas sobre `this` (`findAgain` llamando a `find`) pasan por las políticas, a diferencia de Spring AOP y
  del propio `@Retryable` de Spring;
- la inyección por constructor funciona como antes: los constructores generados reciben el `ResilienceRegistry`
  (inyectado por tipo) seguido de los parámetros originales, con sus nombres y anotaciones (`@Autowired` en uno de
  varios constructores, `@Qualifier`, `@Value`; ver [clases anotadas](annotated-classes.md#constructor-injection)).
  La inyección por campo y por setter y `@PostConstruct` se heredan.

Un método `@Bean` que devuelve `new OrderService(...)` produciría un bean sin protección, así que el arranque
falla con [`R4C-SPR-001`](../errors.md#r4c-spr-001): registra la clase en su lugar, o devuelve
`new OrderService$Resilient(registry, ...)` desde el método.

**Proxies sobre la clase.** La clase generada no es `final`, así que Spring aún puede poner un proxy basado en
clases alrededor (`@Transactional`, `@Cacheable`, `@Async`, beans con ámbito). El proxy queda fuera de las
políticas. Con transacciones eso supondría una sola transacción para todos los intentos, y cuando un intento
fallido la marca rollback-only, un intento posterior exitoso no puede hacer commit (`UnexpectedRollbackException`).
Por eso un método reintentado o con hedge que además es transaccional (`@Transactional` de Spring o de Jakarta, con
una propagación que se une a una transacción o la inicia) **detiene el arranque** con
[`R4C-SPR-004`](../errors.md#r4c-spr-004). Corrígelo declarando la política en una interfaz que implemente el bean
(el envoltorio de la interfaz queda fuera del proxy de transacciones: una transacción por intento), o moviendo
`@Transactional` a otro bean al que llame el método reintentado. Si lo que quieres es una sola transacción
compartida, pon `resilience4cata.spring.allow-retry-inside-transaction=true`. `@CircuitBreaker`, `@Timeout`,
`@RateLimiter` y `@Bulkhead` ejecutan la llamada una vez y no se comprueban. El override generado repite las
anotaciones del método que sobrescribe, así que un `@Transactional` de Jakarta a nivel de método (que Spring solo
lee en el método invocado) se aplica y se comprueba como el de Spring.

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

Un bean que implementa una interfaz anotada se reemplaza, una vez inicializado, por
`Resilient.of(StockClient.class, bean, registry)`. Inyecta la interfaz:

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

- El tipo del bean pasa a ser el envoltorio, que implementa solo `StockClient`: inyectar `HttpStockClient`
  falla, como con los proxies JDK, y el informe de arranque dice que inyectes la interfaz.
- El envoltorio se aplica después de todos los demás post-procesadores, así que envuelve sus proxies: una llamada
  reintentada a través de un proxy `@Transactional` obtiene una transacción nueva por intento.
- Las llamadas sobre `this` dentro de `HttpStockClient` no están protegidas (el envoltorio está fuera del objeto).
- Un bean con ámbito de petición o de sesión se envuelve una sola vez, alrededor de su proxy de ámbito: cada
  llamada llega a la instancia de la petición o la sesión en curso.
- Un bean que implementa dos interfaces anotadas, sin que una extienda a la otra, detiene el arranque con
  [`R4C-SPR-003`](../errors.md#r4c-spr-003). Un bean que ya es una clase generada (un método `@Bean` que devuelve
  él mismo `Resilient.of(...)`) se deja como está.
- Un bean del que depende un `BeanPostProcessor` de la aplicación se crea antes de que exista el post-procesador
  del envoltorio, así que quedaría sin envolver: el arranque se detiene con
  [`R4C-SPR-005`](../errors.md#r4c-spr-005). Inyéctalo en ese post-procesador con `ObjectProvider<StockClient>` o
  `@Lazy`. Las clases anotadas no se ven afectadas.

### Clientes de servicio HTTP :id=http-service-clients

Un cliente de servicio HTTP de Spring (`@HttpExchange`, registrado con `@ImportHttpServices`) es una interfaz
anotada cuya implementación crea Spring como un proxy. Pon las políticas en la interfaz: el proxy es un bean que la
implementa, así que se envuelve como cualquier otro.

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

- `RestClient` lanza `HttpServerErrorException` ante una respuesta 5xx y `ResourceAccessException` ante un error de
  E/S o un timeout de lectura: esas se reintentan y son fallos para el breaker. Una respuesta 4xx
  (`HttpClientErrorException`) no es ninguna de las dos cosas.
- Los fallbacks son métodos default de la interfaz; la clase generada los llama a través del proxy de Spring.

En Spring Boot 3, que no tiene grupos de servicios HTTP (`@ImportHttpServices`), o para construir tú el cliente,
créalo con `HttpServiceProxyFactory` y decláralo como bean: se envuelve igual.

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

Una interfaz `@FeignClient` funciona igual: Spring Cloud construye el proxy de Feign mediante un factory bean, y la
integración envuelve lo que devuelve el factory bean.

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

- Feign lanza `FeignClientException` ante una respuesta 4xx, `FeignServerException` ante una 5xx y
  `RetryableException` ante un error de E/S o un timeout de lectura. `abortOn` e `ignoreOn` dejan las respuestas 4xx
  fuera del retry y del breaker.
- El retryer propio de Spring Cloud OpenFeign está desactivado salvo que configures uno (`Retryer.NEVER_RETRY`).
  Mantenlo así, o cada intento de `@Retry` repetirá la petición por su cuenta.
- Pon el timeout de lectura del cliente (`spring.cloud.openfeign.client.config.prices.read-timeout`) por debajo de
  `@Timeout`: así una respuesta lenta termina como `RetryableException`, se reintenta, y el fallback responde tras el
  último intento.
- Deja `spring.cloud.openfeign.circuitbreaker.enabled` desactivado, su valor por defecto: el breaker de
  resilience4cata ocupa su lugar. Si lo activas, Spring Cloud CircuitBreaker envuelve cada fallo en
  `NoFallbackAvailableException`, así que `abortOn`, `ignoreOn` y el parámetro de excepción del fallback dejan de ver
  las excepciones de Feign: una respuesta 4xx se reintenta, y una respuesta lenta llega al llamador en vez de al
  fallback.
- Probado con Spring Cloud OpenFeign 5.1 sobre Spring Boot 4.2, y con 4.3 sobre Spring Boot 3.5.16 y 3.5.0. Cada
  tren de versiones de Spring Cloud admite una línea de Spring Boot y lo comprueba al arrancar; ninguno admite Spring
  Boot 4.1.
- En una imagen nativa, deja `spring.cloud.openfeign.lazy-attributes-resolution` desactivado: el procesamiento AOT
  de Spring Cloud OpenFeign no lo admite. Los atributos del cliente, `url` entre ellos, quedan entonces fijados en
  tiempo de build; un `RequestInterceptor` todavía puede cambiar el destino en ejecución (`RequestTemplate.target`).
  La CI del proyecto ejecuta un cliente OpenFeign en una imagen nativa de Spring Boot 4.2
  ([AOT e imágenes nativas](#aot)).
- Sin Spring, envuelve un cliente Feign con `Resilient.of` ([Feign](http-calls.md#feign)).

## Beans reactivos :id=reactive

Los beans cuyos métodos devuelven el `Mono` o el `Flux` de Reactor se protegen igual, tanto clases como interfaces anotadas, con `resilience4cata-reactor` en el classpath (no forma parte de `resilience4cata-all`: [instalación](../start/installation.md)). Cada suscripción es una llamada a través de las políticas; en un `Flux`, el retry y el fallback solo actúan antes del primer elemento, y `@Timeout` es el tiempo sin un elemento ([Project Reactor](reactor.md)).

<!-- snippet: spring-reactive-bean -->
```java
@Retry(name = "ticks", maxAttempts = 3, delay = "5ms", backoff = Backoff.FIXED, jitter = Jitter.NONE)
@Timeout("300ms")
@Bulkhead(name = "ticks", maxConcurrent = 1)
public Flux<String> ticks(String sku) {
    return backend.ticks(sku);
}
```

En WebFlux, devuelve el `Mono` o el `Flux` del bean desde el controller tal cual; un `Flux` se puede transmitir como server-sent events:

<!-- snippet: spring-reactive-endpoint -->
```java
@GetMapping(value = "/ticks/{sku}", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
Flux<String> ticks(@PathVariable String sku) {
    return quotes.ticks(sku);   // the bean's Flux as it is: server-sent events
}
```

- **El contexto de Reactor** que escribe un `WebFilter` (tracing, el `ReactiveSecurityContextHolder` de Spring Security, un request id) llega a cada intento y al fallback.
- **Un fallo antes del primer elemento** pasa por tus `@ExceptionHandler` como cualquier otro (un `CallTimeoutException` mapeado a 504, por ejemplo). Después del primer elemento de un stream la respuesta ya empezó, así que un fallo termina el stream.
- **Un cliente que se desconecta** cancela la llamada a través de cada política: se cancela el `Mono` o el `Flux` del delegado y el bulkhead libera su lugar.
- **Un `@Transactional` reactivo** alrededor de un método `Mono` o `Flux` con retry o hedge de una clase anotada hace fallar el arranque, como en los demás métodos ([R4C-SPR-004](../errors.md#r4c-spr-004)).

## Cada funcionalidad, al estilo de Spring :id=features

Cada política de esta sección está en un bean de Spring realista: una [clase anotada](#classes), con los valores que
ajustan los operadores en `application.yml`, bajo `resilience4cata.instances.<name>`. Una clave ahí gana al valor de la
anotación (salvo que la anotación diga `locked = true`), así que la anotación guarda valores por defecto razonables y
el YAML lo que cambia según el entorno; [configuración](#configuration) explica las claves, los ids y la precedencia, y
la página de cada política lista todos sus atributos. Todo este código se ejecuta en los tests del módulo, en una
sola aplicación Spring MVC con el YAML que se muestra.

### Retry :id=feature-retry

Reintenta lo que puede salir bien la próxima vez. Con el `RestClient` o el `RestTemplate` de Spring, eso es un
`ResourceAccessException` (un error de I/O) o un `HttpServerErrorException` (un 5xx), no un
`HttpClientErrorException` (un 4xx), que solo volvería a fallar; y solo operaciones que se pueden repetir sin riesgo.
Un método con retry de una clase anotada no puede ser `@Transactional`: todos los intentos compartirían una
transacción, así que el arranque falla con [`R4C-SPR-004`](../errors.md#r4c-spr-004) ([clases anotadas](#classes)
explica cómo resolverlo). Con Micrometer, los reintentos se cuentan en `r4c.retry.retries` y las llamadas que se
rinden en `r4c.retry.gave.up`, ambas con la etiqueta `name` ([Retry](../policies/retry.md) tiene todos los
atributos).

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

Dale un `name` al breaker: su configuración queda bajo una clave YAML corta, y el actuator lo muestra con ese id
(`GET /actuator/resilience4cata/inventory` devuelve su estado y sus tasas). Mientras está abierto, las llamadas fallan
al instante con `CallNotPermittedException` sin llegar al cliente: mapéala a 503 ([abajo](#feature-rejections)) o
añade un fallback. El health indicator lo lista pero sigue en UP mientras está abierto, salvo que lo nombres en
`resilience4cata.spring.health.down-when-open` ([actuator](#actuator)). Los valores por defecto (una ventana de 100
llamadas, todas necesarias antes de que cuenten las tasas) sirven para endpoints con mucho tráfico; con menos, baja
`window-size` y `minimum-calls` ([Circuit breaker](../policies/circuit-breaker.md)).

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

Un rate limiter mantiene la aplicación dentro de una cuota, como las llamadas por segundo que permite la API de un
partner. Cuenta las llamadas de una JVM, así que con varias réplicas de la aplicación dale a cada una su parte de la
cuota. Con `max-wait: 0s` (el valor por defecto) una llamada que supera la cuota falla al instante con
`RateLimitExceededException`, que el advice de [abajo](#feature-rejections) convierte en 429; un `max-wait` mayor hace
que quien llama espere un permiso, ocupando mientras tanto su hilo de request. Los rechazos se cuentan en
`r4c.calls.rejected` con `kind=ratelimiter` ([Rate limiter](../policies/rate-limiter.md)).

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

Un bulkhead limita las llamadas que corren a la vez en un método, para que una dependencia lenta no se quede con todos
los hilos de request de Tomcat o, con `spring.threads.virtual.enabled=true`, no se acumulen sin límite. En una
aplicación web deja `max-wait` en 0: una request que espera un lugar ocupa su hilo. Un bulkhead lleno lanza
`BulkheadFullException`, un `CallRejectedException` (503 [abajo](#feature-rejections)); el gauge
`r4c.bulkhead.concurrent.calls` y el endpoint muestran cuánto está ocupado ([Bulkhead](../policies/bulkhead.md)).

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

Úsalo en lugar de un bulkhead cuando no puedes elegir el número: un clúster de búsqueda compartido con otras
aplicaciones, un servicio que escala solo. El límite empieza en `initial-limit` y luego se mueve entre `min-limit` y
`max-limit` según cambia la latencia; una llamada por encima del límite actual falla al instante con
`AdaptiveLimitFullException` (503 [abajo](#feature-rejections)). El límite actual es el gauge
`r4c.adaptivelimit.limit` y aparece en la respuesta del endpoint (`GET /actuator/resilience4cata/search`). Como un
bulkhead, limita una JVM ([Adaptive limit](../policies/adaptive-limit.md)).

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

Un `@Timeout` síncrono interrumpe el hilo que ejecuta la llamada, aquí un hilo de request, y la llamada solo se
detiene si reacciona a la interrupción; el flag se limpia antes de lanzar `CallTimeoutException`. Por eso conserva los
timeouts de conexión y de lectura del propio cliente HTTP, con `@Timeout` como cota superior. Un fallback hermano que
recibe `CallTimeoutException` atiende solo los timeouts. En un método que devuelve un `CompletableFuture` no se
interrumpe nada: el future falla con `CallTimeoutException` y el future del cliente se cancela; devuelto desde un
controller de Spring MVC, el fallo llega igualmente a tu `@ExceptionHandler` (504 [abajo](#feature-rejections)).
`@Timeout` no tiene `name`, así que su clave YAML es el id derivado del método, entre corchetes
([Timeout](../policies/timeout.md)).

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

El hedge es para lecturas idempotentes a réplicas cuyas respuestas más lentas tardan mucho más que las habituales:
cuando el primer intento no responde tras `delay`, empieza un segundo, gana la primera respuesta y el future del otro
intento se cancela. El método debe devolver un `CompletableFuture` (o un `Mono`); devuélvelo tal cual desde el
controller. Fija `delay` en el YAML a partir de la latencia que mides, y vigila `r4c.hedge.hedged` y
`r4c.hedge.won`. Como un retry, un hedge en un método `@Transactional` de una clase anotada hace fallar el arranque
con [`R4C-SPR-004`](../errors.md#r4c-spr-004) ([Hedge](../policies/hedge.md)).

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

El fallback es la capa más externa, así que ve el resultado final: el último fallo cuando los reintentos se rinden, y
cada rechazo y cada timeout. Escríbelo como un método hermano del bean (no `private`): se ejecuta sobre el bean, así
que puede usar sus colaboradores inyectados. Una clase handler (`@Fallback(value = …)`) se crea con su constructor sin
argumentos, no la crea Spring, así que no recibe nada inyectado. Deja pasar con `skipOn` los fallos que deben ver tus
`@ExceptionHandler`, como un 4xx que indica un bug; cada fallback que responde se cuenta en `r4c.fallback.applied`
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

### Combinar y ordenar :id=feature-combining

Un stack típico en una llamada a otro servicio. Por defecto el breaker está dentro del retry y registra cada intento;
`@PolicyOrder({CIRCUIT_BREAKER, RETRY})` hace que registre cada operación una sola vez, y entonces un breaker abierto
rechaza la llamada antes del primer intento. El fallback sigue siendo el más externo sea cual sea el orden. Las
políticas con el mismo `name` comparten una entrada YAML, con una clave por política
([cambiar el orden](../policies/README.md#changing-the-order)).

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

Para código que no puedes anotar (un SDK de terceros, un cliente generado), inyecta el bean `ResilienceRegistry` y
construye un [`Pipeline`](pipeline.md) una vez, en el constructor; es inmutable y thread-safe, así que cada llamada lo
reutiliza. Sus políticas son las del registry: `resilience4cata.instances.geocoder.*` las configura, y aparecen en el
endpoint, las métricas y el health indicator igual que las anotadas. Un pipeline construido después del arranque (en
el primer uso, en un bean `@Lazy`) todavía no existe cuando se comprueban las claves de instancia: mira
`verify-instances` en [configuración](#configuration).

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

### Rechazos como estados HTTP :id=feature-rejections

Sin tratar, un rechazo es un 500 como cualquier otra excepción. Un `@RestControllerAdvice` le da a cada uno su
estado: `CallRejectedException`, el padre de todos los rechazos (breaker abierto, bulkhead o adaptive limit lleno,
rate limiter), pasa a 503; su subclase `RateLimitExceededException`, a 429 con `Retry-After`; y
`CallTimeoutException`, a 504, también para un `CompletableFuture` que devuelve un controller. Spring elige el
`@ExceptionHandler` más específico, sea cual sea el orden de los métodos. Los rechazos no tienen stack trace (cada
política lanza una y otra vez la misma instancia), e `id()` nombra la instancia que rechazó la llamada. Un `@Fallback`
en el método atiende el rechazo antes de que lo vea el advice.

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

## Configuración :id=configuration

Las políticas leen las propiedades de la aplicación bajo `resilience4cata`, con las claves de la
[referencia de configuración](../reference/configuration.md) en kebab-case o camelCase:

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

- Los **ids de instancia** con algo más que letras, dígitos, `_` y `-` (el derivado
  `<tipo>#<método>(<tipos de parámetros>)`) van entre corchetes, como Spring escribe las claves de mapas:
  `"[com.acme.StockClient#available(java.lang.String)]"` en YAML,
  `resilience4cata.instances[com.acme.StockClient#available(java.lang.String)].timeout.value=3s` en
  `.properties`.
- Las **listas** (`retry-on`, `abort-on`, `record-on`, `ignore-on`) pueden ser listas YAML o valores separados
  por comas.
- Los **placeholders** (`${…}`) se resuelven.
- **La precedencia es la de Spring**: argumentos de línea de comandos y propiedades de prueba sobre propiedades
  del sistema sobre variables de entorno sobre `application-<perfil>.yml` sobre `application.yml`. Las variables
  de entorno usan los [nombres `R4C_` o `RESILIENCE4CATA_`](configuration.md) de `resilience4cata-config`. Un
  fichero `resilience4cata.properties` en el class path se sigue leyendo, por debajo de todos ellos.
- **Perfiles**: los documentos de perfil de Spring (`application-prod.yml`, `spring.config.activate.on-profile`)
  son la vía natural; las claves `profiles.<nombre>.*` propias de resilience4cata siguen funcionando
  (`resilience4cata.profiles.active: ${spring.profiles.active:}` las une).
- La configuración se lee una vez, al arrancar, como en todo resilience4cata: no hay recarga.

**Validación al arrancar.** Una clave desconocida o un valor incorrecto detienen el arranque con todos los
problemas a la vez, con el fichero y la línea donde se fijaron:

```text
***************************
APPLICATION FAILED TO START
***************************

Description:

Invalid resilience4cata configuration (1 problem):

    [R4C-CFG-001] unknown key 'resilience4cata.defaults.retry.max-atempts' (class path resource [application.yml] - 4:20). Did you mean 'resilience4cata.defaults.retry.max-attempts'? ...
```

Una vez creados los singletons, cada clave `resilience4cata.instances.<id>.*` debe corresponder a una instancia de
política, o el arranque falla con [`R4C-CFG-013`](../errors.md#r4c-cfg-013). Con beans perezosos o pipelines
construidos más tarde, pon `resilience4cata.spring.verify-instances=warn` (el valor por defecto con
`spring.main.lazy-initialization=true`).

El módulo incluye metadatos de configuración de Spring Boot para las claves `defaults` y los interruptores de
abajo, que los IDE que los leen usan para completarlas y documentarlas.

## Customizers y listeners :id=beans

Un bean `ResilienceRegistryCustomizer` ajusta el builder del registro, por ejemplo una config con nombre en código:

<!-- snippet: spring-customizer -->
```java
@Bean
ResilienceRegistryCustomizer slowBackends() {
    return builder -> builder.retry("slow", retry -> retry.maxAttempts(5).delay(Duration.ofSeconds(1)));
}
```

Los customizers se ejecutan en `@Order`, antes que las propiedades, así que ganan las propiedades:
`configs.slow.retry.delay` de arriba reemplaza el delay del customizer y conserva su `maxAttempts`. Una clave
`defaults.<política>.*` reemplaza el `<política>Defaults(...)` de un customizer para esa política.

Cada bean `EventListener` se registra para el tipo de evento de su firma genérica (un listener sin tipo recibe
todos los eventos):

<!-- snippet: spring-listener -->
```java
@Bean
EventListener<CircuitBreakerEvent.StateTransition> breakerAlerts(Alerts alerts) {
    return transition -> alerts.send(transition.id() + " is now " + transition.to());
}
```

Los listeners se ejecutan en el hilo que causó el evento ([eventos](observability.md#events)). Un bean listener no
debe depender de un bean protegido: el registro necesita el listener, y el bean protegido necesita el registro.

Un bean `Ticker` (el `ManualClock` del testkit) pasa a ser el reloj del registro. Una aplicación que define su
propio bean `ResilienceRegistry` reemplaza al autoconfigurado (entonces no se aplican customizers ni beans
listener); el bean `ResilienceConfig` sigue disponible para construirlo con `config.applyTo(builder)`.

## Métricas, salud y el endpoint :id=actuator

- **Métricas**: con `resilience4cata-micrometer` en el class path y un bean `MeterRegistry` (el de Spring Boot
  Actuator), los [medidores de Micrometer](micrometer.md) se registran solos. Las llamadas exitosas no publican
  eventos, así que no cuestan nada. No hay observaciones por llamada (`ObservationRegistry`): una por llamada
  reservaría memoria y leería el reloj en cada éxito.
- **Salud**: el indicador de salud `resilience4cata` informa de cada circuit breaker (estado, tasas de fallos y
  de llamadas lentas, llamadas en la ventana). Sigue **UP** con breakers abiertos: un breaker abierto es la
  aplicación protegiéndose de una dependencia que falla, no un motivo para reiniciarla ni sacarla del balanceo.
  Lista los breakers que deben ponerlo DOWN (UNKNOWN mientras están semiabiertos) en
  `resilience4cata.spring.health.down-when-open` (`*` para todos). No forma parte de los grupos liveness ni
  readiness salvo que lo añadas.
- **Endpoint**: `GET /actuator/resilience4cata` devuelve `registry.snapshot()` como JSON ([su forma](observability.md#snapshots)), y
  `GET /actuator/resilience4cata/{instance}` las políticas de un id de instancia. Los últimos eventos son un endpoint
  aparte ([historial de eventos](#events)). Exponlo como cualquier endpoint: `management.endpoints.web.exposure.include=health,resilience4cata`.
- **Forzar la apertura de un breaker, o reiniciarlo**: `POST /actuator/resilience4cata/{instance}` con
  `{"circuitBreaker": "force-open"}` llama a `forceOpen()` del breaker, que rechaza todas las llamadas hasta un
  reinicio, y `{"circuitBreaker": "reset"}` a su `reset()`, que lo devuelve a cerrado con la ventana vacía. La
  respuesta es el snapshot de la instancia tras el cambio: 404 si ningún circuit breaker tiene ese id, 400 con otro
  valor. El acceso al endpoint es de solo lectura por defecto, así que la operación solo responde con
  `management.endpoint.resilience4cata.access=unrestricted`. Mantenla detrás de la seguridad del actuator.

### Historial de eventos :id=events

Desde 1.4.0, `resilience4cata.spring.events.buffer-size` mayor que 0 guarda los últimos eventos de cada id de
instancia en un bean [`EventHistory`](observability.md#history) y agrega el endpoint `resilience4cataevents`, de solo
lectura: `GET /actuator/resilience4cataevents` devuelve los eventos de todas las instancias y
`GET /actuator/resilience4cataevents/{instance}` los de una, del más antiguo al más reciente (404 si ninguna política
tiene ese id).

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

El valor por defecto, 0, no guarda nada y no tiene endpoint: los endpoints de eventos de Resilience4j están encendidos
por defecto, estos no, porque el historial hace que cada rechazo, retry y fallback asigne su evento y conserva las
fallas que contiene ([costo y memoria](observability.md#history)). Un tamaño negativo hace fallar el arranque
([`R4C-SPR-007`](../errors.md#r4c-spr-007)). El historial usa el bean `Ticker` de la aplicación cuando hay uno, así
que sigue a un reloj manual en los tests; un bean `EventHistory` propio lo reemplaza. Con un bean `ResilienceRegistry`
propio, registra el historial en él (`.listen(ResilienceEvent.class, history)`): si no, el endpoint queda vacío, y el
arranque registra una advertencia.

### OpenTelemetry :id=opentelemetry

La autoconfiguración solo vincula Micrometer. Para exportar en su lugar las [métricas de OpenTelemetry](opentelemetry.md),
añade `dev.resilience4cata:resilience4cata-opentelemetry` y tres beans junto a tu bean `OpenTelemetry`:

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

El customizer registra el listener de los contadores antes de construir el registry, los gauges se vinculan cuando
ya existen todos los singletons, y el bean de métricas se cierra con el contexto, lo que elimina los gauges. Si
Micrometer también está en el class path, pon `resilience4cata.spring.metrics.enabled=false` para que los eventos
no se cuenten dos veces.

## Interruptores :id=switches

| Propiedad | Por defecto | Efecto |
|---|---|---|
| `resilience4cata.spring.wrap` | `true` | Reemplaza los beans de interfaces anotadas por su envoltorio |
| `resilience4cata.spring.exclude` | vacío | Nombres de beans que dejar tal cual: sin subclase, sin envoltorio, sin comprobaciones |
| `resilience4cata.spring.allow-retry-inside-transaction` | `false` | Permite `@Retry`/`@Hedge` en métodos transaccionales de clases anotadas (una transacción para todos los intentos) en lugar de fallar con R4C-SPR-004 |
| `resilience4cata.spring.allow-missing-processor` | `false` | Arranca aunque un bean tenga anotaciones de resilience4cata sin clase generada (sus políticas no se aplican) en lugar de fallar con R4C-SPR-006 |
| `resilience4cata.spring.verify-instances` | `fail` (`warn` con inicialización perezosa) | `fail`, `warn` u `off` para claves de instancia que no corresponden a nada |
| `resilience4cata.spring.health.down-when-open` | vacío | Ids de breakers (o `*`) que ponen la salud en DOWN mientras están abiertos |
| `resilience4cata.spring.metrics.enabled` | `true` | Registra los medidores de Micrometer |
| `resilience4cata.spring.context-propagation.enabled` | `false` | Registra un `MicrometerContextPropagator` cuando `io.micrometer:context-propagation` está en el class path ([contexto](async.md#context-frameworks)) |
| `management.health.resilience4cata.enabled` | `true` | El indicador de salud |

## Pruebas :id=testing

Declara un bean `ManualClock`: las pausas de retry, las esperas de bulkhead y rate limiter y los timeouts lo
siguen, así que una prueba nunca duerme ([guía de pruebas](testing.md)).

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

Dobles de prueba de beans protegidos:

- `@MockitoBean` reemplaza el bean por el mock sin envolver, sin las políticas, para una interfaz o una clase
  anotada.
- `@MockitoSpyBean` sobre una interfaz anotada también inyecta el spy sin envolver, así que `verify(spy)` funciona;
  sobre una clase anotada el spy conserva las políticas.
- Un contexto de test compartido por varias clases de test comparte un registry, así que un breaker abierto sigue
  abierto entre ellas: reinícialo con `registry.circuitBreaker(id).reset()`, o usa `@DirtiesContext`.


## AOT e imágenes nativas :id=aot

Spring AOT (el paso de procesamiento de una imagen nativa, o de una aplicación JVM optimizada con AOT) funciona:

- el reemplazo de las clases anotadas ocurre mientras se procesan las definiciones de beans, así que el código
  generado llama directamente a `new OrderService$Resilient(...)`, y el post-procesador que las reemplazó queda
  fuera del contexto optimizado;
- los beans de interfaces se siguen envolviendo en tiempo de ejecución con `Resilient.of`, que encuentra
  `StockClient$Resilient` por nombre. El procesador de anotaciones escribe metadatos de alcanzabilidad de GraalVM
  para cada clase generada (`META-INF/native-image/dev.resilience4cata.generated/…`), así que no hacen falta
  hints de Spring en tiempo de ejecución;
- las propiedades se leen en tiempo de ejecución, pero las condiciones se fijan al compilar, como en todo Spring
  AOT: `resilience4cata.spring.metrics.enabled`, `management.health.resilience4cata.enabled`, la exposición del
  endpoint, y `resilience4cata.spring.exclude` para las clases anotadas.

Spring Boot 4 necesita GraalVM 25 o posterior para imágenes nativas. El CI del proyecto construye una imagen
nativa de una aplicación pequeña (una clase anotada, una interfaz envuelta con fallback, configuración YAML, el
health, las métricas y el endpoint resilience4cata de Actuator sobre Tomcat, y métodos `Mono` y `Flux` de los dos
estilos servidos por Spring MVC) con los plugins de Gradle de Spring Boot y de GraalVM, y corre sus tests dentro de
la imagen.

> [!MEASURED]
> En la imagen nativa de esa aplicación, resilience4cata añade 1,9 MB de imagen, 11 ms de arranque (78 ms frente a
> 67 ms hasta la primera respuesta) y 9–11 MB de RSS ([Huella en una imagen nativa](../benchmarks.md#native-footprint)).

## Coste por llamada :id=cost

Un bean protegido es la subclase o el wrapper generado, así que una llamada a través de Spring cuesta lo mismo que la
política sin él: no se ejecuta ningún aspecto ni proxy en la llamada.

> [!MEASURED]
> AWS `c7g.xlarge` (Graviton3), Spring Boot 4.1.2, resilience4cata 0.13.0 frente a los aspectos de
> resilience4j-spring-boot4 2.4.0 con configuración equivalente, nanosegundos por llamada con 1 / 4 threads.
> resilience4cata asigna 0 B en todas las filas. De
> [Beans de framework y una comparación completa (2026-11-01)](../benchmarks.md#frameworks).

| Llamada | resilience4cata | Aspectos de Resilience4j |
|---|---:|---:|
| Retry, el primer intento tiene éxito | 1.1 / 1.1 | 1346.0 / 1530.9 |
| Circuit breaker | 1.5 / 1.4 | 1737.0 / 2142.5 |
| Bulkhead | 20.4 / 280.4 | 1687.7 / 4411.2 |
| Retry, breaker, rate limiter y bulkhead | 62.1 / 289.6 | 6104.4 / 8317.4 |

Los aspectos de Resilience4j además asignan de 1,6 a 6,3 KB por llamada: su pointcut es dinámico, y evaluarlo carga
una clase por nombre en cada llamada.

## Límites :id=limits

- Las interfaces anotadas cambian el tipo del bean al envoltorio: inyecta la interfaz. Las llamadas sobre `this`
  dentro de la implementación no están protegidas. Una interfaz anotada por bean.
- Los métodos `@Bean` deben devolver ellos mismos la clase generada; una clase `@Configuration` completa con
  métodos `@Bean` no puede anotarse ([`R4C-SPR-002`](../errors.md#r4c-spr-002)).
- Con clases anotadas, los proxies basados en clases como `@Transactional` quedan fuera de las políticas; un
  método transaccional reintentado o con hedge detiene el arranque ([`R4C-SPR-004`](../errors.md#r4c-spr-004))
  salvo que se permita. La comprobación lee los ficheros de clase, así que una imagen nativa la omite: se ejecuta en
  el build y las pruebas en la JVM.
- Los métodos que el constructor llama sobre `this` se ejecutan antes de que se preparen las políticas
  ([clases anotadas](annotated-classes.md)).
- Sin observaciones por llamada, sin recarga en caliente de la configuración. El [historial de eventos](#events)
  está apagado por defecto.
- Los reinicios de Spring Boot DevTools funcionan: cada reinicio usa las clases generadas del nuevo class loader de
  reinicio, y el trabajo que la librería ejecuta después (el siguiente intento de un retry, un timeout async) corre
  con ese loader. Un reinicio construye un registro nuevo, así que las políticas empiezan de cero (breakers cerrados,
  ventanas vacías). Un cambio en las anotaciones se aplica cuando el build que vigila DevTools vuelve a ejecutar el
  procesador de anotaciones (el build de Gradle o Maven lo hace).
