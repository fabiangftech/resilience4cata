# Spring Boot: cada política

Cada política sobre un bean realista de Spring Boot, con los valores que se ajustan desde la configuración.

## Cada funcionalidad, al estilo de Spring :id=features

Cada política de esta sección está en un bean de Spring realista: una [clase anotada](spring-beans.md#classes), con los valores que
ajustan los operadores en `application.yml`, bajo `resilience4cata.instances.<name>`. Una clave ahí gana al valor de la
anotación (salvo que la anotación diga `locked = true`), así que la anotación guarda valores por defecto razonables y
el YAML lo que cambia según el entorno; [configuración](spring-configuration.md#configuration) explica las claves, los ids y la precedencia, y
la página de cada política lista todos sus atributos. Todo este código se ejecuta en los tests del módulo, en una
sola aplicación Spring MVC con el YAML que se muestra.

### Retry :id=feature-retry

Reintenta lo que puede salir bien la próxima vez. Con el `RestClient` o el `RestTemplate` de Spring, eso es un
`ResourceAccessException` (un error de I/O) o un `HttpServerErrorException` (un 5xx), no un
`HttpClientErrorException` (un 4xx), que solo volvería a fallar; y solo operaciones que se pueden repetir sin riesgo.
Un método con retry de una clase anotada no puede ser `@Transactional`: todos los intentos compartirían una
transacción, así que el arranque falla con [`R4C-SPR-004`](../errors.md#r4c-spr-004) ([clases anotadas](spring-beans.md#classes)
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
`resilience4cata.spring.health.down-when-open` ([actuator](spring-observability.md#actuator)). Los valores por defecto (una ventana de 100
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
`verify-instances` en [configuración](spring-configuration.md#configuration).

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
