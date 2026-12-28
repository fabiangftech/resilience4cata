# Quarkus: cada política

Cada política sobre un bean realista de Quarkus, con los valores que se ajustan desde la configuración.

Un bean por política, tal como lo escribe una aplicación Quarkus: una clase anotada servida por un recurso de
Quarkus REST, sus ajustes en `application.properties` y sus rechazos convertidos en estados HTTP. Los atributos están
en la página de cada política; esta sección trata de lo que cambia en Quarkus. Cada bean de abajo se ejecuta en los
tests del proyecto, sobre HTTP. Cada política sigue el mismo camino: la anotación, su configuración y luego un paso combinado con las políticas con que suele usarse.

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

`maxAttempts` cuenta la primera llamada, a diferencia del `maxRetries` de SmallRye ([comparación](quarkus.md#smallrye)). Un
método reintentado de una clase anotada no puede ser también `@Transactional`
([R4C-QK-002](../errors.md#r4c-qk-002)): pon `@Transactional` en el bean repositorio al que llama, para que cada
intento tenga su propia transacción ([clases anotadas](quarkus-beans.md#classes)). Atributos: [Retry](../policies/retry.md).

**Combinada.** Una cotización de divisas que a veces se cuelga en vez de fallar.

<!-- snippet: quarkus-feature-retry-combined -->
```java
@ApplicationScoped
public class FxQuotes {

    @Inject
    PartnerApi partner;

    @Retry(name = "feature-fx", maxAttempts = 3, delay = "100ms", abortOn = IllegalArgumentException.class)
    @Timeout("1s")                          // per attempt: a hung attempt is interrupted, then retried
    public String quote(String pair) {
        return partner.get("/fx/" + pair);
    }
}
```

El timeout está dentro del retry, así que cada intento tiene su propio segundo: un intento colgado se interrumpe en su hilo worker, y empieza el siguiente. El `retryOn` por defecto (`Exception`) incluye el `CallTimeoutException`; `abortOn` sigue terminando la llamada al instante ante un par de divisas inválido.

Desde los valores por defecto: [Retry](../policies/retry.md#simple-to-complete). Paso a paso: [Combinar políticas](combining.md#retry).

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
instancia no sirve de nada sin esa dependencia ([métricas y salud](quarkus-observability.md#observability)). Atributos:
[Circuit breaker](../policies/circuit-breaker.md).

**Combinada.** Una estimación de entrega, donde la respuesta habitual es mejor que un 503 mientras el transportista está caído.

<!-- snippet: quarkus-feature-circuit-breaker-combined -->
```java
@ApplicationScoped
public class DeliveryEstimates {

    @Inject
    PartnerApi partner;

    @CircuitBreaker(name = "feature-delivery", windowSize = 10, minimumCalls = 5, waitInOpen = "30s")
    @Fallback(method = "usualEstimate")
    public String estimate(String zip) {
        return partner.get("/delivery/" + zip);
    }

    String usualEstimate(String zip, CallNotPermittedException open) { // only while the breaker is open
        return zip + ": 3 to 5 days";
    }
}
```

Las fallas siguen llegando al que llama, aquí como un 500, y cuentan para el breaker. Una vez abierto, responde el fallback en vez del 503 del mapper, sin llamar al transportista: recibe solo `CallNotPermittedException`.

Desde los valores por defecto: [Circuit breaker](../policies/circuit-breaker.md#simple-to-complete). Paso a paso: [Combinar políticas](combining.md#circuit-breaker).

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

**Combinada.** Notificaciones push a un proveedor con cuota, donde un mensaje por encima de la cuota puede esperar en una cola.

<!-- snippet: quarkus-feature-rate-limiter-combined -->
```java
@ApplicationScoped
public class PushNotifications {

    @Inject
    PartnerApi partner;

    @CircuitBreaker(name = "feature-push")
    @RateLimiter(name = "feature-push", permits = 2, period = "1s")
    @Fallback(method = "queued")
    public String push(String device) {
        return partner.get("/push/" + device);
    }

    String queued(String device, RateLimitExceededException limited) { // over the quota: no 429
        return device + ": queued";
    }
}
```

Pasados los permisos, el fallback deja el mensaje en cola en vez del 429. El breaker está fuera del limiter, así que una llamada que rechaza no gasta permisos; el fallback recibe solo `RateLimitExceededException`, así que un breaker abierto sigue respondiendo 503.

Desde los valores por defecto: [Rate limiter](../policies/rate-limiter.md#simple-to-complete). Paso a paso: [Combinar políticas](combining.md#rate-limiter).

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
en su hilo worker. Sustituye al `@Bulkhead(10)` de SmallRye, sin `@Asynchronous` ([comparación](quarkus.md#smallrye)).
Atributos: [Bulkhead](../policies/bulkhead.md).

**Combinada.** Exportaciones que ocupan un hilo worker mientras un servicio lento arma el archivo.

<!-- snippet: quarkus-feature-bulkhead-combined -->
```java
@ApplicationScoped
public class ExportJobs {

    @Inject
    PartnerApi partner;

    @Bulkhead(name = "feature-exports", maxConcurrent = 1) // one export at a time
    @Timeout("5s")                                         // and never longer than 5 s in the slot
    public String export(String id) {
        return partner.get("/exports/" + id);
    }
}
```

Corre una exportación a la vez, y otra recibe un 503 al instante. El timeout está fuera del bulkhead (el orden por defecto), así que acota el tiempo en el lugar: a los cinco segundos interrumpe el hilo worker, la exportación responde 504 y el lugar queda libre para la siguiente.

Desde los valores por defecto: [Bulkhead](../policies/bulkhead.md#simple-to-complete). Paso a paso: [Combinar políticas](combining.md#bulkhead).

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

La tarjeta de la Dev UI muestra el límite actual mientras cargas la aplicación en modo dev ([Dev UI](quarkus-observability.md#dev-ui)).
Atributos: [Adaptive limit](../policies/adaptive-limit.md).

**Combinada.** Un servicio de geocodificación cuya capacidad cambia, llamado con reintentos.

<!-- snippet: quarkus-feature-adaptive-limit-combined -->
```java
@ApplicationScoped
public class GeoLookup {

    @Inject
    PartnerApi partner;

    @Retry(name = "feature-geo", maxAttempts = 3, delay = "100ms", abortOn = AdaptiveLimitFullException.class)
    @AdaptiveLimit(name = "feature-geo", maxLimit = 50)
    public String locate(String address) {
        return partner.get("/geo/" + address);
    }
}
```

Una falla del servicio se reintenta; un rechazo del límite no, porque `abortOn` incluye `AdaptiveLimitFullException`: reintentar una llamada que el límite acaba de descartar sumaría la carga que está descartando. El rechazo se vuelve un 503 con el mapper.

Desde los valores por defecto: [Adaptive limit](../policies/adaptive-limit.md#simple-to-complete). Paso a paso: [Combinar políticas](combining.md#adaptive-limit).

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

**Combinada.** Seguimiento de envíos, donde un error merece otro intento pero una respuesta lenta no.

<!-- snippet: quarkus-feature-timeout-combined -->
```java
@ApplicationScoped
public class ParcelTracking {

    @Inject
    PartnerApi partner;

    @Retry(name = "feature-tracking", maxAttempts = 3, delay = "100ms", abortOn = CallTimeoutException.class)
    @Timeout("2s")
    public String track(String parcel) {
        return partner.get("/tracking/" + parcel);
    }
}
```

Las fallas se reintentan. Un timeout termina la llamada al instante, un 504 con el mapper, porque el retry está alrededor del timeout y `abortOn` incluye `CallTimeoutException`. El retry combinado de arriba hace lo contrario y reintenta sus timeouts.

Desde los valores por defecto: [Timeout](../policies/timeout.md#simple-to-complete). Paso a paso: [Combinar políticas](combining.md#timeout).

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

**Combinada.** Un precio leído de réplicas, con un precio de lista cuando ninguna responde.

<!-- snippet: quarkus-feature-hedge-combined -->
```java
@ApplicationScoped
public class PriceQuotes {

    @Inject
    PartnerApi partner;

    @Hedge(name = "feature-prices", delay = "100ms")
    @Timeout("1s")                          // per attempt: fails the stage, blocks nothing
    @Fallback(method = "listPrice")
    public CompletableFuture<String> price(String sku) {
        return partner.getAsync("/prices/" + sku);
    }

    String listPrice(String sku, Exception failure) {
        return sku + ": list price";
    }
}
```

El timeout está dentro del hedge, así que cada intento tiene su propio segundo, y un intento que nunca termina hace fallar su stage sin bloquear nada. Cuando todos los intentos fallaron, el fallback responde con el precio de lista: para un método que devuelve un `CompletableFuture`, el fallback puede devolver el valor directamente.

Desde los valores por defecto: [Hedge](../policies/hedge.md#simple-to-complete). Paso a paso: [Combinar políticas](combining.md#hedge).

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
([comparación](quarkus.md#smallrye)). Atributos: [Fallback](../policies/fallback.md).

**Combinada.** Reseñas de producto, donde una sección vacía es mejor que un error, pero solo cuando otro intento no sirvió.

<!-- snippet: quarkus-feature-fallback-combined -->
```java
@ApplicationScoped
public class Reviews {

    @Inject
    PartnerApi partner;

    @Fallback(method = "noReviewsYet")       // after the last attempt, not after the first failure
    @Retry(name = "feature-reviews", maxAttempts = 2, delay = "100ms")
    public String forProduct(String sku) {
        return partner.get("/reviews/" + sku);
    }

    String noReviewsYet(String sku, Exception failure) {
        return sku + ": no reviews yet";
    }
}
```

El fallback es la capa más externa, así que responde después del último intento del retry: una falla se reintenta y vuelven las reseñas reales; dos fallas dan la respuesta del fallback.

Desde los valores por defecto: [Fallback](../policies/fallback.md#simple-to-complete). Paso a paso: [Combinar políticas](combining.md#fallback).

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
siguen viniendo de `application.properties` ([configuración](quarkus-configuration.md#configuration)).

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
tests, el `ManualClock` ([tests](quarkus-testing.md#testing)). `execute` declara la excepción comprobada de la llamada, y el id del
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
fallido pasa por los mismos mappers ([beans reactivos](quarkus-beans.md#reactive)).

### Deadlines por petición :id=feature-deadlines

*Desde 1.4.0.*

Un [deadline](deadlines.md) abierto donde llega la petición alcanza a cada bean anotado que la petición llama, así que
una llamada anidada recibe solo el tiempo que le queda a quien llamó. Un deadline pertenece al hilo que lo abre, y un
`ContainerRequestFilter` o un `@ServerRequestFilter` corre antes del método del recurso y vuelve: no puede envolver la
llamada. Un interceptor CDI sí, en el hilo que ejecuta el método. El binding:

<!-- snippet: quarkus-request-deadline-binding -->
```java
@InterceptorBinding
@Retention(RUNTIME)
@Target({TYPE, METHOD})
public @interface RequestDeadline {
}
```

El interceptor lee la cabecera en la que el cliente dice cuánto esperará:

<!-- snippet: quarkus-request-deadline-interceptor -->
```java
@RequestDeadline
@Interceptor
@Priority(Interceptor.Priority.APPLICATION)
public class RequestDeadlineInterceptor {

    @Inject
    HttpHeaders headers;   // the current request's

    @AroundInvoke
    Object withinDeadline(InvocationContext context) throws Exception {
        String header = headers.getHeaderString("X-Request-Timeout");   // milliseconds, sent by the caller
        Duration allowed = header != null ? Duration.ofMillis(Long.parseLong(header)) : Duration.ofSeconds(2);
        return Deadline.after(allowed).call(context::proceed);   // on the thread that runs the resource method
    }
}
```

Y el recurso lo lleva:

<!-- snippet: quarkus-request-deadline-resource -->
```java
@Path("/deadline-quotes")
@Produces(MediaType.TEXT_PLAIN)
@RequestDeadline   // every method runs inside the request's deadline
public class QuoteResource {

    @Inject
    QuoteService quotes;

    @GET
    @Path("/{sku}")
    public String quote(@PathParam("sku") String sku) {                   // blocking: a worker thread
        return quotes.quote(sku);
    }

    @GET
    @Path("/{sku}/async")
    public CompletionStage<String> quoteAsync(@PathParam("sku") String sku) { // later attempts keep the deadline
        return quotes.quoteAsync(sku);
    }
}
```

Dentro del deadline, un `@Timeout` espera como mucho el tiempo que queda, un `@Retry` no empieza un intento si, pasada
su espera, no queda tiempo (se rinde con `reason=deadline` en `r4c.retry.gave.up`), y una llamada que empieza sin tiempo
falla con `DeadlineExceededException` sin llegar al método. Los intentos que un retry asíncrono empieza más tarde,
cuando el método del recurso ya ha vuelto, conservan el deadline. El tiempo cuenta desde que empieza el método, no desde
que llegó la petición. `DeadlineExceededException` es una `CallRejectedException`, que los mappers de
[arriba](#feature-rejections) responden con 503; un mapper más específico responde 504:

<!-- snippet: quarkus-request-deadline-status -->
```java
@ServerExceptionMapper // a subclass of CallRejectedException: closer than its 503 mapper
public Response outOfTime(DeadlineExceededException e) {
    return Response.status(504).entity("out of time").build();
}
```

**No para métodos `Mono` y `Flux`:** sus políticas corren cuando se suscribe el stream, cuando el interceptor ya ha
vuelto, y todavía no leen deadlines ([deadlines](deadlines.md#small-print)).
