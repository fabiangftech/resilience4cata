# Spring Boot: 测试与原生镜像

如何在 Spring Boot 中测试受保护的 Bean，以及如何构建原生镜像。

## 测试 :id=testing

声明一个 `ManualClock` bean：重试暂停、舱壁隔离和限流器的等待以及超时都会跟随它，因此测试从不真正睡眠（[测试指南](testing.md)）。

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

受保护 bean 的测试替身：

- `@MockitoBean` 用纯粹的 mock 替换 bean，不带策略，适用于带注解的接口或类。
- 带注解接口上的 `@MockitoSpyBean` 同样注入纯粹的 spy，因此 `verify(spy)` 可以工作；在带注解的类上，spy 保留策略。
- 被多个测试类共享的测试 context 共享同一个注册表，因此打开的熔断器在它们之间保持打开：用 `registry.circuitBreaker(id).reset()` 重置它，或者使用 `@DirtiesContext`。

## AOT 和原生镜像 :id=aot

Spring AOT（原生镜像构建或 AOT 优化的 JVM 应用的处理步骤）可以工作：

- 带注解类的替换发生在处理 bean 定义时，因此生成的代码直接调用 `new OrderService$Resilient(...)`，执行替换的后处理器会被排除在优化后的 context 之外；
- 接口 bean 仍然在运行时用 `Resilient.of` 包装，它按名称找到 `StockClient$Resilient`。注解处理器为每个生成类写出 GraalVM 可达性元数据（`META-INF/native-image/dev.resilience4cata.generated/…`），因此不需要 Spring 运行时 hint；
- 属性在运行时读取，但条件在构建时就固定了，与 Spring AOT 中的其他地方一样：`resilience4cata.spring.metrics.enabled`、`management.health.resilience4cata.enabled`、端点的暴露，以及针对带注解类的 `resilience4cata.spring.exclude`。

Spring Boot 4 的原生镜像需要 GraalVM 25 或更新版本。本项目的 CI 使用 Spring Boot 和 GraalVM 的 Gradle 插件为一个小应用构建原生镜像（一个带注解的类、一个带降级的包装接口、YAML 配置、Actuator 的健康检查、指标以及通过 Tomcat 提供的 resilience4cata 端点，还有由 Spring MVC 提供的两种风格的 `Mono` 和 `Flux` 方法），并在镜像内运行它的测试。

> [!MEASURED]
> 在该应用的原生镜像中，resilience4cata 增加了 1.9 MB 的镜像大小、11 ms 的启动时间（到第一个被应答的请求为 78 ms 对 67 ms）以及 9–11 MB 的 RSS（[原生镜像占用](../benchmarks.md#native-footprint)）。
