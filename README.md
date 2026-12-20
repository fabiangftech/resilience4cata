# resilience4cata

[![Maven Central](https://img.shields.io/maven-central/v/dev.resilience4cata/resilience4cata-core?label=Maven%20Central)](https://central.sonatype.com/namespace/dev.resilience4cata) [![build](https://github.com/fabiangftech/resilience4cata/actions/workflows/build.yml/badge.svg?branch=main)](https://github.com/fabiangftech/resilience4cata/actions/workflows/build.yml) [![Quality gate status](https://sonarcloud.io/api/project_badges/measure?project=fabiangftech_resilience4cata&metric=alert_status)](https://sonarcloud.io/summary/new_code?id=fabiangftech_resilience4cata) [![Coverage](https://sonarcloud.io/api/project_badges/measure?project=fabiangftech_resilience4cata&metric=coverage)](https://sonarcloud.io/summary/new_code?id=fabiangftech_resilience4cata) [![License](https://img.shields.io/badge/license-Apache%202.0-blue)](LICENSE) [![Sponsor](https://img.shields.io/badge/sponsor-%E2%9D%A4-db61a2?logo=githubsponsors)](https://github.com/sponsors/fabiangftech)

**Resilience annotations for plain Java 21+, with no Spring, CDI, AspectJ or agents.** Annotate a method with `@Retry`, `@CircuitBreaker`, `@Timeout`… and an annotation processor generates plain Java at compile time. No proxies, no reflection: a few nanoseconds per call and no allocation on the sync success path.

- **Policies:** retry, hedge, circuit breaker, rate limiter, adaptive limit, timeout, bulkhead, fallback.
- **Call styles:** sync, `CompletionStage`, Reactor `Mono`/`Flux`; on interfaces or on annotated classes.
- **Checked when you compile:** a wrong attribute, a fallback with the wrong signature or an impossible combination fails the build, with an `R4C-…` code that links to the fix.
- **Configuration:** named configs and bundles of annotations, overrides from properties, environment variables or system properties, without recompiling.
- **Observability:** events, snapshots, Micrometer and OpenTelemetry metrics, health checks and management endpoints.
- **Testing:** a `testkit` with a manual clock, so retries, timeouts and open breakers are tested without sleeping.
- **Frameworks:** works on its own, and integrates with Spring Boot 4 and 3.5, Micronaut 5 and 4.10, and Quarkus 3.40+ and 4, including GraalVM native images.

Status: **1.3.0** on Maven Central, stable since 1.0.0: within 1.x the API, the generated code and the configuration stay compatible, and the build checks it on every change ([compatibility](docs/en/reference/compatibility.md)). 1.4.0 is in progress ([changelog](docs/en/changelog.md#unreleased), [roadmap](docs/en/roadmap.md)). Docs: **[resilience4cata.dev](https://resilience4cata.dev)**, in English, [Spanish](https://resilience4cata.dev/es/), [Portuguese](https://resilience4cata.dev/pt/) and [Chinese](https://resilience4cata.dev/zh/).

## Install

The library plus the annotation processor (required; only on the processor path).

Gradle:

```groovy
dependencies {
    implementation 'dev.resilience4cata:resilience4cata-all:1.3.0'
    annotationProcessor 'dev.resilience4cata:resilience4cata-processor:1.3.0'
}
```

Maven:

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

Kotlin DSL, the BOM, JPMS and Lombok/MapStruct: [installation](docs/en/start/installation.md).

| Framework | Module | Guide |
|---|---|---|
| Spring Boot 4.1 | `resilience4cata-spring` | [Spring Boot](docs/en/guides/spring.md) |
| Spring Boot 3.5 | `resilience4cata-spring-boot3` | [Spring Boot 3](docs/en/guides/spring.md#spring-boot-3) |
| Micronaut 5.2 (Java 25) | `resilience4cata-micronaut` | [Micronaut](docs/en/guides/micronaut.md) |
| Micronaut 4.10 | `resilience4cata-micronaut4` | [Micronaut 4](docs/en/guides/micronaut.md#micronaut-4) |
| Quarkus 3.40+ and 4 | `resilience4cata-quarkus` | [Quarkus](docs/en/guides/quarkus.md) |
| Project Reactor | `resilience4cata-reactor` | [Reactor](docs/en/guides/reactor.md) |

## Example

```java
public interface PriceClient {

    @Retry(maxAttempts = 3, delay = "100ms")
    @CircuitBreaker(name = "prices")
    @Timeout("2s")
    @Fallback(method = "unknownPrice")
    BigDecimal price(String sku) throws IOException;

    default BigDecimal unknownPrice(String sku, Exception failure) {
        return BigDecimal.ZERO;
    }
}
```

```java
ResilienceRegistry registry = ResilienceRegistry.builder().build();
PriceClient prices = Resilient.of(PriceClient.class, new HttpPriceClient(), registry);

BigDecimal price = prices.price("sku-1");   // retried, timed out after 2 s, guarded by the "prices" breaker
```

The processor generates `PriceClient$Resilient`; a wrong attribute or fallback signature fails the compilation. Annotated classes work too (`Resilient.create(...)`), and then self-calls are protected as well. Full walkthrough: [quickstart](docs/en/start/quickstart.md); what the generated code looks like: [how it works](docs/en/start/how-it-works.md).

## Performance

JMH against Resilience4j 2.4.0 with equivalent configuration, AWS `c7g.xlarge` (Graviton3), Corretto 21, average time and allocation per call:

| Scenario | Threads | resilience4cata | Resilience4j |
|---|---:|---:|---:|
| Retry, first attempt succeeds | 1 | **1.4 ns**, 0 B | 22.9 ns, 0 B |
| Circuit breaker, all calls succeed | 1 | **1.9 ns**, 0 B | 89.9 ns, 0 B |
| Circuit breaker, all calls succeed | 4 | **1.9 ns**, 0 B | 850 ns, 2 B |
| Circuit breaker, 1 in 10 fails | 4 | **278 ns**, 0 B | 940 ns, 2 B |
| Sync timeout | 1 | **23.6 ns**, 0 B | 8908 ns, 183 B |
| Bulkhead with free slots | 1 | **17.3 ns**, 0 B | 20.1 ns, 0 B |

Method, fairness adjustments and every result: [benchmarks](docs/en/benchmarks.md#release-candidate) (the failing breaker row: [failure rates](docs/en/benchmarks.md#failure-rates)). Also measured: [percentiles under contention](docs/en/benchmarks.md#percentiles), [services under a CPU limit](docs/en/benchmarks.md#cpu-limit) and what the library adds to a [GraalVM native image](docs/en/benchmarks.md#native-footprint) (+1.9 MB of image, +11 ms of startup on Spring Boot, +5 ms on Micronaut). Speed is measured on ARM so far (Graviton3, Apple M1), not yet on x86.

These are nanoseconds per call. In an HTTP service whose protected call never leaves the process (an in-memory lookup), resilience4cata's CPU per request stayed within run-to-run noise of the same service without resilience, in all four frameworks. Resilience4j cost 54 to 103 % more. In Spring Boot it also sustained 30 000 requests per second, where the others reached the load generator's limit of 46 000, and its p99 was 0.76 to 0.86 ms against 0.29 to 0.31 ms ([the cheap protected call](docs/en/benchmarks.md#http-cheap-call)). In a Spring Boot service behind a healthy downstream that answers in 2 ms, at 2 000 requests per second, resilience4cata used 26 to 40 % less CPU per request than Resilience4j's Spring Boot integration and allocated 18 to 21 % less (runs A and B). Its p99 was 2.57 ms against 2.84 ms (run A). The reason is Resilience4j's `@TimeLimiter`, which runs each call on a future of its own. Micronaut shows the same, with a smaller gap (17 to 27 % less CPU per request). With Resilience4j's core API, in plain Java and in Quarkus, the per-call gap stays within run-to-run noise. Method and every result: [HTTP load test](docs/en/benchmarks.md#http-load-test).

CI fails a pull request if a sync success or rejection path starts allocating, and runs the concurrency tests (jcstress) on both x86 and ARM after every merge ([why both](docs/en/blog/jcstress-on-arm-and-x86.md)).

## Documentation

- [Quickstart](docs/en/start/quickstart.md) and [how it works](docs/en/start/how-it-works.md)
- [Policies](docs/en/policies/README.md): every annotation, attribute and default
- [Configuration](docs/en/guides/configuration.md): properties, environment variables, system properties
- [Observability](docs/en/guides/observability.md) and [testing](docs/en/guides/testing.md)
- [Migrating from Resilience4j](docs/en/migrate/from-resilience4j.md): every annotation, property and endpoint, side by side
- [Errors](docs/en/errors.md): every `R4C-…` code with the fix
- [Design decisions](docs/en/design.md) and [architecture](docs/en/architecture.md)

## Contributing

Questions and ideas go to [GitHub Discussions](https://github.com/fabiangftech/resilience4cata/discussions), bugs to the [issues](https://github.com/fabiangftech/resilience4cata/issues), and security problems to a [private vulnerability report](https://github.com/fabiangftech/resilience4cata/security/advisories/new). Pull requests are welcome: [CONTRIBUTING.md](CONTRIBUTING.md) explains how to build, test and measure a change.

`./gradlew build` (JDK 17+, compiles with a Java 21 toolchain). `./gradlew publishToMavenLocal` installs the artifacts locally. `./gradlew :site:serve` previews the docs site.

## Sponsor

resilience4cata is free and open source, under the Apache License 2.0. If your company relies on it, or you would like to see it grow, you can support it through [GitHub Sponsors](https://github.com/sponsors/fabiangftech). Sponsorship pays for the time it takes to maintain the library, answer issues and keep up with new releases of Java, Spring Boot, Micronaut and Quarkus, and for the cloud machines the benchmarks run on.

Using resilience4cata in production? A line in [Discussions](https://github.com/fabiangftech/resilience4cata/discussions) helps too: knowing who depends on it shapes what comes next.

## License

[Apache License 2.0](LICENSE).
