# Spring Boot: cada política

Cada política sobre un bean realista de Spring Boot, con los valores que se ajustan desde la configuración.

Cada política de esta sección está en un bean de Spring realista: una [clase anotada](spring-beans.md#classes), con los valores que
ajustan los operadores en `application.yml`, bajo `resilience4cata.instances.<name>`. Una clave ahí gana al valor de la
anotación (salvo que la anotación diga `locked = true`), así que la anotación guarda valores por defecto razonables y
el YAML lo que cambia según el entorno; [configuración](spring-configuration.md#configuration) explica las claves, los ids y la precedencia, y
la página de cada política lista todos sus atributos. Todo este código se ejecuta en los tests del módulo, en una
sola aplicación Spring MVC con el YAML que se muestra. En cada sección la política va de la anotación, a su YAML, a combinada con las políticas con que se suele usar.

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

**Combinada.** El endpoint de seguimiento de un transportista que a veces se cuelga en vez de fallar.

<!-- snippet: spring-feature-retry-combined -->
```java
@Retry(name = "tracking", maxAttempts = 3, delay = "200ms",
        retryOn = {ResourceAccessException.class, HttpServerErrorException.class, CallTimeoutException.class})
@Timeout("1s")   // per attempt: a hung attempt is cut and the next one starts
public String track(String parcelId) {
    return carrier.track(parcelId);
}
```

El timeout está dentro del retry, así que cada intento tiene su propio segundo: un intento colgado se interrumpe, falla con `CallTimeoutException` y, como está en `retryOn`, empieza el siguiente intento. Un 4xx sigue sin reintentarse.

Desde los valores por defecto: [Retry](../policies/retry.md#simple-to-complete). Paso a paso: [Combinar políticas](combining.md#timeout).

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

**Combinada.** Una API de bodega que corta conexiones de vez en cuando, y a veces está caída por minutos.

<!-- snippet: spring-feature-circuit-breaker-combined -->
```java
@Retry(name = "warehouse", maxAttempts = 2, delay = "100ms", retryOn = ResourceAccessException.class)
@CircuitBreaker(name = "warehouse")   // inside the retry: it records every attempt
public int available(String sku) {
    return warehouse.available(sku);
}
```

<!-- snippet: spring-feature-circuit-breaker-combined-yaml -->
```yaml
resilience4cata:
  instances:
    warehouse:               # one name: the retry and the breaker keys sit together
      retry.max-attempts: 2
      circuit-breaker:
        window-size: 10
        minimum-calls: 4
        wait-in-open: 20s
```

El breaker está dentro del retry, así que registra cada intento. Con `minimum-calls: 4` del YAML, dos llamadas fallidas de dos intentos cada una lo abren. La llamada siguiente falla al instante con `CallNotPermittedException`, que un retry nunca reintenta, sin llegar al cliente. Las dos políticas se llaman `warehouse`, así que sus claves quedan bajo una sola entrada.

Desde los valores por defecto: [Circuit breaker](../policies/circuit-breaker.md#simple-to-complete). Paso a paso: [Combinar políticas](combining.md#circuit-breaker).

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

**Combinada.** Un CRM que permite unas pocas llamadas por segundo (`rate-limiter.permits` bajo `resilience4cata.instances.crm`) y responde 503 de vez en cuando.

<!-- snippet: spring-feature-rate-limiter-combined -->
```java
@Retry(name = "crm", maxAttempts = 2, delay = "100ms", retryOn = HttpServerErrorException.class)
@RateLimiter(name = "crm")   // inside the retry: every attempt takes a permit
public String contact(String id) {
    return crm.contact(id);
}
```

El limiter está dentro del retry, así que cada intento toma un permiso: una llamada reintentada después de un 503 usa dos. Una llamada sobre la cuota falla con `RateLimitExceededException`, que no está en `retryOn`, así que no se reintenta; detrás de un controller, [`ResilienceErrors`](#feature-rejections) la convierte en un 429.

Desde los valores por defecto: [Rate limiter](../policies/rate-limiter.md#simple-to-complete). Paso a paso: [Combinar políticas](combining.md#rate-limiter).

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

**Combinada.** Una exportación que genera un archivo grande: como mucho dos a la vez, y ninguna por más de diez segundos.

<!-- snippet: spring-feature-bulkhead-combined -->
```java
@Bulkhead(name = "exports", maxConcurrent = 2)
@Timeout("10s")                      // outside the bulkhead: a slot is held only while the export runs
@Fallback(method = "exportLater")
public String export(String id) {
    return exports.export(id);
}

protected String exportLater(String id, BulkheadFullException full) {
    return "export " + id + " queued";   // only when both slots are taken
}
```

El timeout está fuera del bulkhead (el orden por defecto), así que un lugar se ocupa solo mientras corre la exportación. Una tercera exportación mientras corren dos recibe el fallback, que recibe solo `BulkheadFullException`: un timeout sigue llegando al que llama como `CallTimeoutException`.

Desde los valores por defecto: [Bulkhead](../policies/bulkhead.md#simple-to-complete). Paso a paso: [Combinar políticas](combining.md#bulkhead).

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

**Combinada.** Una búsqueda de productos sobre un índice compartido, donde una página vacía es mejor que un error.

<!-- snippet: spring-feature-adaptive-limit-combined -->
```java
@AdaptiveLimit(name = "product-search")
@Timeout("500ms")                    // inside the limit: a timeout is a drop that lowers it
@Fallback(method = "emptyPage")
public List<String> search(String query) {
    return index.search(query);
}

protected List<String> emptyPage(String query, AdaptiveLimitFullException overloaded) {
    return List.of();                // an empty page instead of a 503
}
```

El timeout está dentro del límite, así que una búsqueda más lenta que 500 ms cuenta como descarte y baja el límite (`dropOn` incluye `CallTimeoutException` por defecto). Una búsqueda sobre el límite actual se rechaza al instante, y el fallback devuelve una página vacía en vez del 503 de [`ResilienceErrors`](#feature-rejections).

Desde los valores por defecto: [Adaptive limit](../policies/adaptive-limit.md#simple-to-complete). Paso a paso: [Combinar políticas](combining.md#adaptive-limit).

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

**Combinada.** Un servicio de impuestos que a veces se cuelga, llamado desde un request que debe responder en tres segundos.

<!-- snippet: spring-feature-timeout-combined -->
```java
@TimeBudget("3s")                    // 2 × 1s + a wait of 200ms = 2.2s: checked when you compile
@Retry(name = "tax", maxAttempts = 2, delay = "200ms",
        retryOn = {ResourceAccessException.class, CallTimeoutException.class})
@Timeout("1s")
public String rate(String region) {
    return taxes.rate(region);
}
```

El timeout está dentro del retry, así que cada intento tiene su propio segundo y un intento colgado se reintenta. `@TimeBudget` suma el peor caso, 2 × 1 s más la espera de 200 ms, al compilar, y de nuevo con los valores del YAML al crear el bean ([presupuesto de tiempo](../policies/README.md#time-budget)).

Desde los valores por defecto: [Timeout](../policies/timeout.md#simple-to-complete). Paso a paso: [Combinar políticas](combining.md#timeout).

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

**Combinada.** Un nivel de stock leído de dos réplicas, con un tope por intento y una respuesta cuando ambas fallan.

<!-- snippet: spring-feature-hedge-combined -->
```java
@Hedge(name = "stock-levels", delay = "50ms")
@Timeout("300ms")                    // per attempt: the hedge's second attempt gets its own 300 ms
@Fallback(method = "unknownLevel")
public CompletableFuture<Integer> level(String sku) {
    return replicas.level(sku);
}

protected Integer unknownLevel(String sku, Exception failure) {
    return -1;                       // both attempts failed or timed out
}
```

El timeout está dentro del hedge, así que cada intento tiene sus propios 300 ms: el segundo, iniciado 50 ms después del primero, vence 50 ms después que él. Gana el primer intento que responde; cuando ambos fallaron o vencieron, el fallback responde `-1`.

Desde los valores por defecto: [Hedge](../policies/hedge.md#simple-to-complete). Paso a paso: [Combinar políticas](combining.md#hedge).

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

**Combinada.** Un servicio de perfiles que corta conexiones de vez en cuando, donde un perfil de invitado es una buena respuesta y un 4xx es un bug.

<!-- snippet: spring-feature-fallback-combined -->
```java
@Fallback(method = "guestProfile", skipOn = HttpClientErrorException.class)
@Retry(name = "profiles", maxAttempts = 3, delay = "100ms", retryOn = ResourceAccessException.class)
public String profile(String userId) {
    return profiles.profile(userId);
}

protected String guestProfile(String userId, Exception lastFailure) {
    return "guest profile";          // after the last attempt, with its failure
}
```

El fallback es la capa más externa, así que corre cuando los reintentos se rinden, con la última falla. Un 4xx no está en `retryOn`, así que no se reintenta, y `skipOn` lo deja pasar por el fallback hasta el que llama.

Desde los valores por defecto: [Fallback](../policies/fallback.md#simple-to-complete). Paso a paso: [Combinar políticas](combining.md#fallback).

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

### Deadlines por petición :id=feature-deadlines

*Desde 1.4.0.*

Un [deadline](deadlines.md) abierto donde llega la petición alcanza a cada bean anotado que la petición llama, así que
una llamada anidada recibe solo el tiempo que le queda a quien llamó. Spring MVC ejecuta el controlador en el hilo de
la cadena de filtros, así que un filtro de servlet lo abre, aquí desde una cabecera en la que el cliente dice cuánto
esperará:

<!-- snippet: spring-request-deadline-filter -->
```java
@Component
public class RequestDeadlineFilter extends OncePerRequestFilter {

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String header = request.getHeader("X-Request-Timeout");   // milliseconds, sent by the caller
        Duration allowed = header != null ? Duration.ofMillis(Long.parseLong(header)) : Duration.ofSeconds(2);
        try {
            Deadline.after(allowed).call(() -> {
                chain.doFilter(request, response);   // the controller, and every protected call it makes
                return null;
            });
        } catch (IOException | ServletException | RuntimeException e) {
            throw e;
        } catch (Exception e) {   // never: with two checked exceptions, call() declares their common type
            throw new ServletException(e);
        }
    }
}
```

`call` deja pasar una excepción comprobada sin cambios, pero `doFilter` lanza dos, así que `call` declara su
supertipo común, `Exception`: el primer `catch` las relanza tal cual. Dentro del deadline, un `@Timeout` espera como
mucho el tiempo que queda, un `@Retry` no empieza un intento si, pasada su espera, no queda tiempo (se rinde con `reason=deadline`
en `r4c.retry.gave.up`), y una llamada que empieza sin tiempo falla con `DeadlineExceededException` sin llegar al
método. Esa excepción es una `CallRejectedException`, que el advice de [arriba](#feature-rejections) responde con
503; un handler más específico responde 504, como para un timeout:

<!-- snippet: spring-request-deadline-status -->
```java
@ExceptionHandler(DeadlineExceededException.class)   // more specific than CallRejectedException's 503
ProblemDetail outOfTime(DeadlineExceededException e) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.GATEWAY_TIMEOUT, e.getMessage());
}
```

Un controlador que devuelve el `CompletableFuture` de un bean asíncrono también recibe el deadline: los intentos que
su retry empieza más tarde en otros hilos, cuando el filtro ya ha vuelto, lo siguen teniendo. El mismo filtro funciona
en [Spring Boot 3](spring.md#spring-boot-3).

**No con Spring WebFlux.** Un `WebFilter` vuelve antes de que corra el handler, en el hilo que se suscriba después,
así que un deadline que abra no alcanza nada; y las políticas de los métodos `Mono` y `Flux` todavía no leen deadlines
([deadlines](deadlines.md#small-print)). Un handler de WebFlux que hace una llamada anotada bloqueante en otro
scheduler puede abrir él mismo un deadline alrededor de esa llamada.
