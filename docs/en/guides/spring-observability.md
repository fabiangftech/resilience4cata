# Spring Boot: metrics and health

What Spring Boot gets from the registry: metrics, health and a view of every instance.

## What to add :id=dependencies

Each feature needs a part of Spring Boot, and the metrics a resilience4cata module too. The versions come from Spring Boot and from the resilience4cata BOM ([install](spring.md#install)).

| To get | Add |
| --- | --- |
| Health and the `resilience4cata` endpoint | `org.springframework.boot:spring-boot-starter-actuator` |
| Metrics on `/actuator/prometheus` | `dev.resilience4cata:resilience4cata-micrometer`, the Actuator starter and `io.micrometer:micrometer-registry-prometheus` ([example](#prometheus)) |
| Metrics pushed over OTLP | `dev.resilience4cata:resilience4cata-micrometer` and `org.springframework.boot:spring-boot-starter-opentelemetry` ([OTLP](#otlp)) |
| Metrics on an OpenTelemetry SDK you build | `dev.resilience4cata:resilience4cata-opentelemetry` and an `SdkMeterProvider` bean ([OpenTelemetry](#opentelemetry)) |

## Metrics, health and the endpoint :id=actuator

- **Metrics**: with `resilience4cata-micrometer` on the class path and a `MeterRegistry` bean (Spring Boot
  Actuator's), the [Micrometer meters](micrometer.md) are registered automatically. Successful calls publish no
  events, so they cost nothing. There are no per-call observations (`ObservationRegistry`): one per call would
  allocate and read the clock on every success.
- **Health**: the `resilience4cata` health indicator reports every circuit breaker (state, failure and slow-call
  rates, calls in the window). It stays **UP** with open breakers: an open breaker is the application protecting
  itself from a failing dependency, not a reason to restart it or take it out of load balancing. List the
  breakers that should turn it DOWN (UNKNOWN while half open) in
  `resilience4cata.spring.health.down-when-open` (`*` for all). It is not part of the liveness or readiness
  groups unless you add it.
- **Endpoint**: `GET /actuator/resilience4cata` returns `registry.snapshot()` as JSON ([its shape](observability.md#snapshots)), and
  `GET /actuator/resilience4cata/{instance}` the policies of one instance id. The last events are a separate endpoint ([event history](#events)). Expose it
  like any endpoint: `management.endpoints.web.exposure.include=health,resilience4cata`.
- **Forcing a breaker open, or resetting it**: `POST /actuator/resilience4cata/{instance}` with
  `{"circuitBreaker": "force-open"}` calls the breaker's `forceOpen()`, which rejects every call until a reset, and
  `{"circuitBreaker": "reset"}` its `reset()`, back to closed with an empty window. The answer is the instance's
  snapshot after the change: 404 when no circuit breaker has that id, 400 for another value. The endpoint's access
  is read-only by default, so the operation answers only with
  `management.endpoint.resilience4cata.access=unrestricted`. Keep it behind the actuator's security.

### Prometheus :id=prometheus

A complete example, from the dependencies to the scrape. Add Actuator, Micrometer's Prometheus registry and the
module:

<!-- tabs:start -->

#### **Gradle**

```groovy
dependencies {
    implementation 'org.springframework.boot:spring-boot-starter-actuator'
    implementation 'io.micrometer:micrometer-registry-prometheus'
    implementation 'dev.resilience4cata:resilience4cata-micrometer'
}
```

#### **Gradle (Kotlin)**

```kotlin
dependencies {
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("io.micrometer:micrometer-registry-prometheus")
    implementation("dev.resilience4cata:resilience4cata-micrometer")
}
```

#### **Maven**

```xml
<dependency>
  <groupId>org.springframework.boot</groupId>
  <artifactId>spring-boot-starter-actuator</artifactId>
</dependency>
<dependency>
  <groupId>io.micrometer</groupId>
  <artifactId>micrometer-registry-prometheus</artifactId>
</dependency>
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-micrometer</artifactId>
</dependency>
```

<!-- tabs:end -->

Expose the scrape endpoint:

<!-- snippet: spring-prometheus-properties -->
```properties
management.endpoints.web.exposure.include=health,prometheus
```

Take a bean in front of an inventory service that is down:

<!-- snippet: spring-prometheus-bean -->
```java
@Service
public class Inventory {

    @Retry(name = "inventory", maxAttempts = 2, delay = "10ms")
    @CircuitBreaker(name = "inventory", windowSize = 4, minimumCalls = 4)
    public int stock(String sku) {
        throw new IllegalStateException("inventory service down"); // a call to the service, down here
    }
}
```

After two calls that fail twice each and a third that the open breaker rejects, `GET /actuator/prometheus` contains
these lines. They come from a real scrape in the project's tests, without the `# HELP` and `# TYPE` lines and the
application's other meters:

<!-- snippet: spring-prometheus -->
```text
r4c_calls_rejected_total{kind="circuitbreaker",name="inventory"} 1.0
r4c_circuitbreaker_failure_rate_percent{name="inventory"} NaN
r4c_circuitbreaker_slow_call_rate_percent{name="inventory"} NaN
r4c_circuitbreaker_state{name="inventory",state="closed"} 0.0
r4c_circuitbreaker_state{name="inventory",state="disabled"} 0.0
r4c_circuitbreaker_state{name="inventory",state="forced_open"} 0.0
r4c_circuitbreaker_state{name="inventory",state="half_open"} 0.0
r4c_circuitbreaker_state{name="inventory",state="open"} 1.0
r4c_circuitbreaker_transitions_total{from="closed",name="inventory",to="open"} 1.0
r4c_retry_gave_up_total{name="inventory",reason="max_attempts"} 2.0
r4c_retry_gave_up_total{name="inventory",reason="not_retryable"} 1.0
r4c_retry_retries_total{name="inventory"} 2.0
```

Each call retried once (`r4c_retry_retries_total`) and gave up after its two attempts (`max_attempts`). The fourth
failure opened the breaker, which rejected the third call (`r4c_calls_rejected_total`); the retry does not retry a
rejection, so it gave up at once (`not_retryable`). The failure rate is NaN while the breaker is open. Every meter
and its tags are in [Micrometer](micrometer.md#metrics), and the PromQL for a dashboard in
[Grafana panels](micrometer.md#grafana).

### OTLP :id=otlp

To push the metrics to an OpenTelemetry collector, add Spring Boot's OpenTelemetry starter next to the Micrometer module. The starter exports Micrometer's meters over OTLP, and the resilience4cata meters with them, with no code:

<!-- tabs:start -->

#### **Gradle**

```groovy
dependencies {
    implementation 'org.springframework.boot:spring-boot-starter-opentelemetry'
    implementation 'dev.resilience4cata:resilience4cata-micrometer'
}
```

#### **Gradle (Kotlin)**

```kotlin
dependencies {
    implementation("org.springframework.boot:spring-boot-starter-opentelemetry")
    implementation("dev.resilience4cata:resilience4cata-micrometer")
}
```

#### **Maven**

```xml
<dependency>
  <groupId>org.springframework.boot</groupId>
  <artifactId>spring-boot-starter-opentelemetry</artifactId>
</dependency>
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-micrometer</artifactId>
</dependency>
```

<!-- tabs:end -->

They go to Micrometer's default address, `http://localhost:4318/v1/metrics`. Point `management.otlp.metrics.export.url` at your collector. On Spring Boot 3.5, which has no OpenTelemetry starter, add `io.micrometer:micrometer-registry-otlp` in its place: the same property applies.

### Event history :id=events

From 1.4.0, `resilience4cata.spring.events.buffer-size` above 0 keeps the last events of each instance id in an
[`EventHistory`](observability.md#history) bean and adds the `resilience4cataevents` endpoint, read-only:
`GET /actuator/resilience4cataevents` returns the events of every instance and
`GET /actuator/resilience4cataevents/{instance}` those of one, oldest first (404 when no policy has that id).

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

The default, 0, keeps nothing and has no endpoint: Resilience4j's event endpoints are on by default, these are not,
because the history makes every rejection, retry and fallback allocate its event and keeps the failures it holds
([cost and memory](observability.md#history)). A negative size fails the startup
([`R4C-SPR-007`](../errors.md#r4c-spr-007)). The history uses the application's `Ticker` bean when there is one, so
it follows a manual clock in tests; an `EventHistory` bean of your own replaces it. With a `ResilienceRegistry` bean
of your own, register the history on it (`.listen(ResilienceEvent.class, history)`): otherwise the endpoint stays
empty, and the startup logs a warning.

### OpenTelemetry :id=opentelemetry

The auto-configuration binds only Micrometer, and the simpler way to OpenTelemetry is the [OTLP](#otlp) export of those meters. The [OpenTelemetry metrics](opentelemetry.md) are for an application that records its metrics on an OpenTelemetry SDK it builds: Spring Boot's `OpenTelemetry` bean records metrics only once you declare an `SdkMeterProvider` bean, with its reader and exporter. Add the module:

<!-- tabs:start -->

#### **Gradle**

```groovy
dependencies {
    implementation 'dev.resilience4cata:resilience4cata-opentelemetry'
}
```

#### **Gradle (Kotlin)**

```kotlin
dependencies {
    implementation("dev.resilience4cata:resilience4cata-opentelemetry")
}
```

#### **Maven**

```xml
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-opentelemetry</artifactId>
</dependency>
```

<!-- tabs:end -->

and three beans next to your `OpenTelemetry` bean:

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

The customizer registers the counters' listener before the registry is built, the gauges are bound once every
singleton exists, and the metrics bean is closed with the context, which removes the gauges. With Micrometer on
the class path too, set `resilience4cata.spring.metrics.enabled=false` so that events are not counted twice.
