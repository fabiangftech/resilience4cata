# Micronaut: tests and native images

How to test protected beans in Micronaut, and how to build a native image.

## Tests :id=testing

Give the test context a `ManualClock` bean: retry pauses, bulkhead and rate limiter waits and timeouts follow it,
so a test never sleeps ([testing guide](testing.md)).

<!-- snippet: micronaut-test-clock -->
```java
@Factory
public class Clocks {

    @Singleton
    ManualClock manualClock() {
        return new ManualClock(); // retry pauses, waits and timeouts follow it instead of the system clock
    }
}
```

<!-- snippet: micronaut-test -->
```java
@Inject
OrderService orders;

@Inject
ManualClock clock; // the @Factory above, in src/test

@Inject
OrderRepository repository; // fails the first loads it is told to

@Test
void retriesWithoutSleeping() {
    repository.failures.set(2);

    assertThat(orders.find("42")).isEqualTo(new Order("42"));
    assertThat(clock.elapsed()).isPositive(); // the two pauses, taken on the manual clock
}
```

The test class is annotated `@MicronautTest` (from `micronaut-test-junit5`).

## Native images :id=native

Nothing to add for resilience4cata:

- the annotation processor writes GraalVM reachability metadata for every generated class
  (`META-INF/native-image/dev.resilience4cata.generated/…`), which covers `Resilient.of` for `@ResilientBean`
  beans;
- with `-Ar4c.inject=micronaut`, Micronaut's own bean definitions create the generated subclasses, without
  reflection;
- the endpoint serves `ResilienceSnapshot.toMap()`, which core builds without reflection.

The project's CI builds a GraalVM 25 native image of a small application (an annotated class, an `@ResilientBean`
interface with a fallback, YAML configuration, health, Micrometer metrics and the endpoint over Netty, and `Mono` and
`Flux` methods of both styles) with GraalVM's Gradle plugin and Micronaut's `micronaut-graal` annotation processor,
and runs its tests inside the image. Build yours with Micronaut's Gradle or Maven plugin, which also puts
`application.yml` in the image. Exception classes named in external configuration (`retry-on: com.acme.Busy`) are
loaded by name: name them in the annotations instead, or register them for reflection. The
retry-inside-transaction check (`R4C-MN-005`) reads class files, so a native image skips it: it runs in the JVM
build and tests. Server-sent events in a native image need one reflection entry that Netty's metadata lacks, unrelated
to resilience4cata: the first chunked response failed with `Can't find '[touch]' in io.netty.util.ReferenceCountUtil`
until the application registered that class's declared methods (`"allDeclaredMethods": true` in its
`reachability-metadata.json`).

> [!MEASURED]
> In that application's native image, resilience4cata adds 1.9 MB of image, 5 ms of startup (32 ms against 27 ms to
> the first answered request) and 3–5 MB of RSS ([Native image footprint](../benchmarks.md#native-footprint)).
