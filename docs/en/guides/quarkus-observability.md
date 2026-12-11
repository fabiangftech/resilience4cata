# Quarkus: metrics and health

What Quarkus gets from the registry: metrics, health and a view of every instance.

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
