# Micronaut: cada política

Cada política sobre un bean realista de Micronaut, con los valores que se ajustan desde la configuración.

Cada política se muestra aquí en un bean tal como lo escribiría una aplicación Micronaut: una clase anotada compilada
con `-Ar4c.inject=micronaut` ([clases anotadas](micronaut-beans.md#classes)), o una interfaz anotada cuya implementación lleva
`@ResilientBean` ([interfaces anotadas](micronaut-beans.md#interfaces)). Las instancias se ajustan en `application.yml` bajo
`resilience4cata.instances.<id>` ([configuración](micronaut-configuration.md#configuration)), y cada una aparece en las métricas, en el indicador
de salud y en el endpoint `/resilience4cata` ([gestión](micronaut-observability.md#management)). La lista completa de atributos está en la página
de cada política. En los snippets, `RemoteApi` representa tu cliente HTTP. Cada sección muestra la política sola, con su YAML cuando lo tiene, y luego combinada con las políticas que suelen acompañarla.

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

**Combinada.** Una consulta de stock por el cliente HTTP de Micronaut, que puede perder la conexión o colgarse.

<!-- snippet: micronaut-feature-retry-combined -->
```java
@Singleton
public class InventoryService {

    private final RemoteApi inventory;

    public InventoryService(RemoteApi inventory) {
        this.inventory = inventory;
    }

    // no response (connection refused, reset) or no answer in time: try again; an HTTP error response: do not
    @Retry(name = "inventory", maxAttempts = 3, delay = "200ms",
            retryOn = {HttpClientException.class, CallTimeoutException.class},
            abortOn = HttpClientResponseException.class)
    @Timeout("1s") // per attempt
    public String stock(String sku) {
        return inventory.get("/stock/" + sku);
    }
}
```

`HttpClientResponseException` es una subclase de `HttpClientException`, y `abortOn` gana a `retryOn`: una respuesta de error como un 404 no se repite, y una conexión rechazada o cortada sí. El timeout está dentro del retry, así que cada intento tiene su propio segundo, y `CallTimeoutException`, que no es un `HttpClientException`, está en `retryOn` para que un intento colgado se vuelva a intentar. Para reintentar algunos estados, como un 503, usa un [clasificador](classifiers.md).

Desde los valores por defecto: [Retry](../policies/retry.md#simple-to-complete). Paso a paso: [Combinar políticas](combining.md#retry).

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

**Combinada.** Un servicio de bodega que se cae de vez en cuando, con un retry delante y una respuesta para cuando el breaker está abierto.

<!-- snippet: micronaut-feature-circuit-breaker-combined -->
```java
@Singleton
public class StockService {

    private final RemoteApi warehouse;

    public StockService(RemoteApi warehouse) {
        this.warehouse = warehouse;
    }

    @Fallback(method = "unknownStock")
    @Retry(maxAttempts = 2, delay = "100ms")
    @CircuitBreaker(name = "warehouse", windowSize = 10, minimumCalls = 4) // records every attempt
    public String level(String sku) {
        return warehouse.get("/levels/" + sku);
    }

    protected String unknownStock(String sku, CallNotPermittedException open) { // only while the breaker is open
        return "unknown";
    }
}
```

El breaker está dentro del retry, así que registra cada intento: con el servicio caído, los dos intentos de la segunda llamada son la tercera y la cuarta falla, y el breaker se abre. Desde ahí el fallback responde "unknown" sin llamar al servicio. Recibe solo `CallNotPermittedException`, así que mientras el breaker está cerrado una falla sigue llegando al que llama.

Desde los valores por defecto: [Circuit breaker](../policies/circuit-breaker.md#simple-to-complete). Paso a paso: [Combinar políticas](combining.md#circuit-breaker).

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

**Combinada.** Un proveedor de notificaciones push que falla de vez en cuando, con una cuota de tres llamadas por segundo.

<!-- snippet: micronaut-feature-rate-limiter-combined -->
```java
@Singleton
public class NotificationService {

    private final RemoteApi provider;

    public NotificationService(RemoteApi provider) {
        this.provider = provider;
    }

    @Retry(maxAttempts = 2, delay = "100ms", abortOn = RateLimitExceededException.class) // over the quota: final
    @RateLimiter(name = "notifications", permits = 3, period = "1s") // inside the retry: every attempt takes a permit
    public String push(String device) {
        return provider.get("/push/" + device);
    }
}
```

El limiter está dentro del retry, así que cada intento toma un permiso, reintentos incluidos: una llamada que necesitó dos intentos usó dos de los tres. Una llamada sobre la cuota falla al instante con `RateLimitExceededException`, y `abortOn` evita que el retry vuelva a intentar tras su espera. A través de un controlador se convierte en un 429 ([más abajo](#feature-rejections)).

Desde los valores por defecto: [Rate limiter](../policies/rate-limiter.md#simple-to-complete). Paso a paso: [Combinar políticas](combining.md#rate-limiter).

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

**Combinada.** Un servicio de almacenamiento detrás de un bulkhead y un breaker, con un mismo nombre para los dos.

<!-- snippet: micronaut-feature-bulkhead-combined -->
```java
@Singleton
public class ExportService {

    private final RemoteApi storage;

    public ExportService(RemoteApi storage) {
        this.storage = storage;
    }

    @CircuitBreaker(name = "exports", windowSize = 10, minimumCalls = 5) // counts the storage's failures...
    @Bulkhead(name = "exports", maxConcurrent = 2)                     // ...never a full bulkhead
    public String upload(String file) {
        return storage.get("/uploads/" + file);
    }
}
```

El breaker está fuera del bulkhead y nunca registra un `BulkheadFullException`: una ráfaga que llena los dos lugares es tu propia carga y no lo abre, y las fallas del almacenamiento sí. Con un mismo `name`, las dos políticas se ajustan bajo `resilience4cata.instances.exports`.

Desde los valores por defecto: [Bulkhead](../policies/bulkhead.md#simple-to-complete). Paso a paso: [Combinar políticas](combining.md#bulkhead).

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

**Combinada.** Sugerencias de búsqueda, donde una lista vacía es mejor que un error cuando el servicio está saturado.

<!-- snippet: micronaut-feature-adaptive-limit-combined -->
```java
@Singleton
public class SuggestionService {

    private final RemoteApi suggester;

    public SuggestionService(RemoteApi suggester) {
        this.suggester = suggester;
    }

    @AdaptiveLimit(name = "suggestions", initialLimit = 2, maxLimit = 50)
    @Timeout("300ms")
    @Fallback(method = "noSuggestions")
    public CompletableFuture<List<String>> suggest(String prefix) {
        return suggester.getAsync("/suggest/" + prefix).thenApply(List::of);
    }

    protected CompletableFuture<List<String>> noSuggestions(String prefix, AdaptiveLimitFullException overloaded) {
        return CompletableFuture.completedFuture(List.of()); // over the limit: an empty list, at once
    }
}
```

Una llamada sobre el límite actual recibe al instante la lista vacía del fallback, sin llegar al servicio, y las llamadas en curso siguen. El timeout dentro del límite le avisa cuando el servicio está sobrecargado. El fallback recibe solo `AdaptiveLimitFullException`: las demás fallas no son asunto suyo.

Desde los valores por defecto: [Adaptive limit](../policies/adaptive-limit.md#simple-to-complete). Paso a paso: [Combinar políticas](combining.md#adaptive-limit).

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

**Combinada.** Un servicio del clima: dos intentos como máximo, cada uno acotado, y un total que revisa el compilador.

<!-- snippet: micronaut-feature-timeout-combined -->
```java
@Singleton
public class ForecastService {

    private final RemoteApi weather;

    public ForecastService(RemoteApi weather) {
        this.weather = weather;
    }

    @TimeBudget("3s")                         // 2 × 1s + a wait of 500ms = 2.5s: checked when it compiles
    @Retry(maxAttempts = 2, delay = "500ms")
    @Timeout("1s")                            // per attempt
    public String forecast(String city) {
        return weather.get("/forecast/" + city);
    }
}
```

El timeout está dentro del retry, así que cada intento tiene su propio segundo, y el `retryOn` por defecto (`Exception`) reintenta un `CallTimeoutException`: un servicio colgado cuesta dos intentos cortados, y luego el que llama recibe el `CallTimeoutException`. `@TimeBudget` suma el peor caso al compilar la clase, y de nuevo con los valores del YAML al crear el bean ([presupuesto de tiempo](../policies/README.md#time-budget)).

Desde los valores por defecto: [Timeout](../policies/timeout.md#simple-to-complete). Paso a paso: [Combinar políticas](combining.md#timeout).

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

**Combinada.** Tarifas leídas desde réplicas, detrás de un breaker.

<!-- snippet: micronaut-feature-hedge-combined -->
```java
@Singleton
public class FareService {

    private final RemoteApi replicas;

    public FareService(RemoteApi replicas) {
        this.replicas = replicas;
    }

    @Hedge(delay = "100ms")
    @CircuitBreaker(name = "fares") // each attempt, the hedge included, goes through the breaker
    @Fallback(method = "faresPaused")
    public CompletableFuture<String> fare(String route) {
        return replicas.getAsync("/fares/" + route);
    }

    protected CompletableFuture<String> faresPaused(String route, CallNotPermittedException open) {
        return CompletableFuture.completedFuture("fares are paused");
    }
}
```

El breaker está dentro del hedge, así que cada intento, el del hedge incluido, pasa por él. Mientras está abierto no se llama a ninguna réplica y responde el fallback.

Desde los valores por defecto: [Hedge](../policies/hedge.md#simple-to-complete). Paso a paso: [Combinar políticas](combining.md#hedge).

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

**Combinada.** Un servicio de perfiles que a veces está lento y a veces caído, con una respuesta distinta para cada caso.

<!-- snippet: micronaut-feature-fallback-combined -->
```java
@Singleton
public class ProfileService {

    private final RemoteApi profiles;

    public ProfileService(RemoteApi profiles) {
        this.profiles = profiles;
    }

    @Fallback(method = "degraded")
    @CircuitBreaker(name = "profiles")
    @Timeout("1s")
    public String profile(String user) {
        return profiles.get("/profiles/" + user);
    }

    protected String degraded(String user, CallTimeoutException slow) {
        return "basic profile of " + user;        // the service is slow: a smaller answer
    }

    protected String degraded(String user, CallNotPermittedException open) {
        return "profiles are paused";             // the breaker is open: say so
    }
}
```

Las sobrecargas eligen por tipo de excepción: un `CallTimeoutException` recibe una respuesta más pequeña, y un `CallNotPermittedException` dice que el servicio está en pausa. Ninguna sobrecarga recibe otras fallas, como un error de I/O, así que llegan al que llama.

Desde los valores por defecto: [Fallback](../policies/fallback.md#simple-to-complete). Paso a paso: [Combinar políticas](combining.md#fallback).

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

### Deadlines por petición :id=feature-deadlines

*Desde 1.4.0.*

Un [deadline](deadlines.md) abierto donde llega la petición alcanza a cada bean anotado que la petición llama, así que
una llamada anidada recibe solo el tiempo que le queda a quien llamó. Un deadline pertenece al hilo que lo abre, y
Micronaut ejecuta una acción con `@ExecuteOn(TaskExecutors.BLOCKING)` en otro hilo que sus filtros de servidor: un
deadline abierto en un filtro no la alcanzaría. Ábralo alrededor de la acción, con un around advice. La anotación:

<!-- snippet: micronaut-request-deadline-annotation -->
```java
@Around
@Retention(RUNTIME)
@Target({TYPE, METHOD})
public @interface RequestDeadline {
}
```

Su interceptor lee, de la petición en curso, la cabecera en la que el cliente dice cuánto esperará:

<!-- snippet: micronaut-request-deadline-interceptor -->
```java
@Singleton
@InterceptorBean(RequestDeadline.class)
public class RequestDeadlineInterceptor implements MethodInterceptor<Object, Object> {

    @Override
    public Object intercept(MethodInvocationContext<Object, Object> context) {
        Duration allowed = ServerRequestContext.currentRequest()
                .flatMap(request -> request.getHeaders().get("X-Request-Timeout", Long.class))   // milliseconds
                .map(Duration::ofMillis)
                .orElse(Duration.ofSeconds(2));
        return Deadline.after(allowed).call(context::proceed);   // on the controller's own thread
    }
}
```

Y el controlador la lleva:

<!-- snippet: micronaut-request-deadline-controller -->
```java
@Controller(value = "/quotes", produces = MediaType.TEXT_PLAIN)
@ExecuteOn(TaskExecutors.BLOCKING)
@RequestDeadline   // every action runs inside the request's deadline
public class QuoteController {

    private final QuoteService quotes;

    public QuoteController(QuoteService quotes) {
        this.quotes = quotes;
    }

    @Get("/{sku}")
    String quote(String sku) {
        return quotes.quote(sku);
    }

    @Get("/async/{sku}")
    CompletableFuture<String> quoteAsync(String sku) {
        return quotes.quoteAsync(sku);   // later attempts, on other threads, keep the deadline
    }
}
```

Dentro del deadline, un `@Timeout` espera como mucho el tiempo que queda, un `@Retry` no empieza un intento si, pasada
su espera, no queda tiempo (se rinde con `reason=deadline` en `r4c.retry.gave.up`), y una llamada que empieza sin tiempo
falla con `DeadlineExceededException` sin llegar al método. Los intentos que un retry asíncrono empieza más tarde,
cuando la acción ya ha vuelto, conservan el deadline. El tiempo cuenta desde que empieza la acción, no desde que llegó
la petición. `DeadlineExceededException` es una `CallRejectedException`, que los handlers de
[arriba](#feature-rejections) responden con 503; un handler más cercano responde 504:

<!-- snippet: micronaut-request-deadline-status -->
```java
@Singleton // a subclass of CallRejectedException: closer than its 503 handler
ExceptionHandler<DeadlineExceededException, HttpResponse<?>> outOfTime() {
    return (request, e) -> HttpResponse.status(HttpStatus.GATEWAY_TIMEOUT).body(e.getMessage());
}
```

El mismo código corre en [Micronaut 4](micronaut.md#micronaut-4). **No para acciones reactivas:** una acción que
devuelve un `Mono` o un `Flux` ejecuta sus políticas cuando se suscribe, cuando el interceptor ya ha vuelto, y esas
políticas todavía no leen deadlines ([deadlines](deadlines.md#small-print)).
