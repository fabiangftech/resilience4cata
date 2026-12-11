# Micronaut: 测试与原生镜像

如何在 Micronaut 中测试受保护的 Bean，以及如何构建原生镜像。

## 测试 :id=testing

为测试上下文提供一个 `ManualClock` bean：重试暂停、舱壁和限流器的等待以及超时都跟随它，因此测试永远不会休眠（[测试指南](testing.md)）。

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

测试类带有 `@MicronautTest` 注解（来自 `micronaut-test-junit5`）。

## 原生镜像 :id=native

对于 resilience4cata 无需添加任何内容：

- 注解处理器为每个生成的类写出 GraalVM 可达性元数据（`META-INF/native-image/dev.resilience4cata.generated/…`），这覆盖了 `@ResilientBean` bean 所用的 `Resilient.of`；
- 使用 `-Ar4c.inject=micronaut` 时，Micronaut 自己的 bean 定义会创建生成的子类，无需反射；
- 端点提供 `ResilienceSnapshot.toMap()`，core 构建它时不使用反射。

项目的 CI 使用 GraalVM 的 Gradle 插件和 Micronaut 的 `micronaut-graal` 注解处理器，为一个小型应用（一个注解类、一个带降级的 `@ResilientBean` 接口、YAML 配置、健康检查、Micrometer 指标、通过 Netty 提供的端点，以及两种风格的 `Mono` 和 `Flux` 方法）构建 GraalVM 25 原生镜像，并在镜像内运行其测试。请使用 Micronaut 的 Gradle 或 Maven 插件构建你的镜像，它们也会把 `application.yml` 放入镜像。外部配置中指定的异常类（`retry-on: com.acme.Busy`）是按名称加载的：请改为在注解中指定它们，或为它们注册反射。事务内重试检查（`R4C-MN-005`）读取 class 文件，因此原生镜像会跳过它：它在 JVM 构建和测试中运行。原生镜像中的服务器发送事件需要一个 Netty 元数据所缺少的反射条目，这与 resilience4cata 无关：在应用注册该类的已声明方法（其 `reachability-metadata.json` 中的 `"allDeclaredMethods": true`）之前，第一个分块响应以 `Can't find '[touch]' in io.netty.util.ReferenceCountUtil` 失败。

> [!MEASURED]
> 在该应用的原生镜像中，resilience4cata 使镜像增加 1.9 MB，启动时间增加 5 ms（到第一个被应答的请求为 32 ms 对比 27 ms），RSS 增加 3–5 MB（[原生镜像占用](../benchmarks.md#native-footprint)）。
