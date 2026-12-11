# Spring Boot: tests and native images

How to test protected beans in Spring Boot, and how to build a native image.

## Tests :id=testing

Declare a `ManualClock` bean: retry pauses, bulkhead and rate limiter waits and timeouts follow it, so a test
never sleeps ([testing guide](testing.md)).

<!-- snippet: spring-test -->
```java
@TestConfiguration
static class TestClock {

    @Bean
    ManualClock clock() {
        return new ManualClock(); // retry pauses, waits and timeouts follow it instead of the system clock
    }
}

@Autowired
OrderService orders;

@Autowired
ManualClock clock;

@Autowired
OrderRepository repository; // fails the first loads it is told to

@Test
void retriesWithoutSleeping() {
    repository.failures.set(2);

    assertThat(orders.find("42")).isEqualTo(new Order("42"));
    assertThat(clock.elapsed()).isPositive(); // the two pauses, taken on the manual clock
}
```

Test doubles of protected beans:

- `@MockitoBean` replaces the bean with the bare mock, without the policies, for an annotated interface or class.
- `@MockitoSpyBean` on an annotated interface injects the bare spy too, so `verify(spy)` works; on an annotated
  class the spy keeps the policies.
- A test context shared by several test classes shares one registry, so an open breaker stays open across them:
  reset it with `registry.circuitBreaker(id).reset()`, or use `@DirtiesContext`.

## AOT and native images :id=aot

Spring AOT (the processing step of a native image build, or of an AOT-optimized JVM application) works:

- the swap of annotated classes happens while the bean definitions are processed, so the generated code calls
  `new OrderService$Resilient(...)` directly, and the post-processor that swapped them is left out of the
  optimized context;
- interface beans are still wrapped at run time with `Resilient.of`, which finds `StockClient$Resilient` by
  name. The annotation processor writes GraalVM reachability metadata for every generated class
  (`META-INF/native-image/dev.resilience4cata.generated/…`), so no Spring runtime hints are needed;
- properties are read at run time, but conditions are fixed at build time, as everywhere in Spring AOT:
  `resilience4cata.spring.metrics.enabled`, `management.health.resilience4cata.enabled`, the endpoint's
  exposure, and `resilience4cata.spring.exclude` for annotated classes.

Spring Boot 4 needs GraalVM 25 or newer for native images. The project's CI builds a native image of a small
application (an annotated class, a wrapped interface with a fallback, YAML configuration, Actuator's health, metrics
and the resilience4cata endpoint over Tomcat, and `Mono` and `Flux` methods of both styles served by Spring MVC) with
Spring Boot's and GraalVM's Gradle plugins, and runs its tests inside the image.

> [!MEASURED]
> In that application's native image, resilience4cata adds 1.9 MB of image, 11 ms of startup (78 ms against 67 ms
> to the first answered request) and 9–11 MB of RSS ([Native image footprint](../benchmarks.md#native-footprint)).
