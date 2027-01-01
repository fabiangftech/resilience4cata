# Quarkus

Use resilience4cata in a Quarkus application: annotated beans are protected by the generated code, the registry
is configured from `application.properties`, and SmallRye Health and Micrometer see it.

The extension `resilience4cata-quarkus` (available from 0.5.0) is a regular Quarkus extension, with a runtime and
a deployment module. It adds nothing to the call path: there are no CDI interceptors. Its build steps make the
classes that the annotation processor generated the beans your application gets, so a call costs what it costs
without Quarkus, plus ArC's client proxy when the bean is normal-scoped.

**Requirements:** Quarkus 3.40 or newer, Quarkus 4 included (the extension is compiled against 3.40.1, the current
LTS line, and its tests run on 3.40.1 and on Quarkus 4.0) and Java 21.

## In this guide :id=pages

- [Annotated beans](quarkus-beans.md): annotated classes, interfaces, clients and reactive beans.
- [Every policy](quarkus-policies.md): each policy on a realistic bean, tuned from the configuration.
- [Configuration](quarkus-configuration.md): where the settings come from, customizers, listeners and switches.
- [Metrics and health](quarkus-observability.md): metrics, health and the Dev UI.
- [Tests and native images](quarkus-testing.md): testing protected beans, and native images.

## Install :id=install

Add the extension and, as for any use of the annotations, the annotation processor
([installation](../start/installation.md)). The extension brings `resilience4cata-core` and
`resilience4cata-config`; Quarkus finds its deployment module by itself.

<!-- tabs:start -->

#### **Gradle**

```groovy
dependencies {
    implementation enforcedPlatform("io.quarkus.platform:quarkus-bom:${quarkusPlatformVersion}")
    implementation platform('dev.resilience4cata:resilience4cata-bom:1.4.0')
    annotationProcessor platform('dev.resilience4cata:resilience4cata-bom:1.4.0')

    implementation 'dev.resilience4cata:resilience4cata-quarkus'
    compileOnly 'dev.resilience4cata:resilience4cata-annotations'
    annotationProcessor 'dev.resilience4cata:resilience4cata-processor'

    implementation 'dev.resilience4cata:resilience4cata-micrometer'   // optional: metrics, with quarkus-micrometer
    testImplementation 'dev.resilience4cata:resilience4cata-testkit'  // optional: ManualClock
}
```

#### **Gradle (Kotlin)**

```kotlin
dependencies {
    implementation(enforcedPlatform("io.quarkus.platform:quarkus-bom:${quarkusPlatformVersion}"))
    val r4cBom = platform("dev.resilience4cata:resilience4cata-bom:1.4.0")
    implementation(r4cBom)
    annotationProcessor(r4cBom)

    implementation("dev.resilience4cata:resilience4cata-quarkus")
    compileOnly("dev.resilience4cata:resilience4cata-annotations")
    annotationProcessor("dev.resilience4cata:resilience4cata-processor")

    implementation("dev.resilience4cata:resilience4cata-micrometer")   // optional: metrics, with quarkus-micrometer
    testImplementation("dev.resilience4cata:resilience4cata-testkit")  // optional: ManualClock
}
```

#### **Maven**

```xml
<!-- with resilience4cata-bom imported in <dependencyManagement>, next to the Quarkus BOM -->
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-quarkus</artifactId>
</dependency>
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-annotations</artifactId>
  <scope>provided</scope>
</dependency>

<!-- in the maven-compiler-plugin configuration -->
<annotationProcessorPaths>
  <path>
    <groupId>dev.resilience4cata</groupId>
    <artifactId>resilience4cata-processor</artifactId>
    <version>1.4.0</version>
  </path>
  <!-- annotationProcessorPaths replaces discovery: list the other processors you use too -->
</annotationProcessorPaths>
```

<!-- tabs:end -->

What each of metrics, health and the endpoint needs is in [What to add](quarkus-observability.md#dependencies).

> Without the annotation processor nothing is generated, so the build fails with
> [`R4C-QK-008`](../errors.md#r4c-qk-008) for every bean whose class or interface has resilience4cata annotations but
> no generated class, instead of running it unprotected. `quarkus.resilience4cata.allow-missing-processor=true` turns
> it off. With the extension's debug logging (`quarkus.log.category."dev.resilience4cata".level=DEBUG`) the build
> lists every bean it wires.

Generated classes are found in the application's index, like beans: a library jar with annotated classes needs a
Jandex index (or `quarkus.index-dependency`), as for its beans.

## SmallRye Fault Tolerance vs resilience4cata :id=smallrye

Quarkus ships its own fault tolerance, [SmallRye Fault Tolerance](https://quarkus.io/guides/smallrye-fault-tolerance)
(`quarkus-smallrye-fault-tolerance`, MicroProfile Fault Tolerance). Both work in the same application, but not on
the same method.

**Choose SmallRye Fault Tolerance** when you want the built-in, standard option: MicroProfile portability,
`@Asynchronous` and Mutiny return types, configuration that can be changed at run time, and nothing to add to the
build.

**Choose resilience4cata** when you want the same code to work outside CDI (plain Java, tests without a container,
Spring Boot), annotations and configuration checked at compile time and startup with coded errors, named configs,
bundles, per-instance overrides, classifiers and hedging, calls on `this` protected in annotated classes, or its
[overhead](../performance.md).

**Mechanism.** SmallRye Fault Tolerance is a CDI interceptor; resilience4cata is generated code that the extension
makes the bean. Neither protects a `new CardPayments()` that CDI did not create.

**Imports.** Both libraries name their annotations `@Retry`, `@CircuitBreaker`, `@Timeout`, `@Bulkhead` and
`@Fallback`, and IDEs import the first match. A method (or class) that carries annotations of both fails the build
with [`R4C-QK-001`](../errors.md#r4c-qk-001) when SmallRye Fault Tolerance is installed (a warning otherwise).
Prefer one library per module, or a [bundle](bundles.md) such as `@ExternalCall` so that the simple names do not
appear at all.

**Mapping.** The defaults differ too: check the [configuration reference](../reference/configuration.md).

| SmallRye / MicroProfile Fault Tolerance | resilience4cata |
|---|---|
| `@Retry(maxRetries = 3)` (retries after the first call) | `@Retry(maxAttempts = 4)` (attempts, the first included) |
| `@Retry(delay = 200, delayUnit = ChronoUnit.MILLIS)` | `@Retry(delay = "200ms", backoff = Backoff.FIXED)` (the default backoff is exponential) |
| `@Retry(jitter = 200)` (± a duration) | `@Retry(jitter = Jitter.FULL)` (`NONE`, `FULL` or `EQUAL`, a share of each delay) |
| `@Retry(maxDuration = 180000)` | `@Retry(maxDuration = "3m")` |
| `@Retry(retryOn = …, abortOn = …)` | `@Retry(retryOn = …, abortOn = …)` |
| `@ExponentialBackoff` | `@Retry(backoff = Backoff.EXPONENTIAL, multiplier = 2, maxDelay = "10s")` |
| `@CircuitBreaker(requestVolumeThreshold = 20, failureRatio = 0.5)` | `@CircuitBreaker(windowSize = 20, minimumCalls = 20, failureRateThreshold = 50)` (a percentage) |
| `@CircuitBreaker(delay = 5000)` | `@CircuitBreaker(waitInOpen = "5s")` |
| `@CircuitBreaker(successThreshold = 1)` | `@CircuitBreaker(halfOpenCalls = 1)` |
| `@CircuitBreaker(failOn = …, skipOn = …)` | `@CircuitBreaker(recordOn = …, ignoreOn = …)` |
| `@Timeout(value = 2, unit = ChronoUnit.SECONDS)` | `@Timeout("2s")` |
| `@Bulkhead(10)` | `@Bulkhead(maxConcurrent = 10)` |
| `@Bulkhead(value = 10, waitingTaskQueue = 10)` with `@Asynchronous` | `@Bulkhead(maxConcurrent = 10, maxWait = "…")` (waits for a time, sync or async) |
| `@RateLimit(value = 100, window = 1, windowUnit = ChronoUnit.SECONDS)` | `@RateLimiter(permits = 100, period = "1s")` |
| `@Fallback(fallbackMethod = "cached")` | `@Fallback(method = "cached")` |
| `@Fallback(MyHandler.class)` | `@Fallback(MyHandler.class)` (a `FallbackHandler`) |
| `@Asynchronous` with `CompletionStage` | a `CompletionStage`/`CompletableFuture` return type is enough |
| `quarkus.fault-tolerance."<id>".retry.max-retries=5` | `resilience4cata.instances.<id>.retry.maxAttempts=6` |
| `quarkus.fault-tolerance.global.retry.max-retries=5` | `resilience4cata.defaults.retry.maxAttempts=6` |

Changing a value at run time, which SmallRye allows, has no counterpart: resilience4cata resolves configuration once,
by design.

## Cost per call :id=cost

The bean is the generated subclass, or the generated wrapper of an annotated interface: no CDI interceptor runs on the
call.

> [!MEASURED]
> AWS `c7g.xlarge` (Graviton3), Quarkus 3.40.1, resilience4cata 0.13.0 against the fastest rival with equivalent
> settings, nanoseconds per call with 1 / 4 threads. The fastest rival is Resilience4j 2.4.0's decorators called by
> hand from a bean, with no interceptor, in every row but the sync timeout, where it is SmallRye Fault Tolerance
> (Resilience4j has none). resilience4cata allocates 0 B in every row. From
> [Framework beans and a full comparison (2026-11-01)](../benchmarks.md#frameworks).

| Call | resilience4cata | Fastest rival |
|---|---:|---:|
| Retry, first attempt succeeds | 1.1 / 1.1 | 22.9 / 51.5 |
| Circuit breaker | 1.5 / 1.5 | 101.6 / 897.6 |
| Bulkhead | 20.4 / 270.2 | 20.3 / 460.8 |
| Timeout, sync call | 24.2 / 23.2 | 1510.2 / 2246.9 |
| Retry, breaker, rate limiter and bulkhead | 62.0 / 329.3 | 217.2 / 1067.9 |

SmallRye Fault Tolerance's interceptors cost 0.3 to 1.9 µs and 0.6 to 2.2 KB per call. On one thread the bulkheads
tie: both take a slot with two atomic operations.

## Limits :id=limits

- Dev mode: whether a live reload reruns the annotation processor has not been checked yet. If a change to the
  annotations seems ignored, restart dev mode.
- Normal-scoped annotated classes need a constructor without parameters (or field injection); annotated classes
  cannot declare producers.
- Interface wrappers: calls on `this` inside the implementation are not protected; one annotated interface per bean;
  producer methods are not wrapped.
- With annotated classes, CDI interceptors such as `@Transactional` run outside the policies; a retried or hedged
  transactional method fails the build ([`R4C-QK-002`](../errors.md#r4c-qk-002)) unless allowed.
- No HTTP endpoint (only the dev-mode [Dev UI card](quarkus-observability.md#dev-ui)), no hot reload of the configuration, no per-call metrics.
