# Micronaut: metrics and health

What Micronaut gets from the registry: metrics, health and a view of every instance.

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

The module binds only Micrometer. To export the [OpenTelemetry metrics](opentelemetry.md) instead, add
`dev.resilience4cata:resilience4cata-opentelemetry` and these beans to a `@Factory`, next to your `OpenTelemetry`
bean:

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
