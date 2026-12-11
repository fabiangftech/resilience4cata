# Micronaut: cada política

Cada política sobre un bean realista de Micronaut, con los valores que se ajustan desde la configuración.

## Cada funcionalidad, al estilo de Micronaut :id=features

Cada política se muestra aquí en un bean tal como lo escribiría una aplicación Micronaut: una clase anotada compilada
con `-Ar4c.inject=micronaut` ([clases anotadas](micronaut-beans.md#classes)), o una interfaz anotada cuya implementación lleva
`@ResilientBean` ([interfaces anotadas](micronaut-beans.md#interfaces)). Las instancias se ajustan en `application.yml` bajo
`resilience4cata.instances.<id>` ([configuración](micronaut-configuration.md#configuration)), y cada una aparece en las métricas, en el indicador
de salud y en el endpoint `/resilience4cata` ([gestión](micronaut-observability.md#management)). La lista completa de atributos está en la página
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
llama el método reintentado, o declara el retry en una interfaz ([clases anotadas](micronaut-beans.md#classes)).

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
`r4c.circuitbreaker.transitions` lo siguen ([gestión](micronaut-observability.md#management)).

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
([Clientes HTTP declarativos](micronaut-beans.md#declarative-clients)).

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
dobles dentro de las claves YAML ([configuración](micronaut-configuration.md#configuration)).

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
bean, así que con singletons perezosos sus claves solo se comprueban entonces ([configuración](micronaut-configuration.md#configuration)).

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
([beans reactivos](micronaut-beans.md#reactive)). En los tests, el bean `ManualClock` ([tests](micronaut-testing.md#testing)) mueve las pausas del retry, los
periodos del rate limiter, los timeouts y los hedges sin dormir.
