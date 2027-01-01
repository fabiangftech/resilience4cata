# FAQ

Short answers to the questions people ask first, with links to the details.

## General :id=general

### What is resilience4cata? :id=what

An annotation-driven resilience library for plain Java 21+: retry, hedging, circuit breaker, rate limiter, adaptive concurrency limit, timeout, bulkhead and fallback. An annotation processor turns the annotations into ordinary Java source at compile time, so there are no proxies, no bytecode generation and no agents at runtime. See [How it works](start/how-it-works.md).

### Which Java versions are supported? :id=java

Java 21 or later, at compile time and at runtime. The library is compiled with `--release 21` and tested on Java 21 and 25.

### Does it work with Spring, Quarkus, Micronaut or Jakarta CDI? :id=frameworks

| Framework | Integration |
|---|---|
| Spring Boot 4.1+ | `resilience4cata-spring` (from 0.4.0): annotated classes are instantiated as their generated subclass, beans of annotated interfaces are wrapped, the registry is configured from `application.yml`, plus health, an actuator endpoint and metrics. No AOP. [Spring Boot guide](guides/spring.md) |
| Spring Boot 3.5+ | `resilience4cata-spring-boot3` (from 1.3.0): the Spring Boot 4 module's auto-configuration for Spring Boot 3. [Spring Boot 3](guides/spring.md#spring-boot-3) |
| Spring Boot 3 | not supported |
| Micronaut 5.2+ (Java 25) | `resilience4cata-micronaut` (from 0.5.0): beans of annotated interfaces marked `@ResilientBean` are wrapped, annotated classes compiled with `-Ar4c.inject=micronaut` are created as their generated subclass, the registry is configured from `application.yml`, plus health, a management endpoint and metrics. No AOP. [Micronaut guide](guides/micronaut.md) |
| Micronaut 4.10+ (Java 21) | `resilience4cata-micronaut4` (from 1.3.0): the Micronaut 5 module's integration for Micronaut 4. [Micronaut 4](guides/micronaut.md#micronaut-4) |
| Quarkus 3.40+ | `resilience4cata-quarkus` (from 0.5.0), a Quarkus extension: annotated classes become their generated subclass as the bean, beans of annotated interfaces and REST clients are injected through their wrapper, the registry is configured from `application.properties`, plus a readiness check, metrics and build-time checks (including a clash with SmallRye Fault Tolerance). No interceptors. [Quarkus guide](guides/quarkus.md), with [SmallRye Fault Tolerance vs resilience4cata](guides/quarkus.md#smallrye) |
| Jakarta CDI | none yet, and none needed: generated classes are plain Java, so create the object yourself (`Resilient.of(…)` or `new C$Resilient(registry, …)`) and register it as a bean the way your framework does it. The generated constructors of annotated classes copy `@Inject` and qualifiers, so a container can also instantiate `C$Resilient` directly |

There is no runtime proxy, no AOP and no annotation scanning at runtime in any case.

### Is it a fork of Resilience4j? :id=fork

No. It covers similar policies with a different design: code generated at compile time instead of decorators, one registry for all policies, configuration resolved once. Its benchmarks compare against Resilience4j 2.4.0. Some defaults differ and catch people out: a retry backs off exponentially with jitter from 200 ms, a rate limiter rejects at once, and an `Error` is not retried ([the defaults](migrate/from-resilience4j.md#config-mapping), [the differences](migrate/from-resilience4j.md#differences)). See [Migrate from Resilience4j](migrate/from-resilience4j.md).

### What does it depend on? :id=dependencies

`core` and `annotations` depend only on the JDK, plus [JSpecify](https://jspecify.dev/) annotations (`org.jspecify:jspecify`) for `core`. The processor is only on the processor path, and the annotations are `compileOnly`: nothing else ends up on your runtime class path.

## Using it :id=using

### Do I have to use the annotation processor? :id=processor

Yes, with annotations: the processor is mandatory and there is no reflection fallback. If it did not run, `Resilient.of` fails with [R4C-RT-003](errors.md#r4c-rt-003), whose message shows the dependency to add. In the framework integrations the same mistake is reported at startup instead: [R4C-SPR-006](errors.md#r4c-spr-006) in Spring Boot, [R4C-MN-007](errors.md#r4c-mn-007) for an annotated class in Micronaut, and [R4C-QK-008](errors.md#r4c-qk-008) in Quarkus, at build time. Without annotations, the [`Pipeline`](guides/pipeline.md) API needs no processor.

### Interface or annotated class? :id=style

Annotate an **interface** when you own it and the implementation may be anything (an HTTP client, a lambda, a test stub). Annotate a **class** when there is no interface, or when calls the class makes to itself must also go through the policies. See [Annotated classes](guides/annotated-classes.md).

### Can I change the order of the policies? :id=order

Yes, with `@PolicyOrder` on a method, a type or a bundle. By default it is Fallback → Retry → CircuitBreaker → RateLimiter → AdaptiveLimit → Timeout → Bulkhead → method, whatever the order of the annotations, so every attempt of a retry is recorded by the breaker and gets its own timeout, and an open breaker stops the retries. `@PolicyOrder({TIMEOUT, RETRY})`, for example, puts one timeout around the whole retry loop. The fallback is always outermost, and the order is fixed at compile time. See [Changing the order](policies/README.md#changing-the-order).

### Why is my method not retried when the implementation calls it? :id=self-invocation

In the interface style, the policies live in the generated wrapper; a call from the implementation to itself does not go through it. See [Troubleshooting](guides/troubleshooting.md#self-invocation).

### Does it support reactive types (`Mono`, `Flux`, `Single`)? :id=reactive

Reactor's `Mono` and `Flux`, yes, with `resilience4cata-reactor`: every policy applies once per subscription, with the subscriber's context, and is cancelled with the subscription; on a `Flux`, the retry and the fallback act before the first element only, and the timeout restarts on every element. See [Project Reactor](guides/reactor.md). Other reactive types (Mutiny's `Uni` and `Multi`, RxJava's types) are not supported yet: with resilience annotations they are a compile error, [R4C-ASY-002](errors.md#r4c-asy-002), because the policies would protect only building the pipeline, not the work. Convert to a `CompletionStage`, a `Mono` or a `Flux` in the implementation. See [Async methods](guides/async.md).

### Does it work with virtual threads? :id=virtual-threads

Yes. Call paths take no locks and use no `synchronized`, so they do not pin a virtual thread to its carrier. The library's own delayed callbacks (async retries, async timeouts) run on new virtual threads.

Synchronous policies are made for a thread per request: a timeout interrupts a blocked virtual thread and clears that interrupt before it throws (an interrupt the thread already had is kept), a bulkhead's or rate limiter's wait and a retry's pause park the virtual thread and free its carrier, and the timeout's bookkeeping for a thread goes away with the thread. The test suite runs thousands of virtual threads through every blocking policy while a JFR recording checks that none is pinned, and runs the frameworks' load tests with requests on virtual threads: Spring Boot with `spring.threads.virtual.enabled=true`, Micronaut's blocking executor (virtual threads on Java 21 and newer), and Quarkus endpoints with `@RunOnVirtualThread`.

### Can I change a configuration at runtime? :id=reload

No, by design. Annotations, named configs and external configuration are resolved once, when each instance is created. To retune in production, change the external configuration (for example `instances.<id>.*`) and restart. To force a breaker's state, use its handle: `registry.circuitBreaker(id).forceOpen()`, `disable()`, `reset()`, or the Spring Boot or Micronaut endpoint ([Spring Boot](guides/spring-observability.md#actuator), [Micronaut](guides/micronaut-observability.md#management)).

### How do I configure it from a file or environment variables? :id=external-config

Add `resilience4cata-config` and build the registry from `ResilienceConfig.load()`. Keys look like `defaults.retry.maxAttempts=5` or `R4C_DEFAULTS_RETRY_MAXATTEMPTS=5`. See [Configuration](guides/configuration.md) and the [key reference](reference/configuration.md).

### What is an instance id? :id=instance-id

Each annotated method gets its own policy instances, with the id `<type>#<method>(<parameter types>)`, for example `com.acme.CatalogClient#price(java.lang.String,int)`. A `name` attribute replaces it, and methods with the same `name` share one instance. Ids are used by handles, events, snapshots and `instances.<id>.*` keys.

## Operations :id=operations

### How do I get metrics? :id=metrics

With the [Micrometer module](guides/micrometer.md) (`resilience4cata-micrometer`): three lines of setup give you counters from events and gauges for every circuit breaker, bulkhead and rate limiter. For another metrics library, build the same thing on [events and handles](guides/observability.md#diy).

### Does it count successful calls or measure latency? :id=success-metrics

Only for the instances you choose. Off by default, successful calls publish no event and update no counter, since a counter on every call would be a write to shared memory on the hot path. Set `recordCalls = true` on a circuit breaker, retry or timeout to count its calls by outcome, or `recordLatency = true` to also sum their duration, which reads the clock twice per call ([cost](benchmarks.md#call-metrics)). The Micrometer and OpenTelemetry modules export them as `r4c.<policy>.calls` and `r4c.<policy>.calls.duration` ([Micrometer](guides/micrometer.md#call-metrics)). A retry's attempts, by number and outcome, have a key of their own, `recordAttempts`, exported as `r4c.retry.attempts` ([attempts](guides/micrometer.md#attempt-metrics)).

### How do I test code that waits seconds between retries? :id=testing

With `resilience4cata-testkit`: a `ManualClock` makes sleeps, waits and timeouts follow a clock the test advances, so second-long delays take no real time. See [Testing](guides/testing.md).

### Why does my timeout not stop the call? :id=timeout

A sync timeout interrupts the caller's thread; code that ignores interrupts (classic blocking socket I/O, busy loops) runs until it returns. Set the client's own I/O timeouts as well. See [Troubleshooting](guides/troubleshooting.md#timeout-not-interrupting).

### How fast is it? :id=performance

On AWS Graviton3, a retry whose first attempt succeeds costs 1.3 ns and a circuit breaker 1.9 ns per call, with 0 bytes allocated, against 22.9 ns and 90.5 ns for Resilience4j 2.4.0 ([measured on the code of 1.4.0](benchmarks.md#release-1-4)). The breaker's 1.9 ns holds while its window has no failure; with one call in ten failing and four threads it is 239 against 881 ns in the same run ([realistic failure rates](benchmarks.md#failure-rates) has the method). Contended paths cost hundreds of nanoseconds in both libraries, and these are averages measured on ARM only. In an HTTP service whose protected call never leaves the process, resilience4cata's CPU per request stayed within run-to-run noise of the same service without resilience in all four frameworks, while Resilience4j cost 54 to 103 % more, and in Spring Boot sustained 30 000 requests per second against the load generator's limit of 46 000 for the others ([the cheap protected call](benchmarks.md#http-cheap-call)). Behind a 2 ms downstream, resilience4cata used 26 to 40 % less CPU per request than Resilience4j's Spring Boot integration; the likeliest cause, which the test did not isolate, is its `@TimeLimiter`, which runs each call on a future of its own. With Resilience4j's core API, the per-call gap stays within run-to-run noise ([HTTP load test](benchmarks.md#http-load-test)). See [Performance](performance.md).

## Project :id=project

### Is it production-ready? :id=production

Every policy has unit and end-to-end tests, the lock-free ones also concurrency tests (jcstress, on x86 and ARM), allocation is gated in CI, and a weekly two-hour soak test runs every policy under load, as does a weekly one-hour soak test of a Spring Boot, a Micronaut and a Quarkus application. The API is stable since 1.0.0: within 1.x, the API, the generated code and the configuration stay compatible, and the build checks it on every change. What exactly is kept is in [Compatibility](reference/compatibility.md), and what each release changes in the [Changelog](changelog.md).

### What is not supported yet? :id=not-supported

Caching and thread-pool bulkheads; the Vegas algorithm and waiting (`maxWait`) for adaptive limits; synchronous hedging (`@Hedge` works on async methods); Mutiny and RxJava types (Reactor's `Mono` and `Flux` are supported); `? super` async types; runtime reconfiguration; integration modules for frameworks other than Spring Boot, Micronaut and Quarkus. See [Design decisions](design.md) for what is planned and what is excluded by decision.

### What is on the roadmap? :id=roadmap

Planned, not promised; names and scope can change:

| Feature | Tier | Notes |
|---|---|---|
| Hedging (`@Hedge`) | done in 0.4.0 | async methods and `Pipeline.executeAsync` ([Hedge](policies/hedge.md)); synchronous hedging later. Resilience4j has `resilience4j-hedge` (async, programmatic only) |
| Adaptive concurrency limit (`@AdaptiveLimit`) | done in 0.6.0 | Gradient2 and AIMD, sync and async ([Adaptive limit](policies/adaptive-limit.md)); Vegas and waiting later. Resilience4j has none |
| OpenTelemetry tracing | later | metrics are in `resilience4cata-opentelemetry` since 0.3.0 ([guide](guides/opentelemetry.md)) |
| YAML files for plain Java | later | the `config` module reads properties files; Spring Boot, Micronaut and Quarkus already read their own YAML. A separate module, so `core` stays dependency-free |
| Configurable execution order (`@PolicyOrder`) | done in 0.10.0 | annotations, and a `Pipeline` with `order(...)` ([Changing the order](policies/README.md#changing-the-order)) |
| `locked` attribute (annotation values that external configuration cannot override) | done in 0.7.0 | `locked = true` on the annotation, `Pipeline.Builder.locked()` ([Locking an instance](guides/configuration.md#locking-an-instance)) |
| `@Cached`, Mutiny and RxJava, Kotlin coroutines, fault injection | later | |

Until fault injection exists, make failures happen in tests with a stub of the protected interface or class, and drive delays and timeouts with [testkit](guides/testing.md)'s `ManualClock`.

### Where do I report a bug? :id=bugs

On the [GitHub issue tracker](https://github.com/fabiangftech/resilience4cata/issues). Include the `R4C-…` code if there is one, the annotation, and the versions of Java and resilience4cata.
