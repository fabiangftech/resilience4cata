# Spring Boot: metrics and health

What Spring Boot gets from the registry: metrics, health and a view of every instance.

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

The auto-configuration binds only Micrometer. To export the [OpenTelemetry metrics](opentelemetry.md) instead,
add `dev.resilience4cata:resilience4cata-opentelemetry` and three beans next to your `OpenTelemetry` bean:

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
