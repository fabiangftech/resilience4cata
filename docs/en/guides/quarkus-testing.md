# Quarkus: tests and native images

How to test protected beans in Quarkus, and how to build a native image.

## Tests :id=testing

Produce a `ManualClock` bean in your test sources: retry pauses, bulkhead and rate limiter waits and timeouts follow
it, so a test never sleeps ([testing guide](testing.md)).

<!-- snippet: quarkus-test-clock -->
```java
@Singleton
public class TestClock {

    @Produces
    @Singleton
    ManualClock clock() {
        return new ManualClock(); // retry pauses, waits and timeouts follow it instead of the system clock
    }
}
```

<!-- snippet: quarkus-test -->
```java
@Inject
OrderService orders;

@Inject
ManualClock clock;

@Inject
OrderRepository repository; // fails the first loads it is told to

@Test
void retriesWithoutSleeping() {
    repository.failNext(2);
    long before = clock.elapsed().toNanos();

    assertThat(orders.find("42")).isEqualTo(new Order("42"));
    assertThat(clock.elapsed().toNanos()).isGreaterThan(before); // the two pauses, on the manual clock
}
```

A normal-scoped bean is injected as a client proxy: read and change its state through methods, never through its
fields.

## Native images :id=native

The processor writes GraalVM reachability metadata for every generated class, and `core` initializes its
background threads at run time, so a native build (`-Dquarkus.native.enabled=true`) needs no extra configuration:
annotated classes are instantiated by ArC's generated code, interface wrappers by `Resilient.of`, which finds them
through that metadata. Configuration is read at run time. The project's CI builds this guide's application as a
native image (Mandrel, Quarkus's GraalVM distribution, for JDK 25) and tests it over HTTP: an annotated class, interface and REST client wrappers,
the readiness check, the metrics, and `Mono` and `Flux` methods served through `Uni` and `Multi`
([reactive beans](quarkus-beans.md#reactive)).
