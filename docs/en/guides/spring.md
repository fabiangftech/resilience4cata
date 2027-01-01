# Spring Boot

Use resilience4cata in a Spring Boot 4 application: annotated beans are protected by the generated code, the
registry is configured from `application.yml`, and Actuator gets a health indicator, an endpoint and metrics.

The module `resilience4cata-spring` (available from 0.4.0) is a Spring Boot auto-configuration. It adds
nothing to the call path: there are no proxies, aspects or interceptors. A protected bean *is* the class that
the annotation processor generated, so a call costs what it costs without Spring.

**Requirements:** Spring Boot 4.1 or newer (tested on 4.1.0, the oldest supported, and on the latest 4.1
release) and Java 21. For Spring Boot 3.5, see [Spring Boot 3](#spring-boot-3).

## In this guide :id=pages

- [Annotated beans](spring-beans.md): annotated classes, interfaces, clients and reactive beans.
- [Every policy](spring-policies.md): each policy on a realistic bean, tuned from the configuration.
- [Configuration](spring-configuration.md): where the settings come from, customizers, listeners and switches.
- [Metrics and health](spring-observability.md): metrics, health and the management endpoint.
- [Tests and native images](spring-testing.md): testing protected beans, and native images.

## Install :id=install

Add the module and, as for any use of the annotations, the annotation processor
([installation](../start/installation.md)). The module brings `resilience4cata-core` and
`resilience4cata-config`.

<!-- tabs:start -->

#### **Gradle**

```groovy
dependencies {
    implementation platform('dev.resilience4cata:resilience4cata-bom:1.4.0')
    annotationProcessor platform('dev.resilience4cata:resilience4cata-bom:1.4.0')

    implementation 'dev.resilience4cata:resilience4cata-spring'
    compileOnly 'dev.resilience4cata:resilience4cata-annotations'
    annotationProcessor 'dev.resilience4cata:resilience4cata-processor'

    implementation 'dev.resilience4cata:resilience4cata-micrometer'   // optional: metrics
    testImplementation 'dev.resilience4cata:resilience4cata-testkit'  // optional: ManualClock
}
```

#### **Gradle (Kotlin)**

```kotlin
dependencies {
    val r4cBom = platform("dev.resilience4cata:resilience4cata-bom:1.4.0")
    implementation(r4cBom)
    annotationProcessor(r4cBom)

    implementation("dev.resilience4cata:resilience4cata-spring")
    compileOnly("dev.resilience4cata:resilience4cata-annotations")
    annotationProcessor("dev.resilience4cata:resilience4cata-processor")

    implementation("dev.resilience4cata:resilience4cata-micrometer")   // optional: metrics
    testImplementation("dev.resilience4cata:resilience4cata-testkit")  // optional: ManualClock
}
```

#### **Maven**

```xml
<!-- with resilience4cata-bom imported in <dependencyManagement> -->
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-spring</artifactId>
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
  <!-- annotationProcessorPaths replaces discovery: list the other processors you use too,
       for example Spring Boot's configuration processor if you have @ConfigurationProperties.
       Its version comes from Spring Boot's dependency management (maven-compiler-plugin 3.12+;
       older versions of the plugin need a <version>). -->
  <path>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-configuration-processor</artifactId>
  </path>
</annotationProcessorPaths>
```

<!-- tabs:end -->

What each of metrics, health and the endpoint needs is in [What to add](spring-observability.md#dependencies).

> Without the annotation processor nothing is generated, so the startup fails with
> [`R4C-SPR-006`](../errors.md#r4c-spr-006): a bean whose class or interface has resilience4cata annotations but no
> generated class would run unprotected. The check reads the class files of the beans' types (the annotations have
> `CLASS` retention). For a native image it runs during Spring's AOT processing, at build time, which fails the same
> way (from 1.2.0); the image itself cannot read class files.
> `resilience4cata.spring.allow-missing-processor=true` turns it off.

### Spring Boot 3 :id=spring-boot-3

For a Spring Boot 3.5 application, depend on `resilience4cata-spring-boot3` (from 1.3.0) in place of
`resilience4cata-spring`; the BOM manages both. It is the same auto-configuration, built from the same sources for
Spring Boot 3.5 and Java 21, so everything in this guide applies: the same packages, properties, beans, error codes
and endpoint. The health indicator is Spring Boot 3's (`spring-boot-actuator`), and Spring Boot 3 has no HTTP service
groups: create `@HttpExchange` clients yourself ([HTTP service clients](spring-beans.md#http-service-clients)). Put only one of the
two modules on the class path.

```groovy
implementation 'dev.resilience4cata:resilience4cata-spring-boot3'   // in place of resilience4cata-spring
```

It is tested on Spring Boot 3.5.0, the oldest supported, and on the latest 3.5 release, with the Spring Boot 4
module's own tests, and the project's CI runs the shared native-image scenarios on a Spring Boot 3 application.

## Cost per call :id=cost

A protected bean is the generated subclass or wrapper, so a call through Spring costs what the policy costs without
it: no aspect or proxy runs on the call.

> [!MEASURED]
> AWS `c7g.xlarge` (Graviton3), Spring Boot 4.1.2, resilience4cata 0.13.0 against resilience4j-spring-boot4 2.4.0's
> aspects with equivalent settings, nanoseconds per call with 1 / 4 threads. resilience4cata allocates 0 B in every
> row. From [Framework beans and a full comparison (2026-11-01)](../benchmarks.md#frameworks).

| Call | resilience4cata | Resilience4j's aspects |
|---|---:|---:|
| Retry, first attempt succeeds | 1.1 / 1.1 | 1346.0 / 1530.9 |
| Circuit breaker | 1.5 / 1.4 | 1737.0 / 2142.5 |
| Bulkhead | 20.4 / 280.4 | 1687.7 / 4411.2 |
| Retry, breaker, rate limiter and bulkhead | 62.1 / 289.6 | 6104.4 / 8317.4 |

Resilience4j's aspects also allocate 1.6 to 6.3 KB per call: their pointcut is dynamic, and matching it loads a class
by name on every call.

What a whole HTTP request costs, when the protected call goes to a downstream that answers in 2 ms:

> [!MEASURED]
> AWS `c7g.xlarge` (Graviton3, ARM only), JDK 21, Spring Boot 4.2.0, Resilience4j 2.4.0, a retry, a circuit breaker,
> a timeout and a bulkhead on the call, 2 000 requests per second, two runs (A / B). From
> [HTTP load test](../benchmarks.md#http-load-test).

| Service | CPU per request, run A / B |
|---|---:|
| Without resilience | 0.274 / 0.315 ms |
| resilience4cata | 0.263 / 0.275 ms |
| Resilience4j's annotations | 0.438 / 0.374 ms |

resilience4cata used 26 to 40 % less CPU per request than Resilience4j, and stayed within run-to-run noise of the
service without resilience. The likeliest cause, which the test did not isolate, is `@TimeLimiter`: it only applies to
a method that returns a future, so a blocking call has to run on one of its own. `@Timeout` leaves the call on its
thread. A service without a timeout was not measured.

## Limits :id=limits

- Annotated interfaces change the bean type to the wrapper: inject the interface. Calls on `this` inside the
  implementation are not protected. One annotated interface per bean.
- `@Bean` methods must return the generated class themselves; a full `@Configuration` class with `@Bean`
  methods cannot be annotated ([`R4C-SPR-002`](../errors.md#r4c-spr-002)).
- With annotated classes, class-based proxies such as `@Transactional` run outside the policies; a retried or
  hedged transactional method fails the startup ([`R4C-SPR-004`](../errors.md#r4c-spr-004)) unless allowed. The
  check reads the class files, so a native image skips it: it runs in the JVM build and tests.
- Methods that the constructor calls on `this` run before the policies are set up
  ([annotated classes](annotated-classes.md)).
- No per-call observations, no hot reload of the configuration. The [event history](spring-observability.md#events) is off by default.
- Spring Boot DevTools restarts work: each restart uses the generated classes of the new restart class loader, and
  work the library runs later (a retry's next attempt, an async timeout) runs with that loader. A restart builds a
  new registry, so the policies start over (breakers closed, windows empty). A change to the annotations takes effect
  once the build DevTools watches has run the annotation processor again (the Gradle or Maven build does).
