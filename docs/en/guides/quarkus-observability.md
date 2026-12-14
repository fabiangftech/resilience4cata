# Quarkus: metrics and health

What Quarkus gets from the registry: metrics, health and a view of every instance.

## What to add :id=dependencies

Each feature needs a Quarkus extension, and the metrics a resilience4cata module too. The versions come from the Quarkus platform and from the resilience4cata BOM ([install](quarkus.md#install)).

| To get | Add |
| --- | --- |
| Health on `/q/health/ready` | `io.quarkus:quarkus-smallrye-health` |
| Metrics on `/q/metrics` | `dev.resilience4cata:resilience4cata-micrometer` and `io.quarkus:quarkus-micrometer-registry-prometheus` ([example](#prometheus)) |
| Metrics pushed over OTLP | `dev.resilience4cata:resilience4cata-opentelemetry` and `io.quarkus:quarkus-opentelemetry`, with `quarkus.otel.metrics.enabled=true` ([OpenTelemetry](#opentelemetry)) |
| The Dev UI card | nothing: it is there in dev mode ([Dev UI](#dev-ui)) |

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

### Prometheus :id=prometheus

A complete example, from the dependencies to the scrape. Add Quarkus's Prometheus registry and the module; there is
nothing to configure:

<!-- tabs:start -->

#### **Gradle**

```groovy
dependencies {
    implementation 'io.quarkus:quarkus-micrometer-registry-prometheus'
    implementation 'dev.resilience4cata:resilience4cata-micrometer'
}
```

#### **Gradle (Kotlin)**

```kotlin
dependencies {
    implementation("io.quarkus:quarkus-micrometer-registry-prometheus")
    implementation("dev.resilience4cata:resilience4cata-micrometer")
}
```

#### **Maven**

```xml
<dependency>
  <groupId>io.quarkus</groupId>
  <artifactId>quarkus-micrometer-registry-prometheus</artifactId>
</dependency>
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-micrometer</artifactId>
</dependency>
```

<!-- tabs:end -->

Take a bean in front of an inventory service that is down:

<!-- snippet: quarkus-prometheus-bean -->
```java
@ApplicationScoped
public class Inventory {

    @Retry(name = "inventory", maxAttempts = 2, delay = "10ms")
    @CircuitBreaker(name = "inventory", windowSize = 4, minimumCalls = 4)
    public int stock(String sku) {
        throw new IllegalStateException("inventory service down"); // a call to the service, down here
    }
}
```

After two calls that fail twice each and a third that the open breaker rejects, `GET /q/metrics` contains these
lines. They come from a real scrape in the project's tests, without the `# HELP` and `# TYPE` lines and the
application's other meters:

<!-- snippet: quarkus-prometheus -->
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

### OpenTelemetry :id=opentelemetry

To export the [OpenTelemetry metrics](opentelemetry.md) instead, replace the Micrometer dependencies with Quarkus
OpenTelemetry and the module:

<!-- tabs:start -->

#### **Gradle**

```groovy
dependencies {
    implementation 'io.quarkus:quarkus-opentelemetry'
    implementation 'dev.resilience4cata:resilience4cata-opentelemetry'
}
```

#### **Gradle (Kotlin)**

```kotlin
dependencies {
    implementation("io.quarkus:quarkus-opentelemetry")
    implementation("dev.resilience4cata:resilience4cata-opentelemetry")
}
```

#### **Maven**

```xml
<dependency>
  <groupId>io.quarkus</groupId>
  <artifactId>quarkus-opentelemetry</artifactId>
</dependency>
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-opentelemetry</artifactId>
</dependency>
```

<!-- tabs:end -->

Quarkus OpenTelemetry exports only traces by default; turn its metrics on:

<!-- snippet: quarkus-opentelemetry-properties -->
```properties
quarkus.otel.metrics.enabled=true
```

The extension then binds the registry to the application's `OpenTelemetry`, with no code: the counters and gauges
have the same names and attributes as the Micrometer meters (`r4c.calls.rejected`, `r4c.circuitbreaker.state`, …),
under the instrumentation scope `dev.resilience4cata`, and leave with Quarkus's exporter, OTLP to
`quarkus.otel.exporter.otlp.endpoint` by default. With Micrometer on the class path too, the extension binds
Micrometer only; `quarkus.resilience4cata.metrics.enabled=false` binds neither.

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
