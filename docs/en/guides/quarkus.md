# Quarkus

Use resilience4cata in a Quarkus application: annotated beans are protected by the generated code, the registry
is configured from `application.properties`, and SmallRye Health and Micrometer see it.

The extension `resilience4cata-quarkus` (available from 0.5.0) is a regular Quarkus extension, with a runtime and
a deployment module. It adds nothing to the call path: there are no CDI interceptors. Its build steps make the
classes that the annotation processor generated the beans your application gets, so a call costs what it costs
without Quarkus, plus ArC's client proxy when the bean is normal-scoped.

**Requirements:** Quarkus 3.40 or newer, Quarkus 4 included (the extension is compiled against 3.40.1, the current
LTS line, and its tests run on 3.40.1 and on Quarkus 4.0) and Java 21.

## Install :id=install

Add the extension and, as for any use of the annotations, the annotation processor
([installation](../start/installation.md)). The extension brings `resilience4cata-core` and
`resilience4cata-config`; Quarkus finds its deployment module by itself.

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

    implementation 'dev.resilience4cata:resilience4cata-micrometer'   // optional: metrics, with quarkus-micrometer
    testImplementation 'dev.resilience4cata:resilience4cata-testkit'  // optional: ManualClock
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

    implementation("dev.resilience4cata:resilience4cata-micrometer")   // optional: metrics, with quarkus-micrometer
    testImplementation("dev.resilience4cata:resilience4cata-testkit")  // optional: ManualClock
}
```

#### **Maven**

```xml
<!-- with resilience4cata-bom imported in <dependencyManagement>, next to the Quarkus BOM -->
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-quarkus</artifactId>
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
  <!-- annotationProcessorPaths replaces discovery: list the other processors you use too -->
</annotationProcessorPaths>
```

<!-- tabs:end -->

> Without the annotation processor nothing is generated, so the build fails with
> [`R4C-QK-008`](../errors.md#r4c-qk-008) for every bean whose class or interface has resilience4cata annotations but
> no generated class, instead of running it unprotected. `quarkus.resilience4cata.allow-missing-processor=true` turns
> it off. With the extension's debug logging (`quarkus.log.category."dev.resilience4cata".level=DEBUG`) the build
> lists every bean it wires.

Generated classes are found in the application's index, like beans: a library jar with annotated classes needs a
Jandex index (or `quarkus.index-dependency`), as for its beans.

## Annotated classes :id=classes

Annotate the bean class itself:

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

The processor generates `OrderService$Resilient extends OrderService`. The extension vetoes `OrderService` and
makes `OrderService$Resilient` the bean in its place, with the class's scope, qualifiers and stereotypes. So:

- `@Inject OrderService` gets the generated class (behind ArC's client proxy, as any `@ApplicationScoped` bean);
  qualifiers, `@Named`, `@Alternative`/`@Priority` and `@Startup` keep working;
- calls on `this` (`findAgain` calling `find`) go through the policies, unlike CDI interceptors such as SmallRye
  Fault Tolerance's;
- field injection, initializer methods, `@PostConstruct` and observer methods are inherited; constructor injection
  works as well: the generated constructors take the `ResilienceRegistry` followed by the original parameters,
  with their annotations ([annotated classes](annotated-classes.md#constructor-injection)).

**Normal-scoped classes need a constructor without parameters.** `@ApplicationScoped`, `@RequestScoped` and
`@SessionScoped` beans are reached through a client proxy, which needs a non-private constructor without
parameters. Quarkus adds one to a class that has none, but not to the generated subclass of a class that has none,
so the build fails with [`R4C-QK-005`](../errors.md#r4c-qk-005). Use field injection as above, add a
package-private constructor without parameters (only the proxy uses it), or make the bean `@Singleton`.

A class with `@Produces` methods or fields cannot be replaced (producers are not inherited):
[`R4C-QK-004`](../errors.md#r4c-qk-004).

**Interceptors over the class.** CDI interceptors (`@Transactional`, `@Logged`, …) are applied by an ArC subclass
of the generated class, so they run outside the policies. For transactions that would mean one transaction for
every attempt, and after a failed attempt marks it rollback-only, a later successful attempt cannot commit. So a
method that is both retried or hedged and `@Transactional` (with a type that joins or starts a transaction) **fails
the build** with [`R4C-QK-002`](../errors.md#r4c-qk-002). Declare the policy on an interface instead (one
transaction per attempt, see below), move `@Transactional` to another bean that the method calls, or set
`quarkus.resilience4cata.allow-retry-inside-transaction=true` if one shared transaction is what you want.

## Annotated interfaces :id=interfaces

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

For every bean that implements an annotated interface, the extension registers a synthetic bean of the interface's
types, with the bean's qualifiers, created by `Resilient.of(PaymentsGateway.class, bean, registry)`. It is an
enabled alternative with a high priority, so it wins wherever the interface is injected:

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

- `@Inject CardPayments` (the class) still gets the bean itself, unprotected.
- The wrapper of an `@ApplicationScoped` bean is `@ApplicationScoped` too, behind its own client proxy, so the
  interface stays a normal-scoped bean (a test's `@InjectMock` on the interface works, and replaces the wrapper,
  policies included). The wrapper of a request- or session-scoped bean is a `@Singleton` that holds the bean's
  client proxy (those scopes keep working). Both are created at startup; the wrapper of a `@Dependent` bean is
  `@Dependent` too.
- CDI interceptors of the bean run **inside** the policies: a retried `@Transactional` method gets one
  transaction per attempt.
- Calls inside `CardPayments` on `this` are not protected (the wrapper is outside the object).
- A bean that implements two annotated interfaces, neither extending the other, fails the build with
  [`R4C-QK-003`](../errors.md#r4c-qk-003). Producer methods are not wrapped: return `Resilient.of(...)` from them
  yourself.

## REST clients :id=rest-client

Annotate a REST client interface like any other:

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
> In a Quarkus 4 native image, a REST client method that reads a `text/plain` answer into a primitive (`int`, `long`
> and so on) fails with `int has no String constructor`, with or without resilience4cata. Return the wrapper type
> (`Integer`) or a `String`; both work on the JVM and in a native image.

The REST client bean has the `@RestClient` qualifier. The extension adds a `@Default` bean around it, so injecting
the interface without a qualifier gets the protected client, and `@RestClient` still gets the raw one:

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

## Reactive beans :id=reactive

Bean methods that return Reactor's `Mono` or `Flux` are protected the same way, with `resilience4cata-reactor` on the class path (it is not part of `resilience4cata-all`: [installation](../start/installation.md)). Each subscription is one call through the policies; for a `Flux`, the retry and the fallback act before the first element only, and `@Timeout` is the time without an element ([Project Reactor](reactor.md)). Mutiny's `Uni` and `Multi` are not supported ([R4C-ASY-002](../errors.md#r4c-asy-002)): convert in the implementation (`uni.subscribeAsCompletionStage()`).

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

Quarkus REST does not subscribe to Reactor's types: an endpoint that returns a `Mono` writes the object as an entity and the call never runs. Convert to Mutiny in the resource; Mutiny takes a JDK `Flow.Publisher`, which Reactor's `JdkFlowAdapter` provides:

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

- **A failure of a `Uni`** goes through your `@ServerExceptionMapper`s like any other (a `CallTimeoutException` mapped to 504, say). A server-sent event stream has sent its headers before its first element, so a failure, even before the first event, ends the stream by closing the connection.
- **A client that disconnects** cancels the call through every policy, before a stream's first event too: the delegate's `Mono` or `Flux` is cancelled and the bulkhead frees its slot.

A `jakarta.transaction.Transactional` around a retried or hedged `Mono` or `Flux` method of an annotated class fails the build, as for other methods ([R4C-QK-002](../errors.md#r4c-qk-002)).

## Every feature, the Quarkus way :id=features

One bean per policy, as a Quarkus application writes it: an annotated class served by a Quarkus REST resource, its
settings in `application.properties`, and its rejections turned into HTTP statuses. The attributes are on each
policy's page; this section is about what changes in Quarkus. Every bean below runs in the project's tests, over HTTP.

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

Quarkus REST runs a method that returns a plain value on a worker thread, so the pause between attempts blocks that
thread, never the event loop; a method that returns a `CompletionStage` retries without blocking at all. `abortOn`
lists the failures that another attempt cannot fix, such as a bad currency code. Tune the attempts per environment in `application.properties` (a `%prod.` or `%dev.` prefix works too):

<!-- snippet: quarkus-feature-retry-properties -->
```properties
resilience4cata.instances.feature-rates.retry.max-attempts=4
```

`maxAttempts` counts the first call, unlike SmallRye's `maxRetries` ([comparison](#smallrye)). A retried method of an
annotated class cannot also be `@Transactional` ([R4C-QK-002](../errors.md#r4c-qk-002)): put `@Transactional` on the
repository bean it calls, so that each attempt gets its own transaction ([annotated classes](#classes)). Attributes:
[Retry](../policies/retry.md).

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

A `@Singleton` bean has no client proxy, so constructor injection works without the constructor without parameters
that an `@ApplicationScoped` annotated class needs ([R4C-QK-005](../errors.md#r4c-qk-005)). While the breaker is
open, calls fail at once with `CallNotPermittedException`, which [a mapper](#feature-rejections) turns into a 503.
The readiness check on `/q/health/ready` shows each breaker's state and stays UP; add the breaker's id to
`quarkus.resilience4cata.health.down-when-open` only if the instance is useless without that dependency
([metrics and health](#observability)). Attributes: [Circuit breaker](../policies/circuit-breaker.md).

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

The limiter caps the calls this application instance makes, for example to stay within a provider's quota; with
several replicas, each has its own permits. Past the permits, the call fails with `RateLimitExceededException`,
mapped to a 429 [below](#feature-rejections). A `maxWait` makes the call wait for its permit instead: on a worker
thread that blocks the thread, so for an endpoint on the event loop return a `CompletionStage`, whose wait blocks
nothing. Attributes: [Rate limiter](../policies/rate-limiter.md).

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

Blocking endpoints share Quarkus's worker pool (`quarkus.thread-pool.max-threads`): a bulkhead keeps one slow
dependency from taking all of its threads, and the call past the limit fails at once with `BulkheadFullException`
(a 503 with the [mapper](#feature-rejections)). With a `maxWait`, a sync call waits on its worker thread. It replaces
SmallRye's `@Bulkhead(10)`, without `@Asynchronous` ([comparison](#smallrye)). Attributes:
[Bulkhead](../policies/bulkhead.md).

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

Instead of a fixed `maxConcurrent`, the limit follows the dependency's latency between `minLimit` and `maxLimit`; a
call past it fails with `AdaptiveLimitFullException` (a 503 with the [mapper](#feature-rejections)). A test that
fills the limit needs to know it, so pin it in the `%test` profile:

<!-- snippet: quarkus-feature-adaptive-limit-properties -->
```properties
%test.resilience4cata.instances.feature-search.adaptive-limit.initial-limit=2
%test.resilience4cata.instances.feature-search.adaptive-limit.min-limit=2
%test.resilience4cata.instances.feature-search.adaptive-limit.max-limit=2
```

The Dev UI card shows the current limit while you load the application in dev mode ([Dev UI](#dev-ui)). Attributes:
[Adaptive limit](../policies/adaptive-limit.md).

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

A sync timeout interrupts the thread that runs the call, so keep sync `@Timeout` methods on worker threads (blocking
endpoints, the default for a plain return type), never on the event loop. The fallback takes a
`CallTimeoutException`, so it answers timeouts only and other failures still reach the caller. A method that returns a
`CompletionStage` or `CompletableFuture` is not interrupted: its stage fails with `CallTimeoutException`, which suits
an endpoint on the event loop:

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

Without a fallback, the [mapper](#feature-rejections) turns the timeout into a 504. Attributes:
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

A hedge needs an async method (`CompletionStage`, `CompletableFuture` or `Mono`): if the first attempt has no answer
after `delay`, a second one starts and the first answer wins. Hedge reads only, since the dependency gets the
request twice. Later attempts start on a new virtual thread, without the caller's `ThreadLocal`s, so do not rely on
`@RequestScoped` beans inside the method; a [`ContextPropagator`](async.md#context) bean carries the MDC and other
thread-locals there. SmallRye Fault Tolerance has no hedging. Attributes:
[Hedge](../policies/hedge.md).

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

The fallback method is checked at compile time: its name, parameters and return type. It must not be `private`,
because the generated subclass calls it; its exception parameter chooses the failures it answers (`Exception` here,
so `Error`s propagate). It also answers rejections, such as an open breaker, which is usually what you want for a
page fragment. It replaces SmallRye's `@Fallback(fallbackMethod = …)` ([comparison](#smallrye)). Attributes:
[Fallback](../policies/fallback.md).

### Combining and ordering :id=feature-combining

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

The policies nest in a fixed order, whatever the order of the annotations: Fallback → Retry → CircuitBreaker →
RateLimiter → AdaptiveLimit → Timeout → Bulkhead → method. So each attempt goes through the breaker (which records
every failed attempt) and gets its own timeout. `@PolicyOrder` moves the listed layers to the place of the outermost
of them: `{TIMEOUT, RETRY}` gives one deadline for all the attempts and pauses together. When the same stack repeats
across beans, give it a name with a [bundle](bundles.md). Instance settings still come from `application.properties`
([configuration](#configuration)).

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

For code you cannot annotate (a third-party client, a lambda), inject the extension's `ResilienceRegistry` and build a
`Pipeline` once, in the constructor: it is immutable and thread-safe. The registry is the one the annotated beans
use, with the application's configuration, listeners, metrics and, in tests, the `ManualClock` ([tests](#testing)).
`execute` declares the call's checked exception, and the pipeline's id names its instances. See
[Pipeline API](pipeline.md).

### Rejections as HTTP statuses :id=feature-rejections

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

Without a mapper, every rejection is a 500. `@ServerExceptionMapper` methods outside a resource class apply to every
resource, and the most specific type wins: `RateLimitExceededException` gets its 429 with `Retry-After`, and the other
`CallRejectedException`s (open breaker, full bulkhead or adaptive limit) a 503. `CallTimeoutException` is not a
rejection (the call ran): map it to a 504. Rejections are preallocated and have no stack trace, so they cost little
to throw and there is nothing to log. A failed `Uni` goes through the same mappers ([reactive beans](#reactive)).

## Configuration :id=configuration

The policies read the application's configuration under `resilience4cata.` (or `r4c.`), with the keys of the
[configuration reference](../reference/configuration.md) in camelCase or kebab-case:

<!-- snippet: quarkus-properties -->
```properties
resilience4cata.defaults.retry.delay=50ms
resilience4cata.defaults.circuit-breaker.minimum-calls=20
resilience4cata.configs.slow.retry.delay=500ms
resilience4cata.instances.orders.circuit-breaker.failure-rate-threshold=25
resilience4cata.instances."dev.resilience4cata.quarkus.guide.PaymentsGateway#charge(java.lang.String,long)".timeout.value=3s
%dev.resilience4cata.defaults.retry.max-attempts=2
```

- The values come from SmallRye Config, so every Quarkus source works: `application.properties`, YAML
  (`quarkus-config-yaml`), `.env`, system properties, `-D`, and expressions (`${…}`).
- **Profiles are Quarkus's**: `%dev.`, `%test.`, `%prod.` and your own. resilience4cata's own `profiles.<name>.*`
  keys keep working too.
- **Precedence is Quarkus's**: system properties over environment variables over `application.properties`.
  Environment variables use the [`R4C_` or `RESILIENCE4CATA_` names](configuration.md) of
  `resilience4cata-config` (SmallRye cannot map them back to camelCase keys). A `resilience4cata.properties` file on
  the class path is still read, below all of them.
- **Instance ids** other than letters, digits, `_` and `-` (the derived `<type>#<method>(<parameter types>)`) go in
  double quotes, as above.
- Configuration is read once, at startup, like everywhere else in resilience4cata: there is no reload.
- Keys under `quarkus.resilience4cata.` are the extension's own [switches](#switches).

**Validation at startup.** The registry is created when the application starts, so an unknown key or a bad value
stops it with every problem at once, and the file and line where each key was set:

```text
ERROR [io.quarkus.runtime.Application] Failed to start application
dev.resilience4cata.config.ConfigException: Invalid resilience4cata configuration (1 problem):
  [R4C-CFG-001] unknown key 'resilience4cata.defaults.retry.maxAtempts' (application.properties:2). Did you mean 'resilience4cata.defaults.retry.maxAttempts'? ...
```

At startup the `resilience4cata.instances.<id>.*` keys are also checked against the policy instances created so
far ([`R4C-CFG-013`](../errors.md#r4c-cfg-013)). Quarkus creates beans lazily, so the default is a warning
(`quarkus.resilience4cata.verify-instances=warn`): the wrappers of interfaces are created at startup, but annotated
classes only when first used, unless they are `@Startup` beans. Set `fail` when every protected class is created at
startup.

## Customizers and listeners :id=beans

A `ResilienceRegistryCustomizer` bean adjusts the registry builder, for example a named config in code:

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

Customizers run in `@Priority` order, before the properties, so the properties win:
`resilience4cata.configs.slow.retry.delay` above overrides the customizer's delay and keeps its `maxAttempts`.

Every `EventListener` bean is registered for the event type in its bean types (a raw listener gets every event):

<!-- snippet: quarkus-listener -->
```java
@Produces
@Singleton
EventListener<CircuitBreakerEvent.StateTransition> breakerAlerts(Alerts alerts) {
    return transition -> alerts.send(transition.id() + " is now " + transition.to());
}
```

A `Ticker` bean (the testkit's `ManualClock`) becomes the registry's clock. An application that produces its own
`ResilienceRegistry` bean replaces the extension's (customizers, listeners and metrics are then not applied); the
`ResilienceConfig` bean is still there to build it with `config.applyTo(builder)`.

## Metrics and health :id=observability

- **Metrics**: with `quarkus-micrometer` (and a registry such as `quarkus-micrometer-registry-prometheus`) and
  `resilience4cata-micrometer`, the [Micrometer meters](micrometer.md) are registered automatically and appear on
  `/q/metrics`. Without Micrometer but with `quarkus-opentelemetry` and `resilience4cata-opentelemetry`, the
  [OpenTelemetry metrics](opentelemetry.md) are registered instead (Micrometer is preferred when both are there, as
  SmallRye Fault Tolerance does). Successful calls publish no events, so they cost nothing.
- **Health**: with `quarkus-smallrye-health`, the `resilience4cata` readiness check (`/q/health/ready`) reports
  the state and failure rate of every circuit breaker. It stays **UP** with open breakers: an open breaker is the
  application protecting itself from a failing dependency, not a reason to take it out of load balancing. List the
  breakers that should turn it DOWN in `quarkus.resilience4cata.health.down-when-open` (`*` for all).
- There is no HTTP endpoint (in dev mode there is the [Dev UI card](#dev-ui)): `registry.snapshot().toMap()` has everything, if you want to expose it, and `ResilienceEvents` the [event history](#dev-ui).

## Dev UI :id=dev-ui

In dev mode (`quarkus dev`, or `./gradlew quarkusDev`), the Dev UI at `/q/dev-ui` has a resilience4cata card. Its
*Policies* page lists every policy instance the registry has created so far, refreshed every two seconds while the
page is visible:

| Policy | What the page shows |
|---|---|
| Circuit breakers | state, failure and slow-call rates, calls in the window (failed, slow) |
| Bulkheads | concurrent calls against the maximum, waiting calls |
| Rate limiters | available permits against the permits per period |
| Adaptive limits | algorithm, current limit and its bounds, calls in flight, latency of the last window and long-term latency |
| Retries, hedges | maximum attempts (and delay), the budget's calls and allowed retries or hedges, when a budget is set |
| Timeouts | the timeout |

Most instances are created on the first call to their method (an annotated class's when the bean is created), so a
policy appears once it has been used. A value with no meaning yet, such as a failure rate before `minimumCalls`, is
shown as a dash.

The page can also force a circuit breaker open, disable it or reset it, as `registry.circuitBreaker(id)` does: handy
to see how the application behaves with a dependency down. The card's *Guide* link opens this section.

With `quarkus.resilience4cata.events.buffer-size` above 0 (from 1.4.0), the card's *Events* page lists the last
events of each instance, newest first: time, instance, event type (`Retry.Retrying`,
`CircuitBreaker.StateTransition`, …), its fields and its failure. The default, 0, keeps none, because the history
makes every rejection, retry and fallback allocate its event and keeps the failures it holds
([cost and memory](observability.md#history)); set it for dev mode only:

```properties
%dev.quarkus.resilience4cata.events.buffer-size=50
```

The history is a bean, `ResilienceEvents`, whose `history()` is the [`EventHistory`](observability.md#history), or
`null` when the size is 0: inject it to serve the events from your own endpoint in other modes. With a
`ResilienceRegistry` producer of your own, register `history()` on it (`.listen(ResilienceEvent.class, history)`):
otherwise the page stays empty, and the startup logs a warning.

None of this exists outside dev mode: the build steps that add the card and its JsonRPC service run only in local
development, so a test or production build has neither.

## SmallRye Fault Tolerance vs resilience4cata :id=smallrye

Quarkus ships its own fault tolerance, [SmallRye Fault Tolerance](https://quarkus.io/guides/smallrye-fault-tolerance)
(`quarkus-smallrye-fault-tolerance`, MicroProfile Fault Tolerance). Both work in the same application, but not on
the same method.

**Choose SmallRye Fault Tolerance** when you want the built-in, standard option: MicroProfile portability,
`@Asynchronous` and Mutiny return types, configuration that can be changed at run time, and nothing to add to the
build.

**Choose resilience4cata** when you want the same code to work outside CDI (plain Java, tests without a container,
Spring Boot), annotations and configuration checked at compile time and startup with coded errors, named configs,
bundles, per-instance overrides, classifiers and hedging, calls on `this` protected in annotated classes, or its
[overhead](../performance.md).

**Mechanism.** SmallRye Fault Tolerance is a CDI interceptor; resilience4cata is generated code that the extension
makes the bean. Neither protects a `new CardPayments()` that CDI did not create.

**Imports.** Both libraries name their annotations `@Retry`, `@CircuitBreaker`, `@Timeout`, `@Bulkhead` and
`@Fallback`, and IDEs import the first match. A method (or class) that carries annotations of both fails the build
with [`R4C-QK-001`](../errors.md#r4c-qk-001) when SmallRye Fault Tolerance is installed (a warning otherwise).
Prefer one library per module, or a [bundle](bundles.md) such as `@ExternalCall` so that the simple names do not
appear at all.

**Mapping.** The defaults differ too: check the [configuration reference](../reference/configuration.md).

| SmallRye / MicroProfile Fault Tolerance | resilience4cata |
|---|---|
| `@Retry(maxRetries = 3)` (retries after the first call) | `@Retry(maxAttempts = 4)` (attempts, the first included) |
| `@Retry(delay = 200, delayUnit = ChronoUnit.MILLIS)` | `@Retry(delay = "200ms", backoff = Backoff.FIXED)` (the default backoff is exponential) |
| `@Retry(jitter = 200)` (± a duration) | `@Retry(jitter = Jitter.FULL)` (`NONE`, `FULL` or `EQUAL`, a share of each delay) |
| `@Retry(maxDuration = 180000)` | `@Retry(maxDuration = "3m")` |
| `@Retry(retryOn = …, abortOn = …)` | `@Retry(retryOn = …, abortOn = …)` |
| `@ExponentialBackoff` | `@Retry(backoff = Backoff.EXPONENTIAL, multiplier = 2, maxDelay = "10s")` |
| `@CircuitBreaker(requestVolumeThreshold = 20, failureRatio = 0.5)` | `@CircuitBreaker(windowSize = 20, minimumCalls = 20, failureRateThreshold = 50)` (a percentage) |
| `@CircuitBreaker(delay = 5000)` | `@CircuitBreaker(waitInOpen = "5s")` |
| `@CircuitBreaker(successThreshold = 1)` | `@CircuitBreaker(halfOpenCalls = 1)` |
| `@CircuitBreaker(failOn = …, skipOn = …)` | `@CircuitBreaker(recordOn = …, ignoreOn = …)` |
| `@Timeout(value = 2, unit = ChronoUnit.SECONDS)` | `@Timeout("2s")` |
| `@Bulkhead(10)` | `@Bulkhead(maxConcurrent = 10)` |
| `@Bulkhead(value = 10, waitingTaskQueue = 10)` with `@Asynchronous` | `@Bulkhead(maxConcurrent = 10, maxWait = "…")` (waits for a time, sync or async) |
| `@RateLimit(value = 100, window = 1, windowUnit = ChronoUnit.SECONDS)` | `@RateLimiter(permits = 100, period = "1s")` |
| `@Fallback(fallbackMethod = "cached")` | `@Fallback(method = "cached")` |
| `@Fallback(MyHandler.class)` | `@Fallback(MyHandler.class)` (a `FallbackHandler`) |
| `@Asynchronous` with `CompletionStage` | a `CompletionStage`/`CompletableFuture` return type is enough |
| `quarkus.fault-tolerance."<id>".retry.max-retries=5` | `resilience4cata.instances.<id>.retry.maxAttempts=6` |
| `quarkus.fault-tolerance.global.retry.max-retries=5` | `resilience4cata.defaults.retry.maxAttempts=6` |

Changing a value at run time, which SmallRye allows, has no counterpart: resilience4cata resolves configuration once,
by design.

## Switches :id=switches

| Property | Phase | Default | Effect |
|---|---|---|---|
| `quarkus.resilience4cata.beans.enabled` | build | `true` | Make the generated classes the beans (subclasses replace annotated classes, wrappers stand for interface beans) |
| `quarkus.resilience4cata.beans.exclude` | build | empty | Bean classes (fully qualified) to leave alone |
| `quarkus.resilience4cata.allow-retry-inside-transaction` | build | `false` | Allow `@Retry`/`@Hedge` on `@Transactional` methods of annotated classes instead of failing with R4C-QK-002 |
| `quarkus.resilience4cata.allow-missing-processor` | build | `false` | Build even when a bean has resilience4cata annotations but no generated class (its policies do not run) instead of failing with R4C-QK-008 |
| `quarkus.resilience4cata.health.enabled` | build | `true` | The readiness check, when SmallRye Health is present |
| `quarkus.resilience4cata.metrics.enabled` | build | `true` | Bind the registry to Micrometer or OpenTelemetry |
| `quarkus.resilience4cata.context-propagation.enabled` | build | `true` | Carry OpenTelemetry's context into the work policies start on another thread ([context](async.md#context-frameworks)) |
| `quarkus.resilience4cata.verify-instances` | run time | `warn` | `fail`, `warn` or `off` for instance keys that match nothing at startup |
| `quarkus.resilience4cata.health.down-when-open` | run time | empty | Breaker ids (or `*`) that turn the readiness check DOWN while open |

## Tests :id=testing

Produce a `ManualClock` bean in your test sources: retry pauses, bulkhead and rate limiter waits and timeouts follow
it, so a test never sleeps ([testing guide](testing.md)).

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

A normal-scoped bean is injected as a client proxy: read and change its state through methods, never through its
fields.

## Native images :id=native

The processor writes GraalVM reachability metadata for every generated class, and `core` initializes its
background threads at run time, so a native build (`-Dquarkus.native.enabled=true`) needs no extra configuration:
annotated classes are instantiated by ArC's generated code, interface wrappers by `Resilient.of`, which finds them
through that metadata. Configuration is read at run time. The project's CI builds this guide's application as a
native image (Mandrel, Quarkus's GraalVM distribution, for JDK 25) and tests it over HTTP: an annotated class, interface and REST client wrappers,
the readiness check, the metrics, and `Mono` and `Flux` methods served through `Uni` and `Multi`
([reactive beans](#reactive)).

## Cost per call :id=cost

The bean is the generated subclass, or the generated wrapper of an annotated interface: no CDI interceptor runs on the
call.

> [!MEASURED]
> AWS `c7g.xlarge` (Graviton3), Quarkus 3.40.1, resilience4cata 0.13.0 against the fastest rival with equivalent
> settings, nanoseconds per call with 1 / 4 threads. The fastest rival is Resilience4j 2.4.0's decorators called by
> hand from a bean, with no interceptor, in every row but the sync timeout, where it is SmallRye Fault Tolerance
> (Resilience4j has none). resilience4cata allocates 0 B in every row. From
> [Framework beans and a full comparison (2026-11-01)](../benchmarks.md#frameworks).

| Call | resilience4cata | Fastest rival |
|---|---:|---:|
| Retry, first attempt succeeds | 1.1 / 1.1 | 22.9 / 51.5 |
| Circuit breaker | 1.5 / 1.5 | 101.6 / 897.6 |
| Bulkhead | 20.4 / 270.2 | 20.3 / 460.8 |
| Timeout, sync call | 24.2 / 23.2 | 1510.2 / 2246.9 |
| Retry, breaker, rate limiter and bulkhead | 62.0 / 329.3 | 217.2 / 1067.9 |

SmallRye Fault Tolerance's interceptors cost 0.3 to 1.9 µs and 0.6 to 2.2 KB per call. On one thread the bulkheads
tie: both take a slot with two atomic operations.

## Limits :id=limits

- Dev mode: whether a live reload reruns the annotation processor has not been checked yet. If a change to the
  annotations seems ignored, restart dev mode.
- Normal-scoped annotated classes need a constructor without parameters (or field injection); annotated classes
  cannot declare producers.
- Interface wrappers: calls on `this` inside the implementation are not protected; one annotated interface per bean;
  producer methods are not wrapped.
- With annotated classes, CDI interceptors such as `@Transactional` run outside the policies; a retried or hedged
  transactional method fails the build ([`R4C-QK-002`](../errors.md#r4c-qk-002)) unless allowed.
- No HTTP endpoint (only the dev-mode [Dev UI card](#dev-ui)), no hot reload of the configuration, no per-call metrics.
