# Design decisions

> **Status: on Maven Central and stable since 1.0.0** ([changelog](changelog.md)). The six MVP policies work end to end, sync and async, on interfaces and annotated classes, plus external configuration, classifiers, the programmatic API, events, snapshots and the testkit; see [implementation status](#implementation-status). New here? Start with the [quickstart](start/quickstart.md). This page also summarises the design decisions taken before the first code (phase 1).
>
> Versión en español: [es/design.md](../es/design.md)

resilience4cata is a resilience library for **plain Java 21+**: circuit breaker, retry, timeout, bulkhead, rate limiter and fallback, declared with **annotations** that work **without Spring, CDI or AspectJ**, and built to have **lower overhead than Resilience4j**.

## Why another resilience library

1. **Annotations without a framework.** Resilience4j's annotations only do something through Spring AOP, AspectJ or Micronaut. SmallRye Fault Tolerance's standalone mode is programmatic only. No mainstream library offers declarative resilience in plain Java ([01 §1.3, §4.2](research/01-landscape.md)).
2. **Measurable performance.** Resilience4j allocates on every call (272 B/op for a bare circuit breaker in its own JMH suite), takes a lock in its default sliding window, and composes policies through shared lambdas that the JIT cannot inline ([01 §1.7](research/01-landscape.md), [03 §0](research/03-performance-internals.md)). Polly v8 (.NET) shows that near-zero allocation is reachable.
3. **Multiple configurations as a first-class feature**: named configs with inheritance, profiles, user-defined composed annotations such as `@ExternalCall`, and external overrides without recompiling ([04 §6](research/04-api-and-configuration.md)).

## Decisions taken in phase 1

| Topic | Decision | Details |
|---|---|---|
| Java baseline | Java 21+, tested on 21 and 25 | [architecture](architecture.md#build-and-tooling) |
| Build | Gradle with a minimal Groovy DSL; convention plugins written in Java; version catalog. No Kotlin in the project | [architecture](architecture.md#build-and-tooling) |
| Annotation mechanism | **Compile-time annotation processor (APT)** that generates plain Java source. No runtime proxies, bytecode generation or agents in `core` | [architecture](architecture.md#annotation-mechanism) |
| Frameworks | Plain Java only for now | — |
| Modules | Single-word names: `annotations`, `core`, `processor`, `config`, `testkit`, `micrometer`, `bom`, plus internal `benchmark`, `stress`, `examples` | [architecture](architecture.md#modules) |
| `core` dependencies | None besides JSpecify (see below) | [architecture](architecture.md#modules) |
| MVP policies | `@CircuitBreaker`, `@Retry`, `@Timeout`, `@Bulkhead`, `@RateLimiter`, `@Fallback` | [features](policies/README.md) |
| Performance contract | 0 B/op on success paths, no locks on hot paths, enforced by JMH in CI | [features](performance.md) |
| Docs | Plain Markdown in `docs/en` and `docs/es`, served by Docsify. English is the source of truth | [architecture](architecture.md#documentation) |
| `annotations` module | Separate from `core` | [architecture](architecture.md#modules) |
| Durations | Strings (`"250ms"`, `"2s"`, `"PT2S"`), validated by the processor | [features](policies/README.md) |
| Gradle conventions build | Included build named `conventions` (keeps the single-word rule) | [architecture](architecture.md#build-and-tooling) |
| Processor | **Mandatory.** No runtime proxy fallback. If the generated class is missing, `Resilient.of` fails at startup with a message saying how to add the processor. Code that cannot be annotated uses the programmatic API in `core` | [architecture](architecture.md#annotation-mechanism) |
| Annotation retention | `CLASS`: annotations are not loaded at runtime, so `annotations` can be a `compileOnly` dependency. Moving to `RUNTIME` later is a compatible change if a proxy fallback is ever added | [architecture](architecture.md#annotation-mechanism) |
| Interface vs implementation annotations | With `Resilient.of(interface, impl, registry)` only the interface's annotations count. In the subclass style (`Resilient.create(Impl.class, registry)`), which a class enters by declaring at least one annotation itself, the class's annotations **win**, attribute by attribute: interface < interface method < class < class method (a method overriding a superclass method wins over it). Methods overriding `Object`'s only take annotations written on them | [architecture](architecture.md#interface-vs-implementation-annotations) |
| Self-invocation | **Intercepted** in the subclass style: `this.other()` goes through the generated override, so its policies apply. Not possible in the interface-wrapper style, where calls inside the user's implementation never reach the wrapper; this is documented, and users who need it annotate a non-final class instead | [architecture](architecture.md#self-invocation) |
| Nullness annotations | JSpecify as a real (`api`) dependency of `core`: the only exception to "zero dependencies". It is an annotations-only jar of a few KB, and it gives IDEs, Kotlin and NullAway nullness information | [architecture](architecture.md#modules) |
| Hot reload | **None.** Configuration is immutable once the registry is built; changing it means restarting the application. This keeps every config value in `final` fields on the hot path | [features](guides/configuration.md) |
| Coordinates | Domain `resilience4cata.dev`: Maven groupId `dev.resilience4cata`, root package `dev.resilience4cata` | [architecture](architecture.md#modules) |

## API decisions for 1.0 :id=api-decisions

Taken when the API was reviewed before the freeze ([plan to 1.0](plan-1.0.md), phase 1). Each keeps today's API on purpose; changing it after 1.0 would need a new major version unless the change is additive.

| Topic | Decision | Why |
|---|---|---|
| `@Timeout` has no `name` | Kept | A timeout has no shared state worth sharing by name; its `value` is the duration. Adding `name` later is additive |
| List parameters of the builders (`retryOn(List<Class<? extends Throwable>>)`) | Kept | `List.of(A.class, B.class)` written in the call infers the right type; only a variable typed `List<Class<? extends Exception>>` is refused. Widening to `Collection<…>` was not worth a second shape for every list attribute |
| Argument order: `Resilient.of(type, delegate, registry)`, `Resilient.create(type, registry, args…)`, `Pipeline.builder(registry, id)` | Kept | `create` ends with the constructor's varargs, so the registry cannot come last; `of` and `create` both start with the type, and `Pipeline.builder` has no type to start with |
| Annotation enum `LimitAlgorithm` vs `AdaptiveLimitConfig.Algorithm` | Kept | Annotation enums are top-level types, where `Algorithm` alone would be vague; config enums are nested, where the config's name qualifies them. Renaming the config enum would also break code generated by 0.13.0, which names it |
| Snapshot shapes (retry, timeout and hedge snapshots embed `config`; bulkhead, rate limiter and adaptive limit copy a few fields; the circuit breaker's has neither) | Kept | Each snapshot carries what an operator reads next to the live counts; components may be added later (with the old constructor kept), so a missing field can still come |
| `CircuitBreakerSnapshot` rates are `-1` before the window has `minimumCalls` | Kept | Documented on the record, and the endpoints' JSON shows the same `-1`. A `hasRates()` accessor can be added later |
| `Pipeline.Builder.retry(String)` next to `retry(Consumer)` (and the same pairs for each policy) | Kept | `retry(null)` is ambiguous, but null is never a meaningful argument there; `retry(String, Consumer)` takes a nullable consumer |
| `LockedOverride.policy` is a `String` | Kept | It is the policy's configuration key (`retry`, `circuitBreaker`, …), the same text a user writes in properties |
| Two enums named `ExhaustedResult` (`Pipeline.ExhaustedResult`, and the annotation's, which also has `INHERIT`) | Kept | They live in different modules and are rarely imported together; the annotation needs `INHERIT`, the pipeline must not have it |
| Switch names of the three integrations: `resilience4cata.spring.*` and `resilience4cata.micronaut.*` but `quarkus.resilience4cata.*`; `wrap` and a top-level `exclude` in Spring, `beans.enabled` and `beans.exclude` in Quarkus, no on/off switch in Micronaut; the health check off with `management.health.resilience4cata.enabled` in Spring but with the extension's own `health.enabled` in Micronaut and Quarkus | Kept, deliberate | Each follows its framework: Quarkus extensions are configured under `quarkus.`, Spring Boot turns a health indicator off under `management.health.`, and Micronaut wraps only the beans marked `@ResilientBean`, so there is nothing to switch on or off. Uniform names would make each integration read like a stranger in its own framework. Renaming them would break configuration that the `contract/` files lock; aliases could be added later |

## Implementation status

| Piece | Status |
|---|---|
| `@Retry` | **Done end to end**: annotation, processor validation and generation, `RetryPolicy` runtime, registry with defaults and named configs, composed annotations, type-level and method-level merging |
| `@CircuitBreaker` | **Done end to end**: count- and time-based windows, lock-free state machine, half-open probes with `maxWaitInHalfOpen`, slow calls, `recordOn`/`ignoreOn`, shared instances by `name`, nested inside `@Retry`, and `forceOpen`/`disable`/`reset` through `registry.circuitBreaker(id)` |
| `@Timeout` | **Done end to end** (async: see *Async methods*). Synchronous methods: the call stays on the caller's thread and one shared watchdog thread interrupts it when it runs late (resolution: `timeout / 16`, 1–50 ms, never early); the interrupt is always cleared afterwards. Applied per attempt, inside the circuit breaker |
| `@Bulkhead` | **Done end to end**: semaphore-style limit with `maxConcurrent`; with `maxWait = "0"` a lock-free counter whose rejections only read, otherwise a non-fair semaphore with the same counter for free slots that parks waiting virtual threads without pinning; shared instances by `name`; innermost layer, so a slot is held only while the method runs and the wait for one counts toward `@Timeout`. Async methods with `maxWait > 0` wait without blocking: they are queued FIFO, handed a released slot directly (the call starts on a new virtual thread), and rejected after `maxWait`; sync and async callers share the slots, with approximate fairness between them |
| `@RateLimiter` | **Done end to end**: `permits` per `period` with GCRA (generic cell rate algorithm) on one `long`: a burst of up to `permits` after a quiet period, then one permit every `period / permits`; no background thread, and a rejection only reads. With `maxWait`, a call reserves the next permit and sleeps until it is due; an interrupted wait gives the permit back. Shared instances by `name`, inspection through `registry.rateLimiter(id)`. Layer inside the circuit breaker, so calls rejected by the breaker use no permit |
| `@Fallback` | **Done end to end** (async: see *Async methods*), as the outermost layer, so it also sees rejections (`CallNotPermittedException`, `BulkheadFullException`, `RateLimitExceededException`, `CallTimeoutException`). Two forms, both checked at compile time: a typed handler class (`FallbackHandler<T>`, `T` assignable to the return type, public no-argument constructor, one instance per method) that receives a `FallbackContext` with the failure, the number of attempts and the arguments; or sibling methods with the original parameters plus an optional exception parameter, the most specific exception type winning. With the interface wrapper, sibling methods must be `default`, abstract or `static` interface methods, because the generated class cannot call private ones. `applyOn`/`skipOn` filter the failures (`skipOn` wins). With `@Retry`, the fallback runs where the retry loop gives up, so it knows the attempts without allocating anything on the success path. A checked exception thrown by a handler is rethrown if the method declares it, otherwise wrapped in `UndeclaredThrowableException`. Generic methods are supported: sibling methods declare the same type parameters (by position, same bounds) and are called with explicit type arguments; a handler class works only when the result type does not depend on the method's type parameters |
| `@Hedge` | **Done (async only)** in 0.4.0: the same call is started again after `delay` without a result, or at once after a failure in `hedgeOn`; the first success wins and the other attempts are cancelled through every inner policy (a breaker records nothing, a bulkhead frees the slot). One `int` of progress per call, changed by compare-and-set, decides the outcome exactly once; delays on the lock-free async timer (or exact on a `ManualClock`); a hedge budget (on by default) caps the extra load. Exclusive with `@Retry` on one method; synchronous methods are a compile error for now ([features](policies/hedge.md)) |
| `@AdaptiveLimit` | **Done** in 0.6.0, sync and async: a bulkhead whose limit moves by itself, between `minLimit` and `maxLimit`, from the latency of the calls (Netflix concurrency-limits: `GRADIENT2`, the default, or `AIMD`), recomputed once per window by the thread that completes a call after the window ends; drops (`dropOn`: timeouts, full bulkheads by default) back AIMD off; fail-fast only, no Vegas yet ([page](policies/adaptive-limit.md)) |
| Async methods | **Done** for every policy: a method that returns `CompletionStage<T>` or `CompletableFuture<T>` gets the async pipeline, decided from the return type (no extra annotation). An exception thrown before the delegate returns a stage, or a `null` stage, counts as a failed call. Retries are scheduled, never slept: the first attempt runs on the caller's thread, later ones on new virtual threads. The timeout fails the future with `CallTimeoutException` and cancels the late stage (`Future.cancel`); it runs on a lock-free timer (striped inboxes, one lane per duration, cancel by a state CAS) that never fires early and fires at most about two ticks late (tick = shortest async timeout / 16, 1–50 ms), and a stage that is already complete skips the timer. The bulkhead holds its slot until the stage completes. The rate limiter's `maxWait` reserves the permit and starts the call when it is due, without blocking. Fallbacks may return `T` or a stage of `T`. One daemon timer thread for the library; everything it fires runs on a virtual thread. Wildcard stages (`CompletionStage<? extends X>`, `CompletableFuture<?>`) are supported: the policies, fallbacks and classifiers work with the upper bound `X`, and fallbacks may also return a `CompletionStage<? extends X>`. Limits: no `? super X` or custom stage types. Cancelling the returned future cancels the delegate's stage and every layer lets go: the bulkhead frees its slot, the breaker records nothing, no timeout or backoff is left pending, no further attempt starts and no fallback runs (`AsyncCancellationEndToEndTest`, also through `Pipeline.executeAsync`) |
| `classifier` on `@Retry` / `@CircuitBreaker` | **Done**, sync and async: one `Classifier<T>` decides for results and exceptions (`SUCCESS`, `FAILURE`, `IGNORE`), checked at compile time, one instance per method. It replaces `retryOn`/`recordOn` (combining them is a compile error); `abortOn`/`ignoreOn` still win. A `FAILURE` result is retried and, when attempts run out, returned as is (no `@Fallback`), or thrown as a `ResultRejectedException` that goes to `@Fallback` with `onExhaustedResult = THROW`. A classifier that throws (the retry's or the breaker's) ends the call at once, with a `GaveUp` event (`CLASSIFIER_FAILED`). Methods without a classifier generate the same code as before ([features](guides/classifiers.md)) |
| Programmatic API (`Pipeline`) | **Done**: an immutable pipeline built from a `ResilienceRegistry` for code that cannot be annotated; same policies, order and semantics as generated code, sync and async, with fallback and classifiers, `run(...)` for calls with no result, asynchronous fallbacks that return a stage, and `onExhaustedResult`; allocation-free on the sync success path ([features](guides/pipeline.md)) |
| Events and snapshots | **Done**: typed sealed events (breaker transitions and rejections, retries, timeouts, bulkhead and rate limiter rejections, fallbacks), registered on the registry builder, no cost when nobody listens; `registry.snapshot()` and `snapshot()` on the handles return read-only records ([features](guides/observability.md)) |
| Test support (`testkit`) | **Done**: `ManualClock` drives retries, breakers, rate limiters, sync and async timeouts, sync and async bulkhead waits and async delays through `Builder.ticker(...)`; seeded jitter with `Builder.random(...)` ([features](guides/testing.md)) |
| Annotated classes (subclass style) | **Done end to end**, sync and async: a non-final class that declares a resilience annotation gets a generated `<Class>$Resilient extends <Class>`, created with `Resilient.create(Type.class, registry, constructorArgs...)` or `new Type$Resilient(registry, ...)`. Only methods with policies are overridden, each ending with `super.method(...)`, so self-invocation (`this.other()`) is intercepted. Annotations of implemented interfaces and superclasses are merged, attribute by attribute: interface < interface method < class < class method. Final, sealed, abstract, inner and private classes, records, enums, and final methods annotated at method level are compile errors. A class that only implements an annotated interface is not processed: it gets the interface's policies through `Resilient.of` ([features](guides/annotated-classes.md)) |
| External configuration (`config` module) | **Done (MVP)**: properties files, classpath resources, environment variables (`R4C_…`) and system properties (`r4c.…`); defaults, named configs, `extends`, profiles, per-instance overrides (`instances.<id>.*`, which beat annotation values); a named config defined both in code and externally takes the external values attribute by attribute; strict validation that reports every problem at once with its source and a "did you mean" ([features](guides/configuration.md)), and `verifyInstances(registry)` for override ids that match no instance.; `locked = true` on an annotation keeps its values from per-instance overrides ([locking](guides/configuration.md#locking-an-instance)). Not yet: YAML |
| Gradle incremental-processing registration | **Done**: the processor is registered as isolating (`META-INF/gradle/incremental.annotation.processors`); each generated class has the wrapped interface as its only originating element, so editing an unrelated file recompiles only that file, and editing a bundle, handler or superinterface reprocesses only the interfaces that use it |
| JMH benchmarks | Retry (one and four services), circuit breaker (count and time windows), timeout, bulkhead and rate limiter (1 and 4 threads), async methods, classifiers and the programmatic `Pipeline`, vs Resilience4j; full base-vs-new runs in parallel on AWS with `infra/bench.sh` ([benchmarks](benchmarks.md)) |
| jcstress (`stress` module) | **Done**: 21 jcstress tests of the lock-free policies (bulkhead counter, rate limiter burst and give-back, circuit breaker transitions and quiet state, timeout/watchdog stamp protocol, breaker transition events published exactly once), mutation-checked (17 of 18 mutants caught; a release-only CAS in the timeout's end-of-call is guarded by a test but not reproduced on this Mac). Run with `./gradlew :stress:jcstress -Pjcstress="-m quick"`; `./gradlew build` only compiles them |
| Error codes | **Done**: every processor diagnostic (`R4C-APT/ATR/CMP/ASY/CLS/FB/SUB`), runtime wrapping and pipeline error (`R4C-RT`), registry and policy-configuration error (`R4C-REG`: invalid values, unknown or duplicate named configs, conflicting shared instances, unknown instance ids, with "Did you mean …?") and config problem (`R4C-CFG`) has a stable code and a section in the [error reference](errors.md), with a wrong example and the fix; the build compiles the processor examples |
| Publishing | Maven Central setup ready (`r4c.publish`, `bom`, `centralBundle`); 0.1.0 to 0.13.0 released (`release.yml`) — see [Releasing](releasing.md) |
| User guide | **Done**: [getting started](start/quickstart.md), every snippet compiled and run by `examples/.../GuideTest.java`; root `README.md` for GitHub |
| CI (GitHub Actions) | **Done**, on GitHub: `build` on JDK 21 and 25 on every push and PR (`./gradlew build -PtestJdk=N`), `alloc-gate` on every PR (`./gradlew :benchmark:allocationCheck`: 40 benchmarks against their B/op budgets in `benchmark/allocation-budgets.properties`), `stress` (jcstress quick, on x86 and ARM) after every push to main and nightly, `stress-default` (jcstress default mode on x86 and ARM) weekly, `stress-mutants` (by hand: weakens one guard at a time and checks that jcstress catches it, on x86 and ARM), `fuzz` (the model tests and the processor's fuzz test with new seeds) nightly, `soak` (every policy under load for 2 hours, and a Spring Boot, a Micronaut and a Quarkus application for an hour each, checking that nothing grows: [soak test](benchmarks.md#soak-test)) weekly, `mutation` (PIT mutation testing of `core`, `processor`, `config` and `reactor` against their unit tests, a report of the mutants no test detects) weekly, `canary` (the framework modules' checks on the newest release of each framework line before the project adopts it: [canary](verification.md#canary)) weekly, `sonar` (SonarCloud with coverage), `consumer` (the published artifacts installed and used by a Gradle and a Maven project, class path and module path, as a user would) on PRs that touch the build or the processor, `actionlint` on the workflow files; `release` (manual, on a `v<version>` tag) runs the whole `build` first; Dependabot for the version catalog and the actions, which are pinned to commit SHAs |

## Context for asynchronous starts (1.4.0) :id=context

Status: **approved** by the owner on 2026-12-04, with the three choices as proposed: this API, these failure rules,
and the Micrometer bridge in `resilience4cata-micrometer`. The core has it since step 2 ([steps](#context-steps)); the
API below is public and stays for the whole 1.x line ([roadmap](roadmap.md#context)).

### The problem :id=context-problem

An asynchronous call can continue on a thread the caller never sees. These are the places where the library starts
work later, each on a new virtual thread (`Threads.startVirtual`):

| Where | Started by | Captured today |
|---|---|---|
| A retry's next attempt (`RetryPolicy.AsyncAttempts`) | the shared delay timer (`AsyncSupport.later`) | the context class loader, in `later` |
| A hedge's next attempt (`HedgePolicy`), after its delay or at once after a failure | the async timer, or `later(0, …)` | the context class loader |
| A rate limiter's delayed start (`RateLimiterPolicy.DelayedStart`) | `later(wait, …)` | the context class loader |
| A queued bulkhead call that gets its slot (`BulkheadPolicy`, `BulkheadWaiters`) | the call that frees the slot | the context class loader, when the waiter is created |
| An async timeout that fires (`TimeoutTimer`) | the timeout timer | the context class loader, when the entry is pushed |

The new thread inherits no thread-local values, by design ([async methods](guides/async.md)): the thread that starts
it belongs to another call. So MDC, tracing spans, security and locale thread-locals are missing from the attempt,
from the policies' callbacks, from the fallback, and from the caller's dependent stages that complete on that thread.
Logs and traces of one request lose their context without an error.

Reading the code for this design found a related bug. The context class loader is meant to be the caller's, as
[async methods](guides/async.md) says. But a retry and a hedge after a failure capture it in `later`, which runs in
the callback of the failed attempt's stage. When the stage completes on another thread (an HTTP client's), the class
loader is that thread's. The design below fixes both with one capture.

### The design :id=context-design

**Capture on the caller's thread, when the call starts. Restore around the work on the new thread. Undo afterwards.**

```java
package dev.resilience4cata;

/** Carries a thread's context into the work the library starts on another thread for an asynchronous call. */
@FunctionalInterface
public interface ContextPropagator {

    /** On the caller's thread, when an asynchronous call starts. Must not hold anything that needs releasing. */
    Snapshot capture();

    @FunctionalInterface
    interface Snapshot {
        /** On the thread that runs the work, before it; the scope is closed after the work, on the same thread. */
        Scope restore();
    }

    @FunctionalInterface
    interface Scope extends AutoCloseable {
        @Override
        void close();
    }
}
```

Registered on the registry, in the order given:

```java
ResilienceRegistry registry = ResilienceRegistry.builder()
        .contextPropagator(mdc)
        .contextPropagator(tracing)
        .build();
```

- **Where it lives:** `PolicyEnvironment` holds the registry's propagators, composed into one at build time, or
  `null` with none. Policies copy it into a `final` field, as they do with the clock.
- **When it captures:** at the start of every asynchronous call of a policy that may start work later (retry, hedge,
  rate limiter with `maxWait`, bulkhead with `maxWait`, async timeout), on the caller's thread, into the call's state
  object that already exists (`AsyncAttempts`, the hedge's call, `DelayedStart`, the bulkhead's waiter, the timer
  entry). The snapshot replaces the class loader field there: the class loader becomes part of the snapshot, captured
  at the same moment, which fixes the bug above.
- **Where it restores:** in `Threads.startVirtual`, around the task: `try (Scope s = snapshot.restore()) { task.run(); }`.
  With a `ManualClock`, tasks run on the thread that advances the clock, so `close()` matters there: it puts back what
  that thread had.
- **Nested policies:** an inner policy's asynchronous start runs inside the restored context of the outer one, so it
  captures the same values again. Each layer captures once per call; one capture at the outermost layer would need
  new generated code, and code generated by older processors must keep working on this core.
- **Synchronous calls:** nothing. Their retries sleep and their timeouts run on the caller's thread.
- **Reactor:** unchanged. `Mono` and `Flux` methods already pass Reactor's context to every attempt, and Reactor's
  own automatic context propagation covers thread-locals there.
- **Cancelled calls:** a snapshot that is never restored is dropped. That is why `capture()` must not hold resources.

### Failures in a propagator :id=context-failures

- `capture()` throws: on the caller's thread, when the policy starts the call and before it starts an attempt. In
  the outermost policy the exception reaches the caller as from any code it called; in an inner one, the policies
  outside it see a failed attempt, as for any exception the call throws.
- `restore()` throws: no attempt starts without its context. The call fails with that exception (the attempts not
  started yet never start), so no call waits forever. Work that only ends a call (an async timeout that fires, a
  bulkhead wait that expires) still ends it, and the exception goes to the thread's uncaught exception handler.
- `close()` throws: the work has finished and its result is set, so the exception goes to the thread's uncaught
  exception handler.

### Cost :id=context-cost

- **Without a propagator:** one `null` check per asynchronous call, in each layer that may start work later. The
  state objects keep the size they have: the snapshot field replaces the class loader field.
- **With propagators:** what `capture()` costs, once per call and layer, also for the calls that finish without
  starting any work later (a retry whose first attempt succeeds). Capturing only when work is scheduled would read
  the wrong thread, as the class loader bug shows. MDC's `getCopyOfContextMap()` allocates a map per capture.
- **Measured before merging:** JMH with one and four threads, before and after, for the async benchmarks, and the
  allocation gate unchanged without a propagator.

### The integrations :id=context-integrations

- **Spring Boot, Micronaut, Quarkus:** every `ContextPropagator` bean is registered, ordered by the framework's own
  ordering (`@Order`/`Ordered` on Spring Boot, `@Order` on Micronaut, `@Priority` on Quarkus, highest first).
  Customizers run after them, so they can still add one.
- **Micrometer's context propagation:** `resilience4cata-micrometer` gets `MicrometerContextPropagator.create()`,
  backed by `io.micrometer:context-propagation`'s `ContextSnapshotFactory`. It carries every value that library knows
  (MDC through its SLF4J accessor, Micrometer's observations and tracing) with one propagator.
  `create(ContextSnapshotFactory)` takes another `ContextRegistry` or `clearMissing(true)`. The dependency stays
  optional (`compileOnly`, `requires static`), since Spring Boot and Micronaut applications usually have it already.
- **Registered on their own (1.4.0):** Micronaut declares a propagator of its `PropagatedContext`, which is in its
  core, on by default: a caller without a context captures a shared empty snapshot, and one with a context costs a
  few nanoseconds and no allocation. Spring Boot declares a `MicrometerContextPropagator` bean when
  `resilience4cata-micrometer` and `io.micrometer:context-propagation` are on the class path (`@ConditionalOnClass` by
  name, `@ConditionalOnMissingBean`), but only with `resilience4cata.spring.context-propagation.enabled=true`:
  `captureAll()` allocates 180 to 210 B on every asynchronous call, also those whose first attempt succeeds, which
  is the success path the hot-path rules protect ([benchmarks](benchmarks.md#context-defaults)). Micronaut's is left out with `micronaut.propagation=scoped-value`, where
  `PropagatedContext.propagate()` throws, so that those applications keep working without the context instead of
  failing every call. Quarkus registers an `OpenTelemetryContextPropagator` (from `resilience4cata-opentelemetry`) when
  `quarkus-opentelemetry` is present, on by default (`quarkus.resilience4cata.context-propagation.enabled`, build
  time): OpenTelemetry's context is its tracing, and on our virtual thread, which has no Vert.x context, Quarkus's
  context storage falls back to a thread-local. SmallRye Context Propagation has no capture and restore by scope
  outside its SPI, so nothing else is carried. Micronaut's tracing keeps OpenTelemetry's context as an element of
  `PropagatedContext`, so its propagator already carries the span.
- **The guide:** a section in [async methods](guides/async.md) with an MDC propagator written by hand, and the
  Micrometer one.

### Tests :id=context-tests

- First, a test that fails today: a retried async call whose stage completes on another thread, checking the class
  loader of the next attempt.
- Deterministic tests, with `ManualClock` and package-private seams, for every row of the table above: the value is
  restored for the attempt, the fallback and the dependent stages, and removed afterwards; a call cancelled before
  its work starts never restores; a failure in each of the three methods.
- Code generated by the last release, run on this core (`-Pr4c.generatedBy=baseline`), gets the propagation too,
  since it lives in the core.
- Mutation testing of the new paths (`:mutation:pitest`).

### Steps :id=context-steps

1. This design, approved (#202).
2. `core`: the API, the capture and restore, the class loader fix, tests and JMH numbers. Done.
3. The integrations' beans, and the Micrometer propagator. Done.
4. The guide, in every language. Done.

## Call and latency metrics (1.4.0) :id=call-metrics

Status: **approved** by the owner on 2026-12-04: the three policies and their outcomes, per-instance keys, a count
and a total duration per outcome, and successes of a synchronous retry counted only by code generated by the 1.4.0
processor ([roadmap](roadmap.md#call-metrics)). After the first measurements the owner chose two keys instead of one,
so that counting never pays for the clock ([cost](#call-metrics-cost)), and, before the exporters, a counter of the
duration instead of a timer ([how it is kept](#call-metrics-storage)). Done in #209 and #210.

### What is counted :id=call-metrics-outcomes

| Policy | Metric (Micrometer, OpenTelemetry), tag `outcome` | Outcomes |
|---|---|---|
| Circuit breaker | `r4c.circuitbreaker.calls` | `success`, `failure`, `ignored`: how the breaker classified the call |
| Retry | `r4c.retry.calls` | `success_without_retry`, `success_with_retry`, `failure_without_retry`, `failure_with_retry` |
| Timeout | `r4c.timeout.calls` | `success`, `failure`, `timeout` |

- **Rejections** stay in `r4c.calls.rejected`: a rejected call never ran, and has no duration.
- **The retry's duration** covers every attempt and the waits between them: what the caller waited. A result that the
  classifier rejected, and that no retry is left for, is a failure, as is a classifier that throws.
- **Cancelled calls** are not counted, as the breaker already does for its window.
- **A disabled timeout** counts nothing: it has no layer to time.
- **Call sites that share a timeout's id** each have their own timeout (unlike the other policies, whose instances
  they share), but count in the first one's counters, so that the handle and the exporters see every call; the first
  call site's keys decide.

### Turning it on :id=call-metrics-switch

- **Two keys per instance,** `false` by default, inherited through the defaults and the named configurations like
  every other key, and on the builders (`CircuitBreakerConfig.Builder.recordCalls(true)`):
  - `recordCalls` (`defaults.circuitBreaker.recordCalls`, `instances.<name>.retry.recordCalls`, …) counts the calls
    by outcome. It reads no clock.
  - `recordLatency` counts them too, and sums their duration by outcome. It reads the clock twice per call.
- **The exporters follow it:** Micrometer and OpenTelemetry export the instances that have it on, with no switch of
  their own. An instance that has it off exports nothing new.
- **In code:** `CircuitBreakerHandle.callStats()`, `RetryHandle.callStats()` and `TimeoutHandle.callStats()` return a
  `CallStats` (`outcomes()`, `count(outcome)`, `timed()`, `totalNanos(outcome)`), or `null` when both keys are
  off.

### How it is kept :id=call-metrics-storage

- **A `LongAdder` per outcome** for the count, and with `recordLatency` a second one for the total of nanoseconds, in
  a `CallCounters` object that exists only when a key is on. Striped counters keep threads that count at once from
  writing the same cache line.
- **Exported as two counters, no histogram:** the metrics modules read the adders when they collect.
  `r4c.<policy>.calls` counts the calls (a `FunctionCounter`, an OpenTelemetry observable counter) for every instance
  with either key, and with `recordLatency` `r4c.<policy>.calls.duration` sums their duration in seconds; the
  average is the rate of the one over the rate of the other. A `FunctionTimer` with `recordLatency` was the first
  plan, but it would have put the counts of instances with and without it in two Prometheus series
  (`r4c_retry_calls_total` and `r4c_retry_calls_seconds_count`), and OpenTelemetry cannot give one name two
  instrument types. Percentiles would need buckets, which can be added later without changing anything here.
- **The clock:** only with `recordLatency`, read once at the start and once at the end of a call, on the registry's
  clock (a `ManualClock` in tests). The breaker reads it at the start only when slow-call detection or
  `recordLatency` needs it. The timeout's async deadline objects keep the start only then, in a subclass, so that
  they do not grow when it is off.

### Generated code :id=call-metrics-generated

The breaker and the timeout see every call through methods that generated code already calls, so code generated by an
older processor gets the counts too. A synchronous retry that succeeds does not call the core: the loop returns. The
1.4.0 processor adds `RetryPolicy.onSuccess(attempts, start)` before the return, and passes the start to `pause` and
`onClassifierFailure`, so that an interrupted wait and a classifier failure are counted. This raises the generated-code
level to 3 (`Abi`, `ReactorAbi`). With code from an older processor, a synchronous retry counts its failures and no
successes: the documentation says to rebuild with the 1.4.0 processor. Asynchronous retries live in the core, and
count everything with any generated code.

### Cost :id=call-metrics-cost

- **Off:** one `null` check of a `final` field per call, in each of the three policies. No allocation, no clock read.
- **`recordCalls`:** one striped add per call and policy; no allocation once each adder has created its cells.
- **`recordLatency`:** two clock reads more, and a second striped add. The first measurement on a laptop showed the
  clock reads cost far more than the adds, and more so with four threads: hence the two keys. The numbers are in
  [benchmarks](benchmarks.md#call-metrics).
- **Measured before merging:** JMH with one and four threads, before and after, with the keys off and on
  (`CallStatsBenchmark`), and the allocation gate unchanged with them off.

### Steps :id=call-metrics-steps

1. This design; the keys, the counting in the core, the processor's `onSuccess`, tests and JMH numbers.
2. The Micrometer and OpenTelemetry exporters, `contract/metrics.txt`, and the documentation: the FAQ, the migration
   page and the metrics guides.

## Attempt metrics (1.4.0) :id=attempt-metrics

Status: **approved** by the owner on 2026-12-16 (R2-METRICS-2 in the [plan](plan-1.0.md)): the retry's attempts
counted by number and outcome, and timed, per instance, beside the call counts ([above](#call-metrics)). The hedge's
attempts are left for 1.5.

### What is counted :id=attempt-metrics-outcomes

| Metric (Micrometer, OpenTelemetry) | Type | Tags |
|---|---|---|
| `r4c.retry.attempts` | counter (`{attempt}`) | `name`, `attempt` = `1` \| `2` \| `3` \| `4+`, `outcome` = `success` \| `failure` \| `rejected` |
| `r4c.retry.attempts.duration` | counter, seconds | `name`, `attempt`, `outcome` |

- **One count per attempt that ran**, at its end: a call that succeeds on its third attempt counts attempt `1`
  `failure`, `2` `failure` and `3` `success`.
- **`rejected`** is an attempt that ended with a `CallRejectedException`: an inner circuit breaker, bulkhead, rate
  limiter or adaptive limit refused it, or a [deadline](guides/deadlines.md) had passed. It took no time in the
  protected method. Every other failure is `failure`, and so are a result the classifier rejected and a classifier
  that throws.
- **The `attempt` tag** goes up to `maxAttempts`, and attempts 4 and later share `4+`, so a retry has at most twelve
  series per metric whatever its `maxAttempts`.
- **An attempt's duration** is the attempt alone, without the wait before the next one. The call counts' duration
  ([above](#call-metrics-outcomes)) covers the attempts and the waits.
- **A disabled retry** counts its one attempt as attempt `1`.
- **A cancelled asynchronous attempt** is not counted, as cancelled calls are not.
- **A `Flux` method's attempt** spans its stream up to the first element, when the retry commits to it.

### Turning it on :id=attempt-metrics-switch

- **One key per retry,** `recordAttempts`, `false` by default: `defaults.retry.recordAttempts`,
  `instances.<name>.retry.recordAttempts`, a named configuration, or `RetryConfig.Builder.recordAttempts(true)`. There
  is no annotation attribute, as for `recordCalls`.
- **Alone it counts** and reads no clock. **With `recordLatency`** it also times each attempt; the last attempt shares
  the call's end-of-call clock read, and each attempt that is retried costs two more: its end, and the start of the
  next one, after the wait.
- **The keys are independent:** `recordLatency` turns on the call counts (as `recordCalls` does) but not the attempts,
  and `recordAttempts` turns on no call counts.
- **In code:** `RetryHandle.attemptStats()` returns an `AttemptStats` (`attempts()`, `outcomes()`,
  `count(attempt, outcome)`, `timed()`, `totalNanos(attempt, outcome)`), or `null` when the key is off.
- **The exporters follow it**, with no switch of their own: an instance with `recordAttempts` exports
  `r4c.retry.attempts`, with one series per attempt and outcome from the start; the `.duration` series only with
  `recordLatency` too.

### Why sums, not a histogram :id=attempt-metrics-sums

Polly reports each attempt's duration as a histogram (`resilience.polly.strategy.attempt.duration`, with the attempt
number and whether it was handled). Here, as for the call counts, a count and a total duration per series: the average
of an attempt is the rate of the one over the rate of the other, and the counts answer the question the plan asks
(does a third attempt ever start?) without buckets. A histogram per attempt and outcome would multiply the twelve
series by its buckets, and recording into it costs more than a striped add on every attempt. Buckets can be added
later, under a key of their own, without changing these metrics.

### Generated code :id=attempt-metrics-generated

A synchronous retry's loop is in the generated code, so it has to say when each attempt started: the 1.4.0 processor
keeps an `r4c$attemptStart` beside `r4c$start`, sets it from the value `pause(delay, attempts, start)` now returns,
and passes it to `onSuccess`, `onFailure`, `onFailedResult` and `onClassifierFailure` (three new overloads; the 1.4
methods that took no attempt start were changed in place, as no release has them). A start of `0` means "do not
record": the methods older generated code calls pass it, so a synchronous retry generated before 1.4.0 counts no
attempts, rather than its failures without its successes. The level of generated code stays 3 (`Abi`): this ships
in the same release as the call counts. Asynchronous retries, `Mono` and `Flux` methods (which go through
`executeAsync`) and `Pipeline` have their loops in the core and count attempts with any generated code.

### How it is kept and what it costs :id=attempt-metrics-cost

- **A `LongAdder` per attempt label and outcome** (and a second one for the nanoseconds with `recordLatency`), in an
  object that exists only with the key on. The call counters and the attempt counters sit behind one field, so a retry
  with every key off still pays a single `null` check per call.
- **Off:** nothing more than that check. The asynchronous retry's per-call state keeps its size: only with timed
  attempts does it use a subclass that holds the attempt's start.
- **On:** one striped add per attempt, and with `recordLatency` two clock reads per retried attempt. No allocation on
  a synchronous call ([measured](benchmarks.md#attempt-metrics)).

## Automatic half-open (1.4.0) :id=auto-half-open

Status: **approved** by the owner on 2026-12-05: a configuration key and a builder setter, with no annotation attribute
for now: one can be added later without breaking anything, while a published one could not be removed within 1.x
([roadmap](roadmap.md#auto-half-open)). Done in #213.

- **The key:** `autoHalfOpen`, `false` by default, per instance like every other key
  (`defaults.circuitBreaker.autoHalfOpen`, `instances.<name>.circuitBreaker.autoHalfOpen`), and
  `CircuitBreakerConfig.Builder.autoHalfOpen(true)`. It starts background work, which an application may want in
  production and not in its tests: a key, not a value fixed at compile time.
- **One task per opening, on the delay timer.** Every transition to open, from any state, schedules one task through
  `PolicyEnvironment.later`: the shared scheduled executor that already runs retry backoffs, or the registry's
  `Ticker`. A `TimeoutTimer` lane was the first plan, but its thread wakes every `duration / 16` (between 1 and 50 ms)
  for as long as the lane is reachable, that is for the breaker's whole life; openings are rare, and one exact task
  each costs nothing in between.
- **The same compare-and-set.** The task moves the open phase it was scheduled for with `transition(open, halfOpen)`,
  as a call does. Exactly one wins; a call that loses finds the half-open phase and probes. Phases are compared by
  identity, so a task whose opening is over (reset, forced open, disabled, or opened again) does nothing, and never
  shortens a later opening.
- **Probes start with the first call.** The task's half-open phase is *waiting*: the first call swaps it, by
  compare-and-set and with no event, for a started phase of the same generation, so that `maxWaitInHalfOpen` counts
  from the first probe. Counting from the task would open the breaker again, and reject the call, at the first call
  after a quiet period longer than `maxWaitInHalfOpen`.
- **Held weakly.** The task holds the breaker through a `WeakReference`, and the open phase, which does not refer to
  the breaker. A breaker dropped while open is collected; its task fires after `waitInOpen`, does nothing, and nothing
  stays queued.
- **Events.** `StateTransition(OPEN, HALF_OPEN)` is published on the task's thread: a new virtual thread with the class
  loader of the thread that opened the breaker, or the thread that advances a manual ticker. The opening is published
  before its task is scheduled, so a wait of zero cannot publish half-open first.
- **Cost:** nothing on the per-call path: `acquire` and `onSuccess` are unchanged, and the half-open path reads one more
  `final` field. With the key on, one task and three small objects per opening.
- **Tests:** the orders of the task and a call, replayed on a ticker that runs tasks when told to, with a seam for a
  call that read the open phase before the task moved it; the same races under jcstress
  (`CircuitBreakerAutoHalfOpenStress`); a breaker collected while open; and the real timer end to end. Every race test
  was mutation-checked.

## Growing wait in the open state (1.4.0) :id=open-backoff

Status: **approved** by the owner on 2026-12-05: annotation attributes and configuration keys, a multiplier of `1` and
no limit by default ([roadmap](roadmap.md#open-backoff)). Done in #214.

- **Two values,** like the retry's `multiplier` and `maxDelay`: `waitInOpenMultiplier` (finite, at least 1, `1` by
  default: the fixed wait of before) and `maxWaitInOpen` (`0` by default: no limit; otherwise not shorter than
  `waitInOpen`). Both are `@CircuitBreaker` attributes, configuration keys and builder setters, as `waitInOpen` is.
  The processor checks the multiplier ([R4C-ATR-004](errors.md#r4c-atr-004)); the builder checks both.
- **When the wait grows.** Opening from closed waits `waitInOpen`. Opening again from half-open, because the probes
  failed or took longer than `maxWaitInHalfOpen`, waits the previous wait times the multiplier, capped. Closing, and
  `reset()`, forget it. With no limit, a wait that would overflow stays at `Long.MAX_VALUE` nanoseconds.
- **No jitter.** Many instances that open together probe together, as today; jitter can be added later.
- **Where it is kept:** each open phase carries its own wait, and the half-open phase after it carries that wait on, so
  the state stays one immutable phase swapped by compare-and-set: no field more to keep consistent. `autoHalfOpen`
  schedules its task for the open phase's wait.
- **Cost:** nothing per call. An open breaker compares with its phase's wait instead of the breaker's, and opening
  from closed moved into a method of its own, so the per-call `record` got smaller.
- **Tests:** the model test now draws a multiplier and a limit, and its model gives every opening its documented wait
  (`wait grew`, `wait capped` and `wait back to waitInOpen` must come up); unit tests for the sequence, `reset`, a
  half-open that timed out, overflow and validation; the processor's attributes; jcstress on the breaker again; every
  test mutation-checked against the places that carry the wait.

## Manifest of the protected methods (1.4.0) :id=manifest

Status: **approved** by the owner on 2026-12-06: off by default ([roadmap](roadmap.md#manifest)). Done in #216.

- **Off by default,** turned on with `-Ar4c.manifest=true`. A file nobody asked for is noise in the jar, and its main
  use, reviewing policy changes, needs the user to commit it anyway.
- **Written through the filer to the class output,** `META-INF/resilience4cata/manifest/<type>.json`, one per protected
  type with the type as its only originating element. The processor stays isolating, and Gradle's incremental
  compilation deletes the manifest of a removed type. A directory of the user's choice was considered: written outside
  the filer, Gradle neither tracks it nor restores it from its build cache, and in a Gradle daemon the compiler's
  working directory is not the project's. The [guide](guides/configuration.md#manifest) copies the manifests into the
  repository with Gradle's `Sync` or Maven's `copy-resources` instead.
- **What it holds:** the protected methods in declaration order, their policies outermost first, and only the
  attributes written in the annotations once merged, in the annotation's declaration order, one per line. Values as
  written (`"200ms"`), classes by their erased name, enum constants by name. Defaults are left out: a changed default
  would otherwise rewrite every manifest, and the diff would no longer show what someone changed. External
  configuration is not reflected; `locked` shows where it cannot change a value.
- **Contract:** `format` is `1` for all of 1.x, and `contract/manifest.txt` lists the paths, their JSON types and the
  values of `kind` (the processor's `ContractTest`).
- **Cost:** none at run time, since nothing reads it; the generated code is the same with or without the option.
- **Tests:** exact manifests for every policy, `@PolicyOrder`, merging of class, method and bundle attributes, a nested
  type, and the option missing, `false` or invalid ([R4C-APT-008](errors.md#r4c-apt-008)). The processor's fuzz test
  compiles with the option and checks that every manifest parses, names its generated class and lists only policies
  that class holds (mutation-checked). ECJ writes the same manifests as javac.

## Time budgets (1.4.0) :id=time-budgets

Status: **approved** by the owner on 2026-12-06, with the strict check at compile time ([roadmap](roadmap.md#time-budgets)).
Done in #218.

- **`@TimeBudget("3s")`** on a method, a type or a bundle, read like `@PolicyOrder`: the method's wins over the
  type's. On a type it applies to the protected methods only. It has no configuration key: it states a requirement,
  and the configured values are what it checks.
- **The worst case** is folded from the method outwards over `model.layers()`, so `@PolicyOrder` counts: the method is
  unbounded; a timeout bounds everything inside it; a bulkhead or a rate limiter adds its `maxWait`; a circuit breaker
  or an adaptive limit adds nothing; a retry adds `maxAttempts` attempts and the backoff delays between them before
  jitter, capped by `maxDuration` plus one attempt; a hedge adds `(maxAttempts - 1) × delay`. A disabled layer adds
  nothing. Sums that overflow have no bound.
- **One class does the arithmetic,** `dev.resilience4cata.generated.WorstCase` in core, and the retry waits the delays
  that same class computes. The processor depends on core for it (on the processor path only), so the two checks
  cannot disagree.
- **Compile time is strict:** the annotations' values, with the built-in defaults for the rest. A named config or
  external configuration may set other values, which the processor cannot see; a budget that only holds with them is
  not one the code states. Above the budget is [R4C-BUD-001](errors.md#r4c-bud-001), unbounded is
  [R4C-BUD-002](errors.md#r4c-bud-002), a `Flux` is [R4C-BUD-003](errors.md#r4c-bud-003): its timeout restarts on
  every element.
- **At creation,** the generated constructor calls `WorstCase.check` with the method's policies, after it has built
  them, and fails with [R4C-REG-010](errors.md#r4c-reg-010). It is in core rather than in the configuration module
  because the values may come from the registry builder too. Nothing is added to a call. Generated-code level 3, the
  level of 1.4.0, already covers the new call.
- **Not counted,** and said so: the fallback's own time, the timeout timer's lateness (at most about two ticks), and
  synchronous code that ignores the interrupt.
- **Manifest:** `worstCase` for every method (`null` when unbounded), `timeBudget` for a method with one. New fields,
  `format` stays `1`.
- **Tests:** the processor's errors and their messages, type, bundle, class and `@PolicyOrder` cases; the arithmetic
  layer by layer in core; generated code on a `ManualClock` over 400 random retries and timeouts, never longer than
  the worst case and equal to it when nothing shortens the waits (mutation-checked); the creation check; and the
  processor's fuzz test, which adds budgets to methods with a timeout, three invalid cases, and checks the manifest
  against the generated check (mutation-checked).

## Event history (1.4.0) :id=event-history

Resilience4j keeps a buffer of recent events per instance and serves it from Actuator endpoints, on by default.
resilience4cata publishes events only when someone listens ([what events cost](guides/observability.md#cost)), so a
history that is always on would make every rejection, retry and fallback allocate. `EventHistory` is therefore a
plain listener, and the integrations register it only when a buffer size is set.

- **Events are stored as published**, records and their failures, not as strings: converting on the call path would
  cost more than the store. `toMap` converts when someone reads, with one branch per record type and no reflection,
  so it works in a native image. The price is memory: a kept failure keeps its stack trace, said in every guide.
- **One ring per instance id**, created at its first event with `computeIfAbsent`, so a noisy instance does not push
  out a quiet one's events. A ring is an `AtomicReferenceArray` and a counter: a writer takes a slot with
  `getAndIncrement` and stores its event with a release write. No lock, no allocation beyond the event itself, and two
  writers never share a slot until the ring has wrapped around.
- **Reads are best effort.** A reader copies the slots and sorts them by `nanoTime`; an event written during the copy
  may be missing, and an overwritten slot may show a newer event. That is enough for a page that shows what happened
  recently, and it never blocks a call. jcstress checks the first events of a ring, an overwrite and a read during a
  write (`EventHistoryStress`).
- **The integrations check that the registry calls the history.** An application may build its own registry, which
  the integration cannot add a listener to: the endpoint (and Quarkus at startup) logs a warning when the registry
  in use does not call it, through `ResilienceRegistry.hasListener`, `@Internal`.
- **No time of day is stored.** Events carry the registry clock's `nanoTime`; the time is computed when read, so a
  manual clock moves it in tests.
- **A separate endpoint, `resilience4cataevents`,** not a new path of `resilience4cata`: it exists only with a
  history, and its JSON has its own contract (`contract/event-json.txt`). Quarkus has no HTTP endpoint for the
  snapshot either, so its events are a Dev UI page.

## Deadlines (1.4.0) :id=deadlines

Status: **approved** by the owner on 2026-12-14 ([roadmap](roadmap.md#deadlines)), in two pull requests: the
`Deadline` API (#293), then a deadline declared on the method, `@Timeout(total = ...)` (R2-POLICY-1, #294).

- **`Deadline` in core**, a point in time on its own clock: `after(Duration)` on `System.nanoTime()`,
  `after(Duration, Ticker)` for a `ManualClock`. It is opened with a callback, `run(Runnable)` or `call(Task)` (whose
  exception type is a parameter, so a filter's `IOException` passes through), never with an `AutoCloseable` that a
  virtual thread could leave open. That is the shape of `ScopedValue.where(...).run(...)`, preview in Java 21, so a
  later major can move to it without changing the API. Nested, the deadline that passes first applies; deadlines on
  different clocks are compared by the time each has left.
- **Carried in a thread-local** (`dev.resilience4cata.internal.Deadlines`, not exported), and for asynchronous calls
  in the context the policies already capture on the caller's thread ([`CallContext`](#context-design)), restored
  around the work on the new thread and put back afterwards (a manual clock runs that work on the thread that
  advances it). It needs no `ContextPropagator`. A context with neither propagator nor deadline stays the class loader
  alone, so a call allocates nothing more.
- **Costs nothing until it is used.** The policies call `Deadlines.current()`, which reads a static field and returns
  `null` without touching the thread-local while no thread has ever installed a deadline. The field is plain: a
  thread that installs a deadline sets it first, in its own program order, and the policies read the thread-local of
  the thread they run on only, so no write of another thread needs to become visible and there is no race to test
  with jcstress. It is never cleared. A registry switch was the alternative: nothing to pay without it, but a deadline
  opened while it is off would be ignored without a word.
- **Who honors it:** the timeout (the smaller of its value and the time left; with no time left,
  `DeadlineExceededException` before anything is pushed or called), the retry (no attempt when the delay would use up
  the time left: `Reason.DEADLINE`, the last failure rethrown), the hedge (no hedge once it has passed:
  `SkipReason.DEADLINE`), the rate limiter and the bulkhead (`maxWait` capped by the time left, asked only when a call
  would wait). An asynchronous retry or hedge decides with the deadline of the call's captured context, never with
  the thread-local of the thread that completed an attempt.
- **No change to generated code, no new level.** Everything is in core methods that generated code of level 1 to 3
  already calls. The retry does not refuse a call at its start: generated code calls `start()` outside the `try` whose
  `catch` runs a fused fallback, so a rejection there would skip the fallback. The timeout inside it rejects instead,
  and the retry then gives up for the deadline.
- **`DeadlineExceededException`** joins the sealed `CallRejectedException`, preallocated per timeout and stackless,
  and the breaker never records it, like the rejections of local limits. A timeout that the deadline cut stays a
  `CallTimeoutException`, with `cutByDeadline()` and the time it had as `timeout()`: the policies around it treat it
  as any timeout, which the guide says.
- **The fallback runs with the caller's deadline**, so a protected call it makes after the deadline fails at once:
  the caller is waiting for that time too. Said in the guide.
- **`@Timeout(total = ...)`** opens a deadline of `total` around each call, in generated code and in `Pipeline`:
  inside the fallback and outside every other layer, `TimeoutPolicy.openTotal()` and `closeTotal(...)` in a
  `finally` (`executeTotalAsync` for a stage). The fallback is no longer fused into the retry for such a method, so a
  call whose caller's deadline has passed is rejected there and still reaches the fallback, which the first pull
  request could not do with a fused fallback. The fallback runs with the caller's deadline: the deadline it opened
  records the one outside it, which the synchronous `Pipeline` and the asynchronous fallback put back. With `total`
  written and `value` not, `value` is `total`. A method without `total` is generated exactly as before. `total` is a
  configuration key too, read by the policy: it changes the value of a declared total; where generated code does not
  open one, the registry fails the instance at creation with [R4C-REG-011](errors.md#r4c-reg-011), named configs
  shared with such methods included, so nothing is checked per call (a `Pipeline` applies it as configured). The worst case of a time budget is capped by `total`. Not on `Mono` and `Flux`
  methods ([R4C-ASY-005](errors.md#r4c-asy-005)). The generated-code level stays 3: 1.4.0 is the first release
  with level 3, so every core that runs it has `openTotal`.
- **Not yet:** `Mono` and `Flux` (Reactor's context is the place), the streaming timeout of a `Flux`, and an event
  for a call rejected by its deadline (no `r4c.calls.rejected` kind for it yet).
- **Tests:** the guide's timelines on a `ManualClock` through generated code, synchronous and asynchronous; a
  retry on a new virtual thread that sees the caller's deadline; each policy on the production timers; the carried
  context with and without a propagator; the metrics contract lists the two new reasons.

## Open questions

None open. New questions are added here.

## Research documents

| # | Document | Topic |
|---|---|---|
| 01 | [Landscape](research/01-landscape.md) | Resilience4j in depth, competitors, opportunities |
| 02 | [Annotation mechanisms](research/02-annotation-mechanisms.md) | APT vs proxies vs ByteBuddy vs agents, with our own JMH run |
| 03 | [Performance internals](research/03-performance-internals.md) | Algorithms and lock-free design per policy, benchmark methodology |
| 04 | [API and configuration](research/04-api-and-configuration.md) | Feature tiers, annotations, configuration model |
| 05 | [Project architecture](research/05-project-architecture.md) | Modules, Gradle, JPMS, tooling, docs, versioning |

**About the evidence.** Each research document tags its claims: verified in source code or documentation, measured, or inferred. Document 04 was written from prior knowledge, without checking sources online. Its references, especially SmallRye annotation names and MicroProfile execution order, must be checked before they are relied on. Performance claims about resilience4cata are valid only when measured; the measurements are in [benchmarks](benchmarks.md).
