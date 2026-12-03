# resilience4cata 1.3.0: Spring Boot 3 and Micronaut 4

Until now, the Spring Boot and Micronaut integrations needed the latest line of each framework. 1.3.0 adds two modules for the line before it: `resilience4cata-spring-boot3` for Spring Boot 3.5, and `resilience4cata-micronaut4` for Micronaut 4.10 on Java 21.

*3 December 2026 · by [fabiangftech](https://github.com/fabiangftech), author of resilience4cata*

## Why

`resilience4cata-spring` needs Spring Boot 4.1, and `resilience4cata-micronaut` needs Micronaut 5.2, which runs on Java 25. Many applications are not there yet, and moving to a new framework line is a project of its own. Without these modules they could only use resilience4cata without its integration: no properties from `application.yml`, no health indicator, no endpoint, and beans wired by hand.

One reviewer asked for Spring Boot 3 support before 1.0. It did not block the release, so it went on the [list of work after 1.0](../plan-1.0.md), and 1.3.0 closes it.

## The new modules

| Module | Framework | Java | In place of |
|---|---|---|---|
| `resilience4cata-spring-boot3` | Spring Boot 3.5.0 or newer 3.5 | 21 | `resilience4cata-spring` (Spring Boot 4.1) |
| `resilience4cata-micronaut4` | Micronaut platform 4.10.0 or newer 4.10 | 21 | `resilience4cata-micronaut` (Micronaut 5.2, Java 25) |

Each one brings `core` and `config`, as the module it replaces does, and the BOM manages all four. Use one of each pair, never both: they hold the same packages.

## One source tree, not a fork

Neither module has sources of its own. The build compiles the sources of `resilience4cata-spring` and `resilience4cata-micronaut` again, against the older framework:

- **Spring Boot 3.5:** Spring Boot 4 moved the health contributors and Micrometer's auto-configuration to new modules. The build writes the few imports involved back to where Spring Boot 3 has them, and everything else compiles unchanged.
- **Micronaut 4.10:** one class differs. On Micronaut 5, the integration uses the context builder's bean filter to make the generated subclass the bean in place of the class you annotated. Micronaut 4's builder has no such filter, so a bean configuration that is never enabled leaves those definitions out of the context instead.

So a fix or a feature lands in both lines at once. The properties, beans, metrics, health indicator, endpoint and error codes are the same, and the [Spring Boot](../guides/spring.md) and [Micronaut](../guides/micronaut.md) guides apply as they are.

## What differs

On **Spring Boot 3**, the health indicator is Spring Boot 3's (from `spring-boot-actuator`), and Spring's HTTP service clients stay with Spring Boot 4, which has them.

On **Micronaut 4**, two things come from what the framework lacks:

- Micronaut 4's compiler does not take the bean type that `@ResilientBean` sets, so write it next to it. Without it the application does not start, and [`R4C-MN-001`](../errors.md#r4c-mn-001) says what to add.

<!-- not-compiled: Micronaut 4 only; resilience4cata-micronaut4's tests compile their fixtures this way -->
```java
@Singleton
@Bean(typed = Payments.class)        // Micronaut 4: next to @ResilientBean
@ResilientBean(Payments.class)
final class HttpPayments implements Payments { ... }
```

- When an annotated class and an annotated subclass of it are both beans, looking up the base class without a qualifier is ambiguous. Micronaut 5 resolves it, and Micronaut 4 needs `@Primary` on the base class or a qualified injection.

## How it is tested

Each module runs the whole test suite of the module it comes from, twice: on the oldest supported release (Spring Boot 3.5.0, Micronaut platform 4.10.0) and on the latest one of its line. The only changes to those tests are the ones an application would make: the renamed imports on Spring Boot 3, and `@Bean(typed)` and `@Primary` on Micronaut 4.

Both lines are also built as GraalVM native images in CI, where a Spring Boot 3 and a Micronaut 4 application serve the same scenarios as the Spring Boot 4, Micronaut 5, Quarkus and plain Java ones. The Micronaut 4 image also tests `@ResilientBean` interfaces, configuration from YAML, and `Mono` and `Flux` methods, as the Micronaut 5 one does.

## How long they stay

These modules follow their framework line. While the framework's project still releases fixes for it, every resilience4cata release publishes them with the same features as the current line's module. Once it stops, a later minor version may stop publishing them, announced in the changelog at least one minor version ahead. Versions already on Maven Central stay there. The [compatibility page](../reference/compatibility.md#framework-versions) has the details.

## Try it

For Spring Boot 3.5, with the annotations and the processor as in the [installation page](../start/installation.md):

<!-- tabs:start -->

#### **Gradle**

<!-- not-compiled: build configuration -->
```groovy
dependencies {
    implementation platform('dev.resilience4cata:resilience4cata-bom:1.3.0')
    annotationProcessor platform('dev.resilience4cata:resilience4cata-bom:1.3.0')

    implementation 'dev.resilience4cata:resilience4cata-spring-boot3'    // or resilience4cata-micronaut4
    compileOnly 'dev.resilience4cata:resilience4cata-annotations'
    annotationProcessor 'dev.resilience4cata:resilience4cata-processor'
}
```

#### **Gradle (Kotlin)**

<!-- not-compiled: build configuration -->
```kotlin
dependencies {
    val r4cBom = platform("dev.resilience4cata:resilience4cata-bom:1.3.0")
    implementation(r4cBom)
    annotationProcessor(r4cBom)

    implementation("dev.resilience4cata:resilience4cata-spring-boot3")    // or resilience4cata-micronaut4
    compileOnly("dev.resilience4cata:resilience4cata-annotations")
    annotationProcessor("dev.resilience4cata:resilience4cata-processor")
}
```

#### **Maven**

<!-- not-compiled: build configuration -->
```xml
<!-- with resilience4cata-bom 1.3.0 imported in <dependencyManagement> -->
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-spring-boot3</artifactId>   <!-- or resilience4cata-micronaut4 -->
</dependency>
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-annotations</artifactId>
  <scope>provided</scope>
</dependency>
<!-- and resilience4cata-processor 1.3.0 in annotationProcessorPaths -->
```

<!-- tabs:end -->

On Micronaut 4, keep Micronaut's own processor next to resilience4cata's, and add the compiler option `-Ar4c.inject=micronaut`, as the [installation page](../start/installation.md) shows for Micronaut 5.

## Also in 1.3.0

- **Quarkus 4.** `resilience4cata-quarkus` works on Quarkus 4 as well as on Quarkus 3.40 or newer, with no change to the extension. Its tests run on Quarkus 4.0 and on 3.40.1.
- **Quarkus default beans without `@DefaultBean`.** An application can still replace the extension's `ResilienceConfig` and `ResilienceRegistry` with its own. They are now marked at build time, because `@DefaultBean` is deprecated for removal on Quarkus 4.

The rest is in the [changelog](../changelog.md). Like every 1.x version, 1.3.0 keeps the API, the generated code and the configuration of 1.2.0: code generated by an earlier 1.x processor keeps running on it.

## What comes next

If your application is on Spring Boot 3 or Micronaut 4 and something in the guides does not match what you see, open an [issue](https://github.com/fabiangftech/resilience4cata/issues) or a [discussion](https://github.com/fabiangftech/resilience4cata/discussions) on GitHub. Those reports are how these modules get the same care as the current line's.
