# Installation

Two lines are enough to start: `resilience4cata-all` and the annotation processor. This page covers that setup, the individual modules, Gradle and Maven, IDEs, JPMS and other annotation processors.

**Requirements:** Java 21 or newer, both to compile and to run (the jars are built with `--release 21` and tested on Java 21 and 25). Coordinates: groupId `dev.resilience4cata`, version `1.3.0`, on Maven Central (stable since 1.0.0: within 1.x it stays [compatible](../reference/compatibility.md); the last 0.x release is 0.13.0).

## The artifacts

| Artifact | What it is | Scope |
|---|---|---|
| `resilience4cata-bom` | Aligns the versions of every artifact below | `platform(...)` (Gradle), `import` (Maven) |
| `resilience4cata-all` | From 0.8.0. One dependency for `core`, `annotations` and `config`, with no code of its own ([the short way](#the-short-way)) | `implementation` (Gradle), default `compile` (Maven) |
| `resilience4cata-core` | Policies, `ResilienceRegistry`, `Resilient`, `Pipeline`, events, snapshots. Its only dependency is JSpecify (`org.jspecify:jspecify`) | `implementation` (Gradle), default `compile` (Maven) |
| `resilience4cata-annotations` | `@Retry`, `@Hedge`, `@CircuitBreaker`, `@RateLimiter`, `@AdaptiveLimit`, `@Timeout`, `@Bulkhead`, `@Fallback`, `@ResiliencePolicy`, `@PolicyOrder`. `CLASS` retention, so not needed at runtime | `compileOnly` (Gradle), `provided` (Maven) |
| `resilience4cata-processor` | The annotation processor that generates the code. **Mandatory** when you use the annotations: there is no reflection fallback | `annotationProcessor` (Gradle), `annotationProcessorPaths` (Maven). Never on the runtime class path |
| `resilience4cata-config` | Optional. External configuration: properties files, environment variables, system properties ([configuration guide](../guides/configuration.md)) | `implementation` / default scope |
| `resilience4cata-micrometer` | Optional, from 0.3.0. Micrometer metrics: counters from events, gauges for breakers, bulkheads and rate limiters ([Micrometer guide](../guides/micrometer.md)). Brings in `micrometer-core` | `implementation` / default scope |
| `resilience4cata-reactor` | Optional, from 0.11.0. Project Reactor: annotated methods that return `Mono` or `Flux`, and `MonoPipelineOperator`/`FluxPipelineOperator` ([Project Reactor guide](../guides/reactor.md)). Brings in `reactor-core` (3.6 or newer) | `implementation` / default scope |
| `resilience4cata-spring` | Optional, from 0.4.0. Spring Boot 4.1+ auto-configuration: the registry from `application.yml`, annotated beans protected, health indicator, actuator endpoint, metrics ([Spring Boot guide](../guides/spring.md)). Brings `core` and `config` | `implementation` / default scope |
| `resilience4cata-spring-boot3` | Optional, from 1.3.0. The same auto-configuration for Spring Boot 3.5+ ([Spring Boot 3](../guides/spring.md#spring-boot-3)). Brings `core` and `config` | `implementation` / default scope |
| `resilience4cata-micronaut` | Optional, from 0.5.0. Micronaut 5.2+ integration (needs Java 25, the one module above Java 21): the registry from `application.yml`, `@ResilientBean` interface beans and annotated classes protected, health indicator, management endpoint, metrics ([Micronaut guide](../guides/micronaut.md)). Brings `core` and `config` | `implementation` / default scope |
| `resilience4cata-micronaut4` | Optional, from 1.3.0. The same integration for Micronaut 4.10+ on Java 21 ([Micronaut 4](../guides/micronaut.md#micronaut-4)). Brings `core` and `config` | `implementation` / default scope |
| `resilience4cata-quarkus` | Optional, from 0.5.0. Quarkus 3.40+ extension, Quarkus 4 included: the registry from `application.properties`, annotated beans and REST clients protected, readiness check, metrics, build-time checks ([Quarkus guide](../guides/quarkus.md)). Brings `core` and `config`; Quarkus adds `resilience4cata-quarkus-deployment` at build time | `implementation` / default scope |
| `resilience4cata-testkit` | Optional. `ManualClock` and `ResilienceTesting` for deterministic tests ([testing guide](../guides/testing.md)). Does not depend on JUnit | `testImplementation` / `test` |
| `resilience4cata-junit` | Optional, since 0.3.0. JUnit Jupiter extension (`@ResilienceTest`): a fresh `ManualClock` and a registry on it for each test, as parameters ([testing guide](../guides/testing.md#junit)). Brings testkit; needs JUnit 5.10 or newer, JUnit 6 included | `testImplementation` / `test` |

`core` must be at least as new as `processor` (same major version); the BOM keeps them on one version.

## The short way

`resilience4cata-all` depends on `core`, `annotations` and `config`, so one dependency gives you the policies, the annotations and [external configuration](../guides/configuration.md). The processor still needs its own line: build tools only run annotation processors from the processor path, so no dependency can bring it.

<!-- tabs:start -->

#### **Gradle**

```groovy
dependencies {
    implementation 'dev.resilience4cata:resilience4cata-all:1.3.0'
    annotationProcessor 'dev.resilience4cata:resilience4cata-processor:1.3.0'
}
```

#### **Gradle (Kotlin)**

```kotlin
dependencies {
    implementation("dev.resilience4cata:resilience4cata-all:1.3.0")
    annotationProcessor("dev.resilience4cata:resilience4cata-processor:1.3.0")
}
```

#### **Maven**

```xml
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-all</artifactId>
  <version>1.3.0</version>
</dependency>

<!-- in the maven-compiler-plugin <configuration> -->
<annotationProcessorPaths>
  <path>
    <groupId>dev.resilience4cata</groupId>
    <artifactId>resilience4cata-processor</artifactId>
    <version>1.3.0</version>
  </path>
</annotationProcessorPaths>
```

<!-- tabs:end -->

With Maven, `annotationProcessorPaths` replaces the discovery of every other processor: if you use Lombok, MapStruct or another one, list it there too ([With other annotation processors](#with-other-annotation-processors)).

Write the same version on both lines: `core` must be at least as new as `processor`, and keeping them equal is simplest. The annotations end up on the runtime class path too; they are a small jar that nothing reads at run time. To keep them compile-only, or to leave out `config`, add the modules one by one as below.

## Module by module

Import the BOM first, then add the artifacts without versions.

<!-- tabs:start -->

#### **Gradle**

```groovy
dependencies {
    implementation platform('dev.resilience4cata:resilience4cata-bom:1.3.0')
    annotationProcessor platform('dev.resilience4cata:resilience4cata-bom:1.3.0')   // processor path is resolved separately

    implementation 'dev.resilience4cata:resilience4cata-core'
    compileOnly 'dev.resilience4cata:resilience4cata-annotations'
    annotationProcessor 'dev.resilience4cata:resilience4cata-processor'

    implementation 'dev.resilience4cata:resilience4cata-config'          // optional
    testImplementation 'dev.resilience4cata:resilience4cata-testkit'     // optional
}
```

#### **Gradle (Kotlin)**

```kotlin
dependencies {
    val r4cBom = platform("dev.resilience4cata:resilience4cata-bom:1.3.0")
    implementation(r4cBom)
    annotationProcessor(r4cBom)

    implementation("dev.resilience4cata:resilience4cata-core")
    compileOnly("dev.resilience4cata:resilience4cata-annotations")
    annotationProcessor("dev.resilience4cata:resilience4cata-processor")

    implementation("dev.resilience4cata:resilience4cata-config")          // optional
    testImplementation("dev.resilience4cata:resilience4cata-testkit")     // optional
}
```

#### **Maven**

```xml
<dependencyManagement>
  <dependencies>
    <dependency>
      <groupId>dev.resilience4cata</groupId>
      <artifactId>resilience4cata-bom</artifactId>
      <version>1.3.0</version>
      <type>pom</type>
      <scope>import</scope>
    </dependency>
  </dependencies>
</dependencyManagement>

<dependencies>
  <dependency>
    <groupId>dev.resilience4cata</groupId>
    <artifactId>resilience4cata-core</artifactId>
  </dependency>
  <dependency>
    <groupId>dev.resilience4cata</groupId>
    <artifactId>resilience4cata-annotations</artifactId>
    <scope>provided</scope>
  </dependency>
  <!-- optional -->
  <dependency>
    <groupId>dev.resilience4cata</groupId>
    <artifactId>resilience4cata-config</artifactId>
  </dependency>
  <dependency>
    <groupId>dev.resilience4cata</groupId>
    <artifactId>resilience4cata-testkit</artifactId>
    <scope>test</scope>
  </dependency>
</dependencies>

<build>
  <plugins>
    <plugin>
      <groupId>org.apache.maven.plugins</groupId>
      <artifactId>maven-compiler-plugin</artifactId>
      <version>3.13.0</version>
      <configuration>
        <release>21</release>
        <annotationProcessorPaths>
          <path>
            <groupId>dev.resilience4cata</groupId>
            <artifactId>resilience4cata-processor</artifactId>
            <version>1.3.0</version>
          </path>
        </annotationProcessorPaths>
      </configuration>
    </plugin>
  </plugins>
</build>
```

<!-- tabs:end -->

Why each part is there:

- **Gradle: the BOM on `annotationProcessor` too.** Gradle resolves the processor path separately from the compile class path, so a platform added to `implementation` does not give the processor its version.
- **Maven: the explicit `<version>` in `<path>`.** `maven-compiler-plugin` versions before 3.12.0 do not look at `<dependencyManagement>` for processor paths and fail with "version can neither be null, empty nor blank". From 3.12.0 on, the version can come from the imported BOM; writing it works with every plugin version. Keep it equal to the BOM's.
- **The processor goes on the processor path, not the class path.** Since JDK 23, `javac` no longer runs processors it finds on the class path unless asked to, and the processor has no business being in your runtime artifact.

The processor is registered with Gradle as an *isolating* incremental processor, so editing one file recompiles only what depends on it.

### Annotated types in test sources

If you annotate interfaces or classes under `src/test` (test doubles, test-only clients), the test source set needs the annotations and the processor as well.

<!-- tabs:start -->

#### **Gradle**

```groovy
dependencies {
    testCompileOnly 'dev.resilience4cata:resilience4cata-annotations'
    testAnnotationProcessor platform('dev.resilience4cata:resilience4cata-bom:1.3.0')
    testAnnotationProcessor 'dev.resilience4cata:resilience4cata-processor'
}
```

#### **Gradle (Kotlin)**

```kotlin
dependencies {
    testCompileOnly("dev.resilience4cata:resilience4cata-annotations")
    testAnnotationProcessor(platform("dev.resilience4cata:resilience4cata-bom:1.3.0"))
    testAnnotationProcessor("dev.resilience4cata:resilience4cata-processor")
}
```

#### **Maven**

Nothing to add: the `maven-compiler-plugin` configuration applies to `testCompile` too, and `provided` dependencies are on the test class path.

<!-- tabs:end -->

## Spring Boot

For a Spring Boot 4.1+ application, depend on `resilience4cata-spring` instead of `core` (it brings `core` and `config`); the annotations and the processor stay as above. The [Spring Boot guide](../guides/spring.md) covers the rest.

For a Spring Boot 3.5 application, depend on `resilience4cata-spring-boot3` instead ([Spring Boot 3](../guides/spring.md#spring-boot-3)).

<!-- tabs:start -->

#### **Gradle**

```groovy
dependencies {
    implementation platform('dev.resilience4cata:resilience4cata-bom:1.3.0')
    annotationProcessor platform('dev.resilience4cata:resilience4cata-bom:1.3.0')

    implementation 'dev.resilience4cata:resilience4cata-spring'           // brings core and config
    compileOnly 'dev.resilience4cata:resilience4cata-annotations'
    annotationProcessor 'dev.resilience4cata:resilience4cata-processor'
}
```

#### **Gradle (Kotlin)**

```kotlin
dependencies {
    val r4cBom = platform("dev.resilience4cata:resilience4cata-bom:1.3.0")
    implementation(r4cBom)
    annotationProcessor(r4cBom)

    implementation("dev.resilience4cata:resilience4cata-spring")           // brings core and config
    compileOnly("dev.resilience4cata:resilience4cata-annotations")
    annotationProcessor("dev.resilience4cata:resilience4cata-processor")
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
<!-- and resilience4cata-processor in annotationProcessorPaths, as above -->
```

<!-- tabs:end -->

## Micronaut

For a Micronaut 5.2+ application (Java 25), depend on `resilience4cata-micronaut` instead of `core` (it brings
`core` and `config`); the annotations and the processor stay as above, next to Micronaut's own processor, in any
order. The compiler option `-Ar4c.inject=micronaut` lets Micronaut create the generated subclasses of annotated
classes. The [Micronaut guide](../guides/micronaut.md) covers the rest.

For a Micronaut 4.10 application on Java 21, depend on `resilience4cata-micronaut4` instead ([Micronaut 4](../guides/micronaut.md#micronaut-4)).

<!-- tabs:start -->

#### **Gradle**

```groovy
dependencies {
    implementation platform('dev.resilience4cata:resilience4cata-bom:1.3.0')
    annotationProcessor platform('dev.resilience4cata:resilience4cata-bom:1.3.0')

    implementation 'dev.resilience4cata:resilience4cata-micronaut'       // brings core and config
    compileOnly 'dev.resilience4cata:resilience4cata-annotations'
    annotationProcessor 'dev.resilience4cata:resilience4cata-processor'
}

tasks.withType(JavaCompile).configureEach {
    options.compilerArgs.add('-Ar4c.inject=micronaut')
}
```

#### **Gradle (Kotlin)**

```kotlin
dependencies {
    val r4cBom = platform("dev.resilience4cata:resilience4cata-bom:1.3.0")
    implementation(r4cBom)
    annotationProcessor(r4cBom)

    implementation("dev.resilience4cata:resilience4cata-micronaut")       // brings core and config
    compileOnly("dev.resilience4cata:resilience4cata-annotations")
    annotationProcessor("dev.resilience4cata:resilience4cata-processor")
}

tasks.withType<JavaCompile>().configureEach {
    options.compilerArgs.add("-Ar4c.inject=micronaut")
}
```

#### **Maven**

```xml
<!-- with resilience4cata-bom imported in <dependencyManagement> -->
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-micronaut</artifactId>
</dependency>
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-annotations</artifactId>
  <scope>provided</scope>
</dependency>
<!-- and resilience4cata-processor in annotationProcessorPaths, after micronaut-inject-java,
     with <compilerArgs><arg>-Ar4c.inject=micronaut</arg></compilerArgs> -->
```

<!-- tabs:end -->

## Quarkus

For a Quarkus 3.40+ application, depend on `resilience4cata-quarkus` instead of `core` (it brings `core` and `config`); the annotations and the processor stay as above. The [Quarkus guide](../guides/quarkus.md#install) has the build snippets and covers the rest.

## Verify that it works

Annotate one method of an interface (the [quickstart](quickstart.md) has one) and compile. Next to the interface, the processor writes `<Interface>$Resilient.java`:

| Build | Main sources | Test sources |
|---|---|---|
| Gradle | `build/generated/sources/annotationProcessor/java/main/<package>/` | `build/generated/sources/annotationProcessor/java/test/<package>/` |
| Maven | `target/generated-sources/annotations/<package>/` | `target/generated-test-sources/test-annotations/<package>/` |

A nested interface gets its binary name: `Repository.Cache` becomes `Repository$Cache$Resilient`.

If the processor did not run, the first `Resilient.of(...)` fails fast, before any call, with:

```text
[R4C-RT-003] No generated class com.acme.shop.clients.PriceClient$Resilient found. Make sure that com.acme.shop.clients.PriceClient has at least one resilience annotation, and that the annotation processor runs when it is compiled. With Gradle:
    annotationProcessor 'dev.resilience4cata:resilience4cata-processor:<version>'
With Maven, in the maven-compiler-plugin's <annotationProcessorPaths>:
    <path><groupId>dev.resilience4cata</groupId><artifactId>resilience4cata-processor</artifactId><version>...</version></path>
```

In Spring Boot, Micronaut and Quarkus the same mistake is reported at startup instead, before any call: [R4C-SPR-006](../errors.md#r4c-spr-006) in Spring Boot, [R4C-MN-007](../errors.md#r4c-mn-007) for an annotated class in Micronaut, and [R4C-QK-008](../errors.md#r4c-qk-008) in Quarkus, where it fails the build.

## IDEs

The processor is plain `javac` annotation processing, so an IDE generates the classes as long as annotation processing is on for the project.

**IntelliJ IDEA.** Gradle projects build with Gradle by default (*Settings → Build, Execution, Deployment → Build Tools → Gradle → Build and run using: Gradle*), so the generated classes come from Gradle and nothing else is needed. If you switch that setting to *IntelliJ IDEA*, or for Maven projects, check *Settings → Build, Execution, Deployment → Compiler → Annotation Processors → Enable annotation processing*, reload the Maven or Gradle project so the processor path is imported, and rebuild.

**Eclipse.** For Maven projects, m2e configures annotation processing through m2e-apt: enable *Preferences → Maven → Annotation Processing → Automatically configure JDT APT*, or set the property `<m2e.apt.activation>jdt_apt</m2e.apt.activation>` in the POM. For Gradle projects (Buildship), check *Project → Properties → Java Compiler → Annotation Processing* and its *Factory Path*, which must list `resilience4cata-processor` (and its dependencies `resilience4cata-annotations` and `resilience4cata-core`).

The processor generates the same code under the Eclipse compiler (ECJ) as under `javac`: Eclipse, VS Code, and IntelliJ IDEA set to compile with Eclipse use it. The project's tests compile thousands of random annotated sources with both and compare what the processor writes.

**VS Code.** The *Extension Pack for Java* uses the Eclipse compiler underneath, so the Eclipse notes apply: Maven projects pick up `annotationProcessorPaths`, and for Gradle projects the setting `java.import.gradle.annotationProcessing.enabled` must stay on (its default).

If an IDE shows `Resilient.of` failing with `R4C-RT-003` while the command-line build works, the IDE did not run the processor: rebuild the project after enabling it.

## JPMS

In a named module, read `core` (and `config` or `testkit` if you use them), read the annotations only at compile time, and export each package that holds annotated types to `core`, which instantiates the generated classes reflectively:

<!-- not-compiled: a module descriptor; the examples project is not modular -->
```java
module com.acme.shop {
    requires dev.resilience4cata.core;
    requires static dev.resilience4cata.annotations;
    requires dev.resilience4cata.config;              // optional

    exports com.acme.shop.clients to dev.resilience4cata.core;
}
```

With `resilience4cata-all`, `requires dev.resilience4cata.all;` replaces the three `requires`: it reads `core`, the annotations and `config` transitively.

Without the qualified export, `Resilient.of` fails with [`R4C-RT-005`](../errors.md#r4c-rt-005), whose message names the line to add. `core` requires JSpecify transitively, so you don't need to declare it.

## With other annotation processors

resilience4cata works next to Lombok, MapStruct and other processors. **Every processor goes on the same processor path.** With Maven, once `annotationProcessorPaths` is set, `javac` runs only the processors listed there, so Lombok and MapStruct must be listed too.

The order of the processors does not matter. An [annotated class](../guides/annotated-classes.md) that uses Lombok is processed after Lombok has changed it, whichever runs first, so the generated subclass mirrors the constructors Lombok writes (`@RequiredArgsConstructor`), and type-level policies cover the getters and setters it writes too, like any other method (see [With Lombok](../guides/annotated-classes.md#with-lombok)). Before 1.0.0, Lombok had to be listed first.

<!-- tabs:start -->

#### **Gradle**

```groovy
dependencies {
    compileOnly 'org.projectlombok:lombok:1.18.38'
    annotationProcessor 'org.projectlombok:lombok:1.18.38'

    implementation platform('dev.resilience4cata:resilience4cata-bom:1.3.0')
    annotationProcessor platform('dev.resilience4cata:resilience4cata-bom:1.3.0')
    implementation 'dev.resilience4cata:resilience4cata-core'
    compileOnly 'dev.resilience4cata:resilience4cata-annotations'
    annotationProcessor 'dev.resilience4cata:resilience4cata-processor'
}
```

#### **Gradle (Kotlin)**

```kotlin
dependencies {
    compileOnly("org.projectlombok:lombok:1.18.38")
    annotationProcessor("org.projectlombok:lombok:1.18.38")

    val r4cBom = platform("dev.resilience4cata:resilience4cata-bom:1.3.0")
    implementation(r4cBom)
    annotationProcessor(r4cBom)
    implementation("dev.resilience4cata:resilience4cata-core")
    compileOnly("dev.resilience4cata:resilience4cata-annotations")
    annotationProcessor("dev.resilience4cata:resilience4cata-processor")
}
```

#### **Maven**

```xml
<annotationProcessorPaths>
  <path>
    <groupId>org.projectlombok</groupId>
    <artifactId>lombok</artifactId>
    <version>1.18.38</version>
  </path>
  <path>
    <groupId>dev.resilience4cata</groupId>
    <artifactId>resilience4cata-processor</artifactId>
    <version>1.3.0</version>
  </path>
</annotationProcessorPaths>
```

<!-- tabs:end -->

With MapStruct, add `mapstruct-processor` to the same path; if you also use Lombok, follow MapStruct's own instructions for it (the `lombok-mapstruct-binding` artifact).

### `-Xlint:all -Werror`

Builds that turn every warning into an error work. `javac` warns ("No processor claimed any of these annotations") when an annotation present in the sources is claimed by no processor. When resilience4cata's processor is the only one on the path, it claims every annotation it sees; next to other processors, it claims only its own (`dev.resilience4cata.annotation.*`), so the others still see everything else. If the warning appears anyway, it lists annotations that another processor left unclaimed: add `-Xlint:-processing` to the compiler arguments.

> [!TIP]
> Declare each annotated interface in its own file. An annotated interface written as a second, non-public top-level type in another type's file makes the generated class trigger `javac`'s `auxiliaryclass` lint warning, which `-Werror` turns into an error.

## Native image

GraalVM Native Image needs no configuration of your own; the jars bring it:

- **The processor writes reachability metadata for every generated class**, in the class output next to it: `META-INF/native-image/dev.resilience4cata.generated/<generated class>/reachability-metadata.json`. It registers the class's public constructors for reflection, which is what `Resilient.of` and `Resilient.create` use to find them (once per instance, never per call). Native Image reads every file of that name under `META-INF/native-image` on the class path. For `com.acme.PaymentClient`:

  ```json
  {
    "reflection": [
      {
        "condition": {"typeReached": "com.acme.PaymentClient"},
        "type": "com.acme.PaymentClient$Resilient",
        "allPublicConstructors": true
      }
    ]
  }
  ```

  For an interface, the entry applies once the interface is reached (an implementation of it has been initialized, which `Resilient.of` needs anyway). For an annotated class, the condition is `dev.resilience4cata.Resilient`, because `Resilient.create(C.class, ...)` can run before `C` is initialized; the array types of varargs constructors are registered too.
- **`core` initializes its background threads at run time.** The timeout watchdog, the async timeout timer and the async delay timer are started by lazy holder classes; `core` ships `META-INF/native-image/dev.resilience4cata/resilience4cata-core/native-image.properties` with `--initialize-at-run-time` for those holders, so a framework that initializes classes at build time (Quarkus does by default) never puts a started thread in the image. Create the `ResilienceRegistry` and the wrapped services at run time, not in a static initializer that runs during the image build.
- Calling the generated constructor directly (`new StockService$Resilient(registry, warehouse)`) uses no reflection at all.
- **Exception classes named in [configuration](../guides/configuration.md) are yours to register.** `resilience4cata-config` finds a class written in a key (`configs.inventory.retry.retryOn=com.acme.OutOfStockException`) with `Class.forName`, which in a native image finds only classes registered for reflection, and the library cannot register your classes. Add each one to your application's `META-INF/native-image/<group>/<artifact>/reachability-metadata.json`; otherwise the configuration fails with [R4C-CFG-003](../errors.md#r4c-cfg-003), whose message shows the entry to add. Classes named in annotations need nothing (the generated code names them as `.class` literals). `resilience4cata.properties` reaches the image by itself: Native Image includes a resource looked up by a constant name, as `ResilienceConfig.load()` does.

  ```json
  {
    "reflection": [
      {"type": "com.acme.OutOfStockException"}
    ]
  }
  ```

The metadata uses the single-file format of GraalVM for JDK 23 and later (see [Reachability Metadata](https://www.graalvm.org/latest/reference-manual/native-image/metadata/)). With an older GraalVM, register each `…$Resilient` class with its public constructors in your own `reflect-config.json`. The project's CI builds native images of four applications and runs their tests inside them: a plain Java application with no framework (`native/java` in the repository: `Resilient.of` and `Resilient.create`, configuration from `resilience4cata.properties`, every policy, `CompletableFuture`, `Mono` and `Flux` methods and a `Pipeline`), and applications of the [Spring Boot](../guides/spring-testing.md#aot), [Micronaut](../guides/micronaut-testing.md#native) and [Quarkus](../guides/quarkus-testing.md#native) integrations.

## Troubleshooting

- [`R4C-RT-003`](../errors.md#r4c-rt-003): no generated class. The processor did not run on the type, or the type has no resilience annotation. The same mistake is [R4C-SPR-006](../errors.md#r4c-spr-006) in Spring Boot, [R4C-MN-007](../errors.md#r4c-mn-007) in Micronaut (annotated classes) and [R4C-QK-008](../errors.md#r4c-qk-008) in Quarkus (at build time).
- [`R4C-RT-004`](../errors.md#r4c-rt-004): `core` and `processor` have different versions. Use the BOM.
- [`R4C-RT-005`](../errors.md#r4c-rt-005): a named module does not export the package to `dev.resilience4cata.core`.
- Compile errors start with a code such as `[R4C-ATR-001]`; each one has a section with a wrong example and the fix in the [error reference](../errors.md).
- More symptoms and fixes: [troubleshooting](../guides/troubleshooting.md).
