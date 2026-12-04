# Roadmap: what Resilience4j has :id=roadmap

What Resilience4j offers that resilience4cata does not, what we decided for each, and the order of the work. The
[migration page](migrate/from-resilience4j.md#when) points here. It also plans what Resilience4j cannot do, because it
decides everything at run time: checks over a method's whole set of policies at compile time
([beyond Resilience4j](#beyond)).

Each decision is a proposal until its pull request starts: the owner confirms or changes it there. A built item is
marked done here, and in the [plan](plan-1.0.md#after-10), in the pull request that builds it, with its number.

## The rules every item follows :id=rules

- **Compatible within 1.x.** Only additions: new attributes, config keys, metrics and modules. Defaults do not change,
  so an application behaves the same after an upgrade until it opts in ([compatibility](reference/compatibility.md)).
- **The hot path stays as it is when a feature is off.** No allocation on success, no lock, no clock read that the
  feature does not need. An item that touches a policy brings JMH numbers before and after, with one and four threads,
  and passes the allocation gate.
- **Measured, not promised.** No item claims a cost or a speed until it is measured
  ([benchmarks](benchmarks.md)).
- **Documented and tested like the rest:** every language, snippets that compile and run, a row in the
  [configuration reference](reference/configuration.md) for each new attribute.

## Summary :id=summary

| Resilience4j | resilience4cata today | Decision |
|---|---|---|
| Feign decorators (`resilience4j-feign`) | `Resilient.of` wraps the Feign client | Covered ([Feign](guides/http-calls.md#feign)) |
| `TimeLimiter` for any future | `Pipeline` with `timeout(...)` and `executeAsync` | Covered ([Pipeline](guides/pipeline.md)) |
| A breaker's `initialState` | `enabled = false`, or the handle's `forceOpen()` / `disable()` at startup | Covered ([handle](policies/circuit-breaker.md#handle)) |
| Spring Boot 3 | `resilience4cata-spring-boot3` (1.3.0) | Covered ([Spring Boot 3](guides/spring.md#spring-boot-3)) |
| Success and latency metrics for every call | Not counted | [Phase 1](#phase-1): opt-in |
| Context propagators (`ContextPropagator`) | `ContextPropagator` on the registry (1.4.0) | Covered ([async methods](guides/async.md#context)) |
| Retrofit and Vert.x decorators | `Resilient.of` wraps the client | Covered ([Retrofit](guides/http-calls.md#retrofit), [Vert.x](guides/http-calls.md#vertx)) |
| Automatic open → half-open | Half-open on the next call | [Phase 2](#phase-2): opt-in |
| `waitIntervalFunctionInOpenState` | A fixed `waitInOpen` | [Phase 2](#phase-2) |
| Event endpoints (`/actuator/circuitbreakerevents`, …) | Events only through listeners | [Phase 2](#phase-2): opt-in |
| Hedging of blocking calls | A compile error (`R4C-HDG-001`) | [On request](#on-request) |
| A hedge delay from measured latency | A fixed `delay` | [On request](#on-request) |
| RxJava 2 and 3 operators | Compile error for its types | [On request](#on-request) |
| CDI (Jakarta EE, Helidon, Open Liberty) | Quarkus only | [On request](#on-request) |
| Spring Cloud CircuitBreaker implementation | None | [On request](#on-request) |
| Fair bulkhead, `drainPermissionsOnResult`, `transitionOnResult` | None | [On request](#on-request) |
| Thread-pool bulkhead | Semaphore bulkhead on virtual threads | [Not planned](#not-planned) |
| Cache (`resilience4j-cache`) | None | [Not planned](#not-planned) |
| Changing configuration at runtime | Resolved once | [Not planned](#not-planned) |
| Kotlin coroutines and `Flow` | None | [Not planned](#not-planned) |
| AspectJ, Java before 21 | None | [Not planned](#not-planned) |

Not in Resilience4j:

| Feature | Decision |
|---|---|
| A manifest of every protected method, written at compile time | [Phase 2](#manifest) |
| Time budgets checked at compile time and at startup | [Phase 2](#time-budgets) |
| A deadline that flows into nested protected calls | [Phase 3](#deadlines) |

## Phase 1: what someone migrating misses first (1.4.0) :id=phase-1

### Call and latency metrics, opt-in :id=call-metrics

Resilience4j counts every call by outcome and times it; dashboards built on it need those series. resilience4cata
counts only what goes wrong, because a counter on every call is a write to shared memory on the hot path
([why](faq.md#success-metrics)).

- **What:** an opt-in per instance (a config key, and a Micrometer and OpenTelemetry switch) that counts calls by
  outcome (success, failure, rejected) and records their duration.
- **How:** off by default, it costs one branch on a `final` field. On, successes go to a striped counter per instance,
  and the clock is read once at the start and once at the end, only for instances that time calls.
- **Done when:** JMH with and without it, one and four threads, before and after; the allocation gate unchanged with
  it off; new lines in `contract/metrics.txt`; the FAQ and the migration page say how to turn it on.

### Context for asynchronous starts :id=context

**Done** in #204, #205 and #207, for 1.4.0: [async methods](guides/async.md#context).

Delayed async retries, hedges, rate-limiter waits and queued bulkhead calls start on a new virtual thread, without the
caller's `ThreadLocal`s or MDC ([async methods](guides/async.md)). Resilience4j has `ContextPropagator`s for its
thread-pool bulkhead and its hedge.

- **What:** a propagator registered on the registry builder: it captures a value on the caller's thread and restores it
  around the attempt on the new thread, and clears it afterwards.
- **How:** in `core`, with no dependency. Without a propagator nothing is captured, so the cost is one check. A
  `micrometer` bridge to Micrometer's context-propagation library would carry MDC, tracing and everything else that
  library knows, without a propagator per value.
- **Done when:** deterministic tests for every path that starts a virtual thread (retry, hedge, rate limiter, bulkhead),
  including a cancelled call, and a guide section with an MDC example.

### Retrofit and Vert.x :id=retrofit-vertx

**Done** in #208: [Retrofit](guides/http-calls.md#retrofit) and [Vert.x](guides/http-calls.md#vertx), each with a return type that does not work and why.

Both are interface clients or future types that the existing integration may already cover, as Feign was in #199.

- **Retrofit:** wrap a client whose methods return `CompletableFuture` with `Resilient.of`. A method that returns
  Retrofit's `Call` would be protected only while it builds the `Call`, so the guide has to say which return types work.
- **Vert.x:** a `Future` converts with `toCompletionStage()`; check the policies on it, and whether the event loop needs
  anything.
- **Done when:** tests in `examples` against a real HTTP server, and a section in the
  [HTTP calls guide](guides/http-calls.md) for each, or a written reason why one does not work.

## Phase 2: the breaker and the endpoints (1.5.0) :id=phase-2

### Automatic transition to half-open :id=auto-half-open

Today the first call after `waitInOpen` moves an open breaker to half-open, and a snapshot taken before that call says
`OPEN` ([behaviour](migrate/from-resilience4j.md#half-open)). Dashboards and health checks then show a breaker that is
open long after it could have recovered.

- **What:** an attribute, off by default, that moves the breaker to half-open when `waitInOpen` ends, with no call.
- **How:** one task on the library's existing timer for each transition to open, not one per call; the transition stays
  the same compare-and-set as today, so the timer and a call cannot both win.
- **Done when:** the race between the timer and a call is tested deterministically and with jcstress, and the open
  breaker that is collected leaves no timer task behind.

### Growing wait in the open state :id=open-backoff

Resilience4j can lengthen the open state each time the breaker opens again (`waitIntervalFunctionInOpenState`).

- **What:** `waitInOpenMultiplier` and `maxWaitInOpen`, like the retry's `multiplier` and `maxDelay`. The wait goes
  back to `waitInOpen` when the breaker closes.
- **Done when:** model tests over a sequence of openings, and the new attributes in the configuration reference.

### Event history endpoints :id=event-endpoints

Resilience4j's Actuator endpoints list recent events (`/actuator/circuitbreakerevents`, `retryevents`, …).

- **What:** an opt-in buffer of the last events of each instance, bounded, shown by the Spring Boot, Micronaut and
  Quarkus endpoints that already list instances.
- **How:** the buffer is a listener: events are created only when someone listens, so this one setting is the only
  thing that makes them allocate. Off by default.
- **Done when:** the endpoints' contract files have the new paths, and the guides say what it costs to turn it on.

## Beyond Resilience4j :id=beyond

The annotation processor sees every policy of a method, its order and its values before the code runs. Resilience4j
configures each policy apart, at run time, so it cannot add them up. These items use that.

### A manifest of the protected methods (phase 2, 1.5.0) :id=manifest

- **What:** the processor writes a JSON resource for each protected type: every method, its policies in their order,
  and the attribute values from the annotations.
- **Why:** a pull request that raises a retry from 3 attempts to 5 shows up in a reviewable file, without reading the
  generated code; tools and the endpoints can list the policies without running the application.
- **How:** written by the processor next to the generated classes, so it costs nothing at run time. Its format joins
  the [contract](reference/compatibility.md): fields are only added within 1.x.
- **Done when:** the processor's tests compare the manifest of each annotation combination, and a guide section shows
  it.

### Time budgets (phase 2, 1.5.0) :id=time-budgets

A retry of 4 attempts with a 2-second timeout and exponential backoff can take far longer than the caller waits, and
nothing says so until production. The policies' values are enough to compute the longest a call can take.

- **What:** the processor computes each method's worst case from its policies: the attempts, the longest backoff
  delays (capped by `maxDelay` and `maxDuration`), the hedges, the waits of the rate limiter and the bulkhead, and the
  timeout of each attempt. A method with no timeout has no bound, and that is what the check reports. An annotation
  (for example `@Budget("3s")`) on a method, or on its type, declares how long a call may take; a worst case above it
  is a compile error with its own `R4C-` code, which shows the sum term by term.
- **At startup:** external configuration can change the values, so the same sum is checked when the instance is
  created, with an `R4C-CFG` error.
- **How:** the arithmetic is shared by the processor and the runtime; nothing is added to a call. The manifest carries
  each method's worst case.
- **Done when:** the sum is tested against the policies' model tests (a `ManualClock` run never exceeds it), with a fuzz
  test over attribute combinations, a section in [errors](errors.md) for each new code, and the attribute in the
  configuration reference.

### Deadlines across calls (phase 3, 1.6.0) :id=deadlines

A protected method that calls another one gives it the whole of its own budget today.

- **What:** a call with a budget starts a deadline, and a protected call inside it gets only what is left: a retry
  does not start an attempt that cannot finish in time, and a timeout takes the smaller of its value and the time left.
- **How:** carried like the [context for asynchronous starts](#context), so asynchronous attempts keep it. It reads the
  clock on calls that have a deadline, so it must be measured on the hot path before and after, and costs nothing
  without one.
- **Done when:** deterministic tests of nested calls, sync and async, with a `ManualClock`, JMH numbers with and
  without a deadline, and a guide that shows how to pass a deadline that arrives in a request header.

## On request :id=on-request

Built when a user asks for one with a use case, since each adds API or a module to maintain for the whole 1.x line.

- **Hedging blocking calls.** Attempts 2 and later need a thread of their own and a way to stop waiting for the losers;
  today a synchronous method with `@Hedge` is [`R4C-HDG-001`](errors.md#r4c-hdg-001).
- **A hedge delay from measured latency**, such as a percentile of recent calls. It needs the timing from
  [call metrics](#call-metrics) first.
- **RxJava 3**, as a `resilience4cata-rxjava3` module built like `resilience4cata-reactor`. RxJava 2 is no longer
  maintained.
- **CDI**, as a portable extension for Jakarta EE runtimes. Quarkus is covered by its own build-time extension.
- **A Spring Cloud CircuitBreaker implementation**, so that code written against Spring Cloud's `CircuitBreakerFactory`
  (and Spring Cloud OpenFeign's circuit breaker switch) uses resilience4cata's breaker. Today that switch should stay off
  ([OpenFeign](guides/spring.md#openfeign)).
- **Small policy options:** a fair wait in the bulkhead for synchronous callers, `drainPermissionsOnResult` in the rate
  limiter, a result that moves the breaker to a state (`transitionOnResult`).

## Not planned :id=not-planned

- **Changing configuration at runtime.** Configuration is resolved once and kept in `final` fields on the hot path; a
  change means a restart ([design](design.md)).
- **Thread-pool bulkhead.** Its job is to bound the platform threads that blocking work takes. Here asynchronous work
  starts on virtual threads, and `@Bulkhead` on a method that returns a `CompletableFuture` bounds the calls and queues
  the rest ([async bulkhead](policies/bulkhead.md#async)). Work that must run on a pool of its own can still be
  submitted to that executor inside the protected method.
- **Cache.** Caching is a separate concern with mature libraries (Caffeine, JCache, the frameworks' caches); put the
  cache in front of the protected call.
- **Kotlin coroutines and `Flow`.** The annotation processor is a Java processor, which Kotlin sources reach only
  through kapt, and the build has no Kotlin by rule. Kotlin code can use wrapped interfaces and `Pipeline` for
  non-suspending calls.
- **AspectJ and Java before 21.** The library exists to do without weaving, and its asynchronous policies start virtual
  threads.
