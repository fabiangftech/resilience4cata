# Micronaut: metrics and health

What Micronaut gets from the registry: metrics, health and a view of every instance.

## What to add :id=dependencies

Each feature needs a Micronaut module, and the metrics a resilience4cata module too. The versions come from the Micronaut platform and from the resilience4cata BOM ([install](micronaut.md#install)). Each Micrometer registry brings `micronaut-micrometer-core`, which provides the `MeterRegistry` bean.

| To get | Add |
| --- | --- |
| Health and the `resilience4cata` endpoint | `io.micronaut:micronaut-management` |
| Metrics on `/prometheus` | `dev.resilience4cata:resilience4cata-micrometer`, `io.micronaut.micrometer:micronaut-micrometer-registry-prometheus` and management ([example](#prometheus)) |
| Metrics pushed over OTLP | `dev.resilience4cata:resilience4cata-micrometer` and `io.micronaut.micrometer:micronaut-micrometer-registry-otlp` ([OTLP](#otlp)) |
| Metrics on an OpenTelemetry SDK you build | `dev.resilience4cata:resilience4cata-opentelemetry` and your `OpenTelemetry` bean ([OpenTelemetry](#opentelemetry)) |

## Metrics, health and the endpoint :id=management

- **Metrics**: with `resilience4cata-micrometer` on the class path and a `MeterRegistry` bean (from
  `micronaut-micrometer-core`), the [Micrometer meters](micrometer.md) are registered automatically. Successful
  calls publish no events, so they cost nothing.
- **Health**: with `micronaut-management`, the `resilience4cata` health indicator reports every circuit breaker
  (state, failure and slow-call rates, calls in the window). It stays **UP** with open breakers: an open breaker
  is the application protecting itself from a failing dependency, not a reason to restart it or take it out of
  load balancing. List the breakers that should turn it DOWN (UNKNOWN while half open) in
  `resilience4cata.micronaut.health.down-when-open` (`*` for all). It is neither `@Liveness` nor `@Readiness`, so
  it counts only in `/health`.
- **Endpoint**: `GET /resilience4cata` returns `registry.snapshot()` as JSON ([its shape](observability.md#snapshots)), and `GET /resilience4cata/{instance}`
  the policies of one instance id. The last events are a separate endpoint ([event history](#events)). Like Micronaut's own endpoints it
  is sensitive by default: configure it with `endpoints.resilience4cata.enabled` and
  `endpoints.resilience4cata.sensitive`.
- **Forcing a breaker open, or resetting it**: `POST /resilience4cata/{instance}` with
  `{"circuitBreaker": "force-open"}` calls the breaker's `forceOpen()`, which rejects every call until a reset, and
  `{"circuitBreaker": "reset"}` its `reset()`, back to closed with an empty window. The answer is the instance's
  snapshot after the change: 404 when no circuit breaker has that id, 400 for another value. Like the write
  operation of Micronaut's `loggers` endpoint, it stays sensitive when the reads are not, until
  `endpoints.resilience4cata.write-sensitive` is `false`.

### Prometheus :id=prometheus

A complete example, from the dependencies to the scrape. Add Micronaut's Prometheus registry, management (for the
endpoint) and the module:

<!-- tabs:start -->

#### **Gradle**

```groovy
dependencies {
    implementation 'io.micronaut.micrometer:micronaut-micrometer-registry-prometheus'
    implementation 'io.micronaut:micronaut-management'
    implementation 'dev.resilience4cata:resilience4cata-micrometer'
}
```

#### **Gradle (Kotlin)**

```kotlin
dependencies {
    implementation("io.micronaut.micrometer:micronaut-micrometer-registry-prometheus")
    implementation("io.micronaut:micronaut-management")
    implementation("dev.resilience4cata:resilience4cata-micrometer")
}
```

#### **Maven**

```xml
<dependency>
  <groupId>io.micronaut.micrometer</groupId>
  <artifactId>micronaut-micrometer-registry-prometheus</artifactId>
</dependency>
<dependency>
  <groupId>io.micronaut</groupId>
  <artifactId>micronaut-management</artifactId>
</dependency>
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-micrometer</artifactId>
</dependency>
```

<!-- tabs:end -->

Turn the export on and open the endpoint, which is sensitive by default:

<!-- snippet: micronaut-prometheus-yaml -->
```yaml
micronaut:
  metrics:
    export:
      prometheus:
        enabled: true
endpoints:
  prometheus:
    sensitive: false
```

Take a bean in front of an inventory service that is down:

<!-- snippet: micronaut-prometheus-bean -->
```java
@Singleton
public class Inventory {

    @Retry(name = "inventory", maxAttempts = 2, delay = "10ms")
    @CircuitBreaker(name = "inventory", windowSize = 4, minimumCalls = 4)
    public int stock(String sku) {
        throw new IllegalStateException("inventory service down"); // a call to the service, down here
    }
}
```

After two calls that fail twice each and a third that the open breaker rejects, `GET /prometheus` contains these
lines. They come from a real scrape in the project's tests, without the `# HELP` and `# TYPE` lines and the
application's other meters:

<!-- snippet: micronaut-prometheus -->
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

To push the metrics to an OpenTelemetry collector, add Micronaut's OTLP registry next to the Micrometer module. It exports Micrometer's meters over OTLP, and the resilience4cata meters with them, with no code:

<!-- tabs:start -->

#### **Gradle**

```groovy
dependencies {
    implementation 'io.micronaut.micrometer:micronaut-micrometer-registry-otlp'
    implementation 'dev.resilience4cata:resilience4cata-micrometer'
}
```

#### **Gradle (Kotlin)**

```kotlin
dependencies {
    implementation("io.micronaut.micrometer:micronaut-micrometer-registry-otlp")
    implementation("dev.resilience4cata:resilience4cata-micrometer")
}
```

#### **Maven**

```xml
<dependency>
  <groupId>io.micronaut.micrometer</groupId>
  <artifactId>micronaut-micrometer-registry-otlp</artifactId>
</dependency>
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-micrometer</artifactId>
</dependency>
```

<!-- tabs:end -->

Turn the export on and point it at your collector (Micrometer's default address is `http://localhost:4318/v1/metrics`):

```yaml
micronaut:
  metrics:
    export:
      otlp:
        enabled: true
        url: http://collector:4318/v1/metrics
```

### Event history :id=events

From 1.4.0, `resilience4cata.micronaut.events.buffer-size` above 0 keeps the last events of each instance id in an
[`EventHistory`](observability.md#history) bean and adds the `resilience4cataevents` endpoint:
`GET /resilience4cataevents` returns the events of every instance and `GET /resilience4cataevents/{instance}` those
of one, oldest first (404 when no policy has that id). Like the `resilience4cata` endpoint it is sensitive by
default.

```yaml
resilience4cata:
  micronaut:
    events:
      buffer-size: 50
endpoints:
  resilience4cataevents:
    sensitive: false
```

Each event has its `id`, `type` (`Retry.Retrying`, `CircuitBreaker.StateTransition`, …), `time` and fields
([the JSON](observability.md#history)). The default, 0, keeps nothing and has no endpoint, because the history makes
every rejection, retry and fallback allocate its event and keeps the failures it holds
([cost and memory](observability.md#history)). A value that is not a number of 0 or more fails the startup
([`R4C-MN-006`](../errors.md#r4c-mn-006)). The history uses the application's `Ticker` bean when there is one. A
registry of your own (`@Replaces(ResilienceRegistry.class)`) built from the injected `ResilienceRegistry.Builder`
calls it; one built with `ResilienceRegistry.builder()` must register it (`.listen(ResilienceEvent.class, history)`),
otherwise the endpoint stays empty, and the startup logs a warning.

### OpenTelemetry :id=opentelemetry

The module binds only Micrometer, and the simpler way to OpenTelemetry is the [OTLP](#otlp) export of those meters. The [OpenTelemetry metrics](opentelemetry.md) are for an application that records its metrics on an OpenTelemetry SDK it builds, with a meter provider, its reader and its exporter. Add the module:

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

and these beans to a `@Factory`, next to your `OpenTelemetry` bean:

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

The first listener registers the counters' listener on the builder before the registry is built, the second binds
the gauges when the registry is created, and `preDestroy = "close"` removes the gauges when the context stops.
With Micrometer on the class path too, set `resilience4cata.micronaut.metrics.enabled=false` so that events are
not counted twice.
