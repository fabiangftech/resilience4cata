# Observability

See what the policies do through events, read their state through snapshots and handles, and build metrics, logs and health checks on top of both.

resilience4cata gives you two building blocks:

1. **Events**: a record for each thing a policy does other than letting a call through (a retry, a breaker transition, a rejection, a timeout, a fallback), delivered to listeners you register on the registry builder.
2. **Snapshots and handles**: the current state of each instance, read when you ask for it.

> [!TIP]
> For metrics, add the [Micrometer module](micrometer.md) or the [OpenTelemetry module](opentelemetry.md): three lines of setup give you the [metrics below](#metric-names), built on these two blocks. This page describes the blocks themselves, for logging, health checks, or another metrics library.

## Events :id=events

Every event implements the sealed interface `dev.resilience4cata.event.ResilienceEvent`, with `id()` (the instance id: the `name`, the derived `pkg.Type#method(java.lang.String,int)` id, or a pipeline id) and `nanoTime()` (a reading of the registry's clock: `System.nanoTime()`, or the [manual clock](testing.md) in tests). Events carry no time of day: a listener runs synchronously, on the thread where the event happens, so `Instant.now()` read in it is the event's time (in tests, read the manual clock instead). Each policy has its own sealed interface of records:

| Policy | Event record | Fields (after `id`, `nanoTime`) | Published when |
|---|---|---|---|
| Circuit breaker | `CircuitBreakerEvent.StateTransition` | `CircuitBreakerState from`, `CircuitBreakerState to` | the state changes, exactly once per change, including `forceOpen()`, `disable()` and `reset()` |
| Circuit breaker | `CircuitBreakerEvent.Rejected` | `CircuitBreakerState state` | a call is rejected (`OPEN`, `FORCED_OPEN`, or `HALF_OPEN` with every probe taken) |
| Retry | `RetryEvent.Retrying` | `int attempt`, `Duration delay`, `@Nullable Throwable failure` | an attempt failed and another one will run after `delay`; `failure` is `null` when a [classifier](classifiers.md) rejected a result |
| Retry | `RetryEvent.GaveUp` | `int attempts`, `RetryEvent.Reason reason`, `@Nullable Throwable failure` | the retry stops without a success: `MAX_ATTEMPTS`, `MAX_DURATION`, `NOT_RETRYABLE` (the failure is not in `retryOn`, is in `abortOn`, or is an open breaker's `CallNotPermittedException`), `INTERRUPTED`, `CLASSIFIER_FAILED`, `BUDGET_EXHAUSTED` (the [retry budget](../policies/retry.md#retry-budget) is used up) |
| Hedge | `HedgeEvent.Hedged` | `int attempt`, `HedgeEvent.Reason reason` | a [hedge](../policies/hedge.md) started attempt `attempt` (2 or more) next to the others: `DELAY` (no result within `delay`) or `FAILURE` (an attempt failed with a failure in `hedgeOn`) |
| Hedge | `HedgeEvent.Won` | `int attempt` | attempt `attempt` (2 or more) succeeded first and the others were cancelled; not published when the first attempt wins |
| Hedge | `HedgeEvent.Skipped` | `int attempt`, `HedgeEvent.SkipReason reason` | a hedge that would have started did not: `BUDGET_EXHAUSTED` (the hedge budget is used up), `REJECTED` (an inner policy rejected an attempt), `ABORTED` (a failure in `abortOn`, or not in `hedgeOn`, ended the call) |
| Hedge | `HedgeEvent.Failed` | `int attempts`, `Throwable failure` | the hedged call fails with `failure` after `attempts` attempts |
| Rate limiter | `RateLimiterEvent.Rejected` | none | a call is rejected with `RateLimitExceededException` |
| Timeout | `TimeoutEvent.TimedOut` | `Duration timeout` | a call times out |
| Bulkhead | `BulkheadEvent.Rejected` | `int maxConcurrent` | a call is rejected with `BulkheadFullException` |
| Adaptive limit | `AdaptiveLimitEvent.Rejected` | `int limit` | a call is rejected with `AdaptiveLimitFullException` |
| Adaptive limit | `AdaptiveLimitEvent.LimitChanged` | `int from`, `int to`, `Duration windowLatency` | a window ended and the [adaptive limit](../policies/adaptive-limit.md) moved its limit |
| Fallback | `FallbackEvent.Applied` | `Throwable failure` | a fallback is about to run for `failure`; not published when the failure is rethrown because no fallback takes it (`skipOn`, or no sibling method accepts its type) |

A retry with `enabled = false` publishes nothing. A first failure that is not retryable publishes `GaveUp` with `attempts = 1` and `NOT_RETRYABLE`.

### Listening :id=listening

Listeners are registered on `ResilienceRegistry.Builder`, and only there: they are fixed when the registry is built. Listen to one record type, a whole policy interface, or `ResilienceEvent`; on every instance, or on one instance id:

<!-- snippet: observability-listen -->
```java
ResilienceRegistry registry = ResilienceRegistry.builder()
        // one record type, on every instance
        .listen(CircuitBreakerEvent.StateTransition.class,
                t -> log.add(t.id() + ": " + t.from() + " -> " + t.to()))
        // every retry event (Retrying and GaveUp), on one instance only
        .listen("payments", RetryEvent.class, e -> log.add(e.toString()))
        // everything: keep a default branch, new policies add event types
        .listen(ResilienceEvent.class, e -> {
            switch (e) {
                case RetryEvent.GaveUp g -> log.add("gave up after " + g.attempts() + ": " + g.reason());
                default -> { }
            }
        })
        .build();
```

- **Listeners run synchronously** on the thread that caused the event: the caller's thread, or a library virtual thread for async timeouts and delayed async retries. Keep them fast; hand slow work (a network call) to your own executor.
- **An exception thrown by a listener** does not reach the call or the other listeners: it goes to the thread's uncaught exception handler.
- **Order:** events published from different threads can arrive out of order; each breaker transition arrives exactly once.
- `EventListener<E>` is a functional interface (`void onEvent(E event)`), so a lambda or a method reference works.

> [!IMPORTANT]
> **New versions add event types.** The hierarchy is sealed and grows in minor versions (a new policy brings its own event interface, as `HedgeEvent` did in 0.4.0). Keep a `default` branch in a `switch` over `ResilienceEvent` or over one policy's interface, or listen to the record types you need (`listen(RetryEvent.GaveUp.class, …)`), which new types never affect. Code compiled against an older version that receives an unknown type throws `MatchException` in the listener; like any listener exception it goes to the uncaught exception handler and never breaks the call.

### What events cost :id=cost

Each policy resolves its listeners once, when the instance is created, into one field per event type. An event type nobody listens to costs **one null check, and only on non-success paths**. A successful call publishes nothing and checks nothing. When someone listens, the event record is allocated and the clock is read only at that point.

There are **no per-call counters** (no "successful calls" or latency totals) by design: a counter updated on every call would be a shared write on the hot path. If you need call counts or latency, measure them in your own code around the call, or with your HTTP client's or framework's metrics.

### Event history :id=history

*Since 1.4.0.*

`EventHistory` (from 1.4.0) is a listener that keeps the last events of each instance id, for a page or an endpoint
that shows what happened recently. It is off unless you register it; the [Spring Boot](spring-observability.md#events),
[Micronaut](micronaut-observability.md#events) and [Quarkus](quarkus-observability.md#dev-ui) integrations register one when a buffer size is
set.

<!-- snippet: observability-history -->
```java
EventHistory history = EventHistory.create(50); // the last 50 events of each instance id
ResilienceRegistry registry = ResilienceRegistry.builder()
        .listen(ResilienceEvent.class, history)
        .build();
```

<!-- snippet: observability-history-read -->
```java
List<ResilienceEvent> recent = history.events("payments"); // oldest first
Map<String, Object> json = history.toMap("payments"); // {"events": [{"id": ..., "type": ..., "time": ...}]}
```

- **Reads**: `ids()`, `events(id)` and `events()` (every instance) return the records as published, oldest first.
  `toMap()` and `toMap(id)` return `{"events": [...]}`, the JSON of the endpoints: each event has its `id`, its `type`
  (`Retry.Retrying`, `CircuitBreaker.StateTransition`, …), its `time` (ISO-8601) and its fields, durations as
  ISO-8601 strings and a failure as `{"type": <class name>, "message": ...}` (`contract/event-json.txt` lists every
  path). Reading never blocks a call; an event published while you read may be missing from that read.
- **Time of day**: events carry only the registry clock's `nanoTime`, so `time` is computed when you read: now, minus
  how long ago the event happened. It follows the [manual clock](testing.md) in tests
  (`EventHistory.create(capacity, ticker, clock)`).
- **Each instance has its own ring** of `capacity` events, created at its first event: a busy instance does not push
  out the events of a quiet one. Rings are never removed, so with ids made at run time (a `Pipeline` per tenant, say)
  the history grows with every new id: use it where your code names the instances.

> [!WARNING]
> **Turning the history on makes every event allocate.** With no listener a policy creates no event at all
> ([what events cost](#cost)); the history listens to every type, so every rejection, retry, timeout and fallback
> allocates its record and reads the clock. A success still publishes nothing. The history also **keeps the
> failures** of `Retrying`, `GaveUp`, `Failed` and `Applied` events, with their stack traces and whatever they
> reference, until newer events replace them: up to `capacity` per instance. Keep the size small (tens, not
> thousands).

> [!MEASURED]
> On AWS Graviton3, a retry that fails once costs 7 ns with no listener and 80 ns with the history on one thread;
> with four threads failing at once on one instance, 7 and about 200 ns, as they contend for that instance's ring.
> Resilience4j 2.4.0 with its `CircularEventConsumer` takes 423 and 2,480 ns for the same call
> ([benchmarks](../benchmarks.md#event-history)).

## Snapshots :id=snapshots

`registry.snapshot()` returns a `ResilienceSnapshot` with one list per policy, each sorted by instance id. It is built when you call it, never on the call path, and may allocate and walk the breaker windows: call it at scrape or health-check time, not per request.

<!-- snippet: observability-snapshot -->
```java
ResilienceSnapshot snapshot = registry.snapshot(); // built when asked, never on the call path
for (CircuitBreakerSnapshot b : snapshot.circuitBreakers()) {
    lines.add(b.id() + " " + b.state() + " failureRate=" + b.failureRate()
            + " buffered=" + b.bufferedCalls() + " failed=" + b.failedCalls() + " slow=" + b.slowCalls());
}
for (BulkheadSnapshot b : snapshot.bulkheads()) {
    lines.add(b.id() + " in use " + b.concurrentCalls() + "/" + b.maxConcurrent()
            + ", waiting " + b.waitingCalls() + ", free " + b.availableSlots());
}
for (RateLimiterSnapshot r : snapshot.rateLimiters()) {
    lines.add(r.id() + " permits " + r.availablePermits() + "/" + r.permits());
}
```

| Record | Fields |
|---|---|
| `CircuitBreakerSnapshot` | `id`, `state`, `failureRate` and `slowCallRate` (percent, or `-1` until the window holds `minimumCalls` calls, `halfOpenCalls` while half-open; `slowCallRate` is also `-1` when slow-call detection is off), `bufferedCalls`, `failedCalls`, `slowCalls` (calls in the current window: the sliding window while closed, the probes while half-open, none while open, forced open or disabled) |
| `BulkheadSnapshot` | `id`, `concurrentCalls`, `waitingCalls`, `maxConcurrent`, and the method `availableSlots()` |
| `AdaptiveLimitSnapshot` | `id`, `algorithm`, `limit`, `concurrentCalls`, `minLimit`, `maxLimit`, `windows` (ended so far), `windowLatency` (the last window's average), `longTermLatency` (Gradient2's long-term average), and the method `availableSlots()` |
| `RateLimiterSnapshot` | `id`, `availablePermits`, `permits` |
| `RetrySnapshot` | `id`, `config` (the resolved `RetryConfig`), `budget` (`calls`, `retries`, `allowedRetries` in the budget's window; `null` without a budget) |
| `HedgeSnapshot` | `id`, `config` (the resolved `HedgeConfig`), `budget` (`calls`, `hedges`, `allowedHedges` in the budget's window; `null` without a budget) |
| `TimeoutSnapshot` | `id`, `config` (the resolved `TimeoutConfig`) |

`snapshot.only(id)` keeps the instances with one id (`isEmpty()` when there is none). `snapshot.toMap()` turns the
snapshot into maps, lists, strings, numbers, booleans and nulls, which any JSON encoder writes as they are: one key
per policy kind, each a list of one map per instance whose keys are the fields above, in that order, with
configurations nested as maps of their attributes. Durations are ISO-8601 strings (`PT0.2S`), enums and classes
their names, and a rate that is not a finite number is `null`. The Spring Boot and Micronaut endpoints serve exactly
this; keys may be added in minor versions, never removed or renamed.

## Handles :id=handles

Handles read one instance live, and the breaker's can also change its state:

| Method | Returns |
|---|---|
| `registry.circuitBreaker(id)` | `CircuitBreakerHandle`: `id()`, `state()`, `config()`, `snapshot()`, `forceOpen()`, `disable()`, `reset()` |
| `registry.circuitBreakers()` | every breaker handle, sorted by id |
| `registry.rateLimiter(id)` | `RateLimiterHandle`: `id()`, `config()`, `availablePermits()`, `snapshot()` |
| `registry.bulkhead(id)` | `BulkheadHandle`: `id()`, `config()`, `concurrentCalls()`, `waitingCalls()`, `snapshot()` |
| `registry.adaptiveLimit(id)` | `AdaptiveLimitHandle`: `id()`, `config()`, `limit()`, `concurrentCalls()`, `snapshot()` |
| `registry.retry(id)` | `RetryHandle`: `id()`, `config()`, `snapshot()` (with a retry budget, its window) |
| `registry.hedge(id)` | `HedgeHandle`: `id()`, `config()`, `snapshot()` (with a hedge budget, its window) |
| `registry.timeout(id)` | `TimeoutHandle`: `id()`, `config()`, `snapshot()`; with several call sites sharing a `name`, the first one's |

An instance exists only once its interface has been wrapped (`Resilient.of`, `Resilient.create`) or its `Pipeline` built; before that, or for an id that does not exist, the lookup throws `IllegalArgumentException` [R4C-REG-009](../errors.md#r4c-reg-009) with the closest id. Only circuit breakers have a list method: enumerate the others through `registry.snapshot()`, or learn about each one as it is created with `registry.addInstanceListener(…)`.

## Metrics :id=metrics

The [Micrometer module](micrometer.md) (`resilience4cata-micrometer`) turns the events into counters and the handles into gauges. Its page has the setup, a real Prometheus scrape, Grafana queries and cardinality advice. The [OpenTelemetry module](opentelemetry.md) (`resilience4cata-opentelemetry`) reports the same metrics, with the same names and tags, through the OpenTelemetry Metrics API, so dashboards work with either.

### Metric names :id=metric-names

Names are lowercase and dotted, as Micrometer recommends (Prometheus shows them as `r4c_retry_retries_total` and so on); every meter has a `name` tag (the instance id: instance ids are fixed in your code, so the tag is bounded) and at most one or two more tags with a fixed set of values. Tag values are lowercase. The tag is not called `instance` because Prometheus adds its own `instance` label (the target's host:port) to every series it scrapes, and would rename ours to `exported_instance`. Two format decisions, fixed from 1.0: names follow Micrometer's (and Resilience4j's) dotted style in both modules, not the `_` inside a segment of OpenTelemetry's semantic conventions, and the circuit breaker's rates are percentages from 0 to 100, like `failureRateThreshold`.

| Meter | Type | Tags | Source |
|---|---|---|---|
| `r4c.calls.rejected` | counter | `name`, `kind` = `circuitbreaker` \| `ratelimiter` \| `adaptivelimit` \| `bulkhead` | `CircuitBreakerEvent.Rejected`, `RateLimiterEvent.Rejected`, `AdaptiveLimitEvent.Rejected`, `BulkheadEvent.Rejected` |
| `r4c.circuitbreaker.transitions` | counter | `name`, `from`, `to` (lowercase states) | `StateTransition` |
| `r4c.retry.retries` | counter | `name` | `Retrying` |
| `r4c.retry.gave.up` | counter | `name`, `reason` (lowercase `Reason`) | `GaveUp` |
| `r4c.hedge.hedged` | counter | `name`, `reason` = `delay` \| `failure` | `Hedged` |
| `r4c.hedge.won` | counter | `name` | `Won` |
| `r4c.hedge.skipped` | counter | `name`, `reason` = `budget_exhausted` \| `rejected` \| `aborted` | `Skipped` |
| `r4c.hedge.failed` | counter | `name` | `Failed` |
| `r4c.adaptivelimit.limit.changes` | counter | `name` | `LimitChanged` |
| `r4c.timeout.timed.out` | counter | `name` | `TimedOut` |
| `r4c.fallback.applied` | counter | `name` | `Applied` |
| `r4c.circuitbreaker.state` | gauge | `name`, `state`: 1 for the current state, 0 for the others | `state()` |
| `r4c.circuitbreaker.failure.rate`, `r4c.circuitbreaker.slow.call.rate` | gauge (percent) | `name` | `snapshot()`; NaN until the window holds `minimumCalls` calls |
| `r4c.bulkhead.concurrent.calls`, `r4c.bulkhead.waiting.calls`, `r4c.bulkhead.max.concurrent` | gauge | `name` | `BulkheadHandle` |
| `r4c.ratelimiter.available.permits` | gauge | `name` | `RateLimiterHandle` |
| `r4c.adaptivelimit.limit`, `r4c.adaptivelimit.concurrent.calls` | gauge | `name` | `AdaptiveLimitHandle` |
| `r4c.circuitbreaker.calls`, `r4c.retry.calls`, `r4c.timeout.calls` | counter | `name`, `outcome` | `callStats()`, only with `recordCalls` or `recordLatency` ([Micrometer](micrometer.md#call-metrics)) |
| `r4c.circuitbreaker.calls.duration`, `r4c.retry.calls.duration`, `r4c.timeout.calls.duration` | counter (seconds) | `name`, `outcome` | `callStats()`, only with `recordLatency` |
| `r4c.retry.attempts` | counter | `name`, `attempt`, `outcome` | `RetryHandle.attemptStats()`, only with `recordAttempts` ([Micrometer](micrometer.md#attempt-metrics)) |
| `r4c.retry.attempts.duration` | counter (seconds) | `name`, `attempt`, `outcome` | `RetryHandle.attemptStats()`, only with `recordAttempts` and `recordLatency` |

### Another metrics library :id=diy

A bridge to another library does what the Micrometer module does, with three pieces of the core API: a listener for the counters, the handles read at collection time for the gauges, and `registry.onInstanceCreated(…)` to learn about instances created after you bound the registry (instances are created when a service is wrapped or a pipeline is built, never during a call):

<!-- snippet: observability-diy -->
```java
ResilienceRegistry registry = ResilienceRegistry.builder()
        // counters: from events, on the thread that caused them
        .listen(RetryEvent.Retrying.class, e -> retries.merge(e.id(), 1L, Long::sum))
        .build();
// gauges: one per instance, read at collection time; new instances are announced once each
registry.onInstanceCreated(() -> {
    for (CircuitBreakerHandle breaker : registry.circuitBreakers()) {
        gauges.putIfAbsent(breaker.id(), () -> breaker.state() == CircuitBreakerState.OPEN ? 1 : 0);
    }
});
```

`onInstanceCreated` runs its action once per new instance, on the thread that creates it, after the instance is visible in `snapshot()` and the handle lookups; it returns a `Registration` whose `close()` stops it. `registry.addInstanceListener(created -> …)` does the same and passes the new instance as a `PolicyInstance`, its kind (`PolicyKind.CIRCUIT_BREAKER`, `RATE_LIMITER`…) and its id, so the bridge can look up that one handle instead of walking them all. Cache your counters by instance and tag values, so an event does not register a meter each time.

## Logging transitions :id=logging

A listener that logs every breaker state change through `System.Logger` (which goes to your logging backend through its JDK bridge, for example SLF4J's `slf4j-jdk-platform-logging`):

<!-- snippet: observability-logging -->
```java
import dev.resilience4cata.CircuitBreakerState;
import dev.resilience4cata.event.CircuitBreakerEvent;
import dev.resilience4cata.event.EventListener;
import java.lang.System.Logger.Level;

/** Logs every circuit breaker state change: a warning when a breaker opens, info otherwise. */
public final class BreakerTransitionLogger implements EventListener<CircuitBreakerEvent.StateTransition> {

    private final System.Logger logger;

    public BreakerTransitionLogger(System.Logger logger) {
        this.logger = logger;
    }

    @Override
    public void onEvent(CircuitBreakerEvent.StateTransition t) {
        boolean opened = t.to() == CircuitBreakerState.OPEN || t.to() == CircuitBreakerState.FORCED_OPEN;
        logger.log(opened ? Level.WARNING : Level.INFO, "Circuit breaker {0}: {1} -> {2}",
                t.id(), t.from(), t.to());
    }
}
```

<!-- snippet: observability-logging-wiring -->
```java
ResilienceRegistry registry = ResilienceRegistry.builder()
        .listen(CircuitBreakerEvent.StateTransition.class, new BreakerTransitionLogger(logger))
        .build();
```

Log transitions and give-ups, not every `Retrying` or rejection: those can arrive at the rate of your traffic during an incident. Count them instead.

## Health checks :id=health

A check built on the snapshot, for a readiness or diagnostics endpoint:

<!-- snippet: observability-health -->
```java
import dev.resilience4cata.CircuitBreakerSnapshot;
import dev.resilience4cata.CircuitBreakerState;
import dev.resilience4cata.ResilienceRegistry;
import java.util.List;

/** A readiness-style check: degraded while any circuit breaker rejects calls. */
public record ResilienceHealth(boolean healthy, List<String> openBreakers) {

    public static ResilienceHealth of(ResilienceRegistry registry) {
        List<String> open = registry.snapshot().circuitBreakers().stream()
                .filter(b -> b.state() == CircuitBreakerState.OPEN || b.state() == CircuitBreakerState.FORCED_OPEN)
                .map(CircuitBreakerSnapshot::id)
                .toList();
        return new ResilienceHealth(open.isEmpty(), open);
    }
}
```

<!-- snippet: observability-health-use -->
```java
ResilienceHealth health = ResilienceHealth.of(registry);
if (!health.healthy()) {
    // report "degraded" with health.openBreakers() on your readiness endpoint
}
```

> [!WARNING]
> Don't wire an open breaker into a **liveness** probe: restarting the service does not fix the dependency the breaker protects, and every instance would restart at once. Report it as degraded, or on a readiness endpoint only if routing traffic away actually helps.
