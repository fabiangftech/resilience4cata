# Micronaut

Use resilience4cata in a Micronaut 5 application: annotated beans are protected by the generated code, the
registry is configured from `application.yml`, and Micronaut's management module gets a health indicator, an
endpoint and metrics.

The module `resilience4cata-micronaut` (available from 0.5.0) adds nothing to the call path: there is no
`@Around` advice and no interceptor. A protected bean *is* the class that the annotation processor generated, so
a call costs what it costs without Micronaut.

**Requirements:** Micronaut 5.2 or newer (the module is compiled against Micronaut core 5.2.0, and its tests run both
on core 5.2.0 and on platform 5.2.2) and **Java 25**, which Micronaut 5 itself requires. This module is the one exception to
resilience4cata's Java 21 baseline: it is compiled with `--release 25`; every other module stays on Java 21.
For Micronaut 4 and Java 21, see [Micronaut 4](#micronaut-4).

## In this guide :id=pages

- [Annotated beans](micronaut-beans.md): annotated classes, interfaces, clients and reactive beans.
- [Every policy](micronaut-policies.md): each policy on a realistic bean, tuned from the configuration.
- [Configuration](micronaut-configuration.md): where the settings come from, customizers, listeners and switches.
- [Metrics and health](micronaut-observability.md): metrics, health and the management endpoint.
- [Tests and native images](micronaut-testing.md): testing protected beans, and native images.

## Install :id=install

Add the module and, as for any use of the annotations, the annotation processor
([installation](../start/installation.md)). The module brings `resilience4cata-core` and
`resilience4cata-config`. The compiler option `-Ar4c.inject=micronaut` makes the generated subclasses of
annotated classes Micronaut beans ([annotated classes](micronaut-beans.md#classes)); it is not needed if you only annotate
interfaces.

<!-- tabs:start -->

#### **Gradle**

```groovy
plugins {
    id 'io.micronaut.application' version '5.0.2' // adds micronaut-inject-java to the processor path
}

dependencies {
    implementation platform('dev.resilience4cata:resilience4cata-bom:1.3.0')
    annotationProcessor platform('dev.resilience4cata:resilience4cata-bom:1.3.0')

    implementation 'dev.resilience4cata:resilience4cata-micronaut'
    compileOnly 'dev.resilience4cata:resilience4cata-annotations'
    annotationProcessor 'dev.resilience4cata:resilience4cata-processor'

    implementation 'dev.resilience4cata:resilience4cata-micrometer'   // optional: metrics
    implementation 'io.micronaut:micronaut-management'                // optional: health and endpoint
    testImplementation 'dev.resilience4cata:resilience4cata-testkit'  // optional: ManualClock
}

tasks.withType(JavaCompile).configureEach {
    options.compilerArgs.add('-Ar4c.inject=micronaut') // annotated classes become Micronaut beans
}
```

#### **Gradle (Kotlin)**

```kotlin
plugins {
    id("io.micronaut.application") version "5.0.2" // adds micronaut-inject-java to the processor path
}

dependencies {
    val r4cBom = platform("dev.resilience4cata:resilience4cata-bom:1.3.0")
    implementation(r4cBom)
    annotationProcessor(r4cBom)

    implementation("dev.resilience4cata:resilience4cata-micronaut")
    compileOnly("dev.resilience4cata:resilience4cata-annotations")
    annotationProcessor("dev.resilience4cata:resilience4cata-processor")

    implementation("dev.resilience4cata:resilience4cata-micrometer")   // optional: metrics
    implementation("io.micronaut:micronaut-management")                // optional: health and endpoint
    testImplementation("dev.resilience4cata:resilience4cata-testkit")  // optional: ManualClock
}

tasks.withType<JavaCompile>().configureEach {
    options.compilerArgs.add("-Ar4c.inject=micronaut") // annotated classes become Micronaut beans
}
```

#### **Maven**

```xml
<!-- with micronaut-parent as the parent, and resilience4cata-bom imported in <dependencyManagement> -->
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-micronaut</artifactId>
</dependency>
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-annotations</artifactId>
  <scope>provided</scope>
</dependency>

<!-- in the maven-compiler-plugin configuration -->
<annotationProcessorPaths combine.children="append">
  <!-- micronaut-parent already lists micronaut-inject-java: append ours -->
  <path>
    <groupId>dev.resilience4cata</groupId>
    <artifactId>resilience4cata-processor</artifactId>
    <version>1.3.0</version>
  </path>
</annotationProcessorPaths>
<compilerArgs combine.children="append">
  <arg>-Ar4c.inject=micronaut</arg>
</compilerArgs>
```

<!-- tabs:end -->

What each of metrics, health and the endpoint needs is in [What to add](micronaut-observability.md#dependencies).

Without Micronaut's Gradle plugin, put `io.micronaut:micronaut-inject-java` on `annotationProcessor` yourself,
with the Micronaut platform BOM. **The order of the two processors does not matter**: Micronaut's never claims
annotations and ours claims only its own, so each sees everything (the module's build compiles the same sources
with both orders and compares the output). Lombok, if you use it, goes first, as Micronaut's own documentation
says ([with Lombok](annotated-classes.md#with-lombok)).

> Without the annotation processor nothing is generated, so creating a bean of an annotated class fails with
> [`R4C-MN-007`](../errors.md#r4c-mn-007), and a `@ResilientBean` with [`R4C-RT-003`](../errors.md#r4c-rt-003), instead
> of running them unprotected. The check reads class files (the annotations have `CLASS` retention), so it does not
> run in a native image. `resilience4cata.micronaut.allow-missing-processor=true` turns it off.

### Micronaut 4 :id=micronaut-4

For a Micronaut 4.10 application on Java 21, depend on `resilience4cata-micronaut4` (from 1.3.0) in place of
`resilience4cata-micronaut`; the BOM manages both. It is the same integration, built from the same sources for
Micronaut 4.10 and Java 21, so this guide applies: the same packages, properties, beans, error codes, health
indicator and endpoint. Put only one of the two modules on the class path.

```groovy
implementation 'dev.resilience4cata:resilience4cata-micronaut4'   // in place of resilience4cata-micronaut
```

Two differences, both from what Micronaut 4 lacks:

- Micronaut 4's compiler does not take the bean type that `@ResilientBean` sets, so write it next to it with
  `@Bean(typed = ...)`; without it the startup fails with [`R4C-MN-001`](../errors.md#r4c-mn-001), which says so.

<!-- not-compiled: Micronaut 4 only; resilience4cata-micronaut4's tests compile their fixtures this way -->
```java
@Singleton
@Bean(typed = Payments.class)        // Micronaut 4: next to @ResilientBean
@ResilientBean(Payments.class)
final class HttpPayments implements Payments { ... }
```

- When an annotated class and an annotated subclass of it are both beans, an unqualified lookup of the base class
  is ambiguous (Micronaut 5 resolves it to the base class's generated subclass). Mark the base class `@Primary`,
  which its generated subclass carries too, or inject it qualified.

It is tested on Micronaut platform 4.10.0, the oldest supported, and on the latest 4.10, with the Micronaut 5
module's own tests. The project's CI also builds a Micronaut 4 application as a native image and tests in it the
shared scenarios, `@ResilientBean` interfaces, configuration from YAML, and `Mono` and `Flux` methods.

## Cost per call :id=cost

A bean of an annotated class is its generated subclass, and an annotated interface is reached through its generated
wrapper: no interceptor runs on the call.

> [!MEASURED]
> AWS `c7g.xlarge` (Graviton3), JDK 25, Micronaut 5.2.2, resilience4cata 0.13.0 against resilience4j-micronaut
> 2.4.0's interceptors with equivalent settings, nanoseconds per call with 1 / 4 threads. resilience4cata allocates
> 0 B in every row. From [Framework beans and a full comparison (2026-11-01)](../benchmarks.md#frameworks).

| Call | resilience4cata | resilience4j-micronaut |
|---|---:|---:|
| Retry, first attempt succeeds | 1.1 / 1.0 | 104.8 / 100.4 |
| Circuit breaker | 1.5 / 1.5 | 304.5 / 1500.7 |
| Bulkhead | 20.7 / 279.9 | 490.2 / 2797.8 |
| Retry, breaker, rate limiter and bulkhead | 62.1 / 268.2 | 1117.9 / 3474.8 |

Micronaut's own `@Retryable` and `@CircuitBreaker`, measured in the same run, cost 1.0 to 1.8 µs and 2.3 to 3.6 KB per
call.

## Limits :id=limits

- Micronaut has its own `@Retryable`, `@CircuitBreaker` and `@Fallback` in `io.micronaut.retry.annotation`: check
  the imports, an IDE may pick the wrong one. Do not combine them with resilience4cata's on one method.
- Annotated interfaces: inject the interface; calls on `this` inside the implementation are not protected; one
  annotated interface per `@ResilientBean`.
- Annotated classes need `-Ar4c.inject=micronaut` to be created by Micronaut, or a factory. Only the class's own
  bean definition is left out: subclass beans, beans of the class from `@Factory` methods and a test's `@MockBean`
  stay. `@Factory` classes cannot be annotated.
- Keep policies off configuration classes (`@ConfigurationProperties`, `@EachProperty`). Micronaut's processor writes
  its configuration metadata once per compilation round, and it sees the generated subclass a round later, so it
  warns `Error occurred writing configuration metadata`, which fails a `-Werror` build. Put the configuration in its
  own class and the policies on a bean that receives it: `@EachBean(BackendConfig.class)` gives one protected bean
  per `@EachProperty` entry.
- With annotated classes, Micronaut's AOP runs outside the policies; a retried or hedged transactional method fails
  ([`R4C-MN-005`](../errors.md#r4c-mn-005)) unless allowed.
- Methods that the constructor calls on `this` run before the policies are set up
  ([annotated classes](annotated-classes.md)).
- The endpoint's only write operation is a breaker's (`force-open`, `reset`); no refresh of the configuration. The
  [event history](micronaut-observability.md#events) is off by default. Micronaut 4 and Java 21: [Micronaut 4](#micronaut-4).

**Compared with `micronaut-retry` and resilience4j-micronaut.** Both work through Micronaut's `@Around` AOP: every
advised call goes through a method interceptor chain at run time, and the configuration is looked up per method.
resilience4cata's policies are generated code that Micronaut only instantiates. [Cost per call](#cost) compares them
with resilience4j-micronaut and Micronaut's own annotations.
