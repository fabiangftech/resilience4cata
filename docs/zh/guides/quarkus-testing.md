# Quarkus: 测试与原生镜像

如何在 Quarkus 中测试受保护的 Bean，以及如何构建原生镜像。

## 测试 :id=testing

在测试源码中产生一个 `ManualClock` bean：重试暂停、舱壁隔离和限流器的等待以及超时都会跟随它，因此测试从不真正睡眠（[测试指南](testing.md)）。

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

normal-scoped bean 以客户端代理的形式注入：请通过方法读取和修改它的状态，永远不要通过它的字段。

## 原生镜像 :id=native

注解处理器为每个生成类写出 GraalVM 可达性元数据，并且 `core` 在运行时初始化它的后台线程，因此原生构建（`-Dquarkus.native.enabled=true`）不需要额外配置：带注解的类由 ArC 生成的代码实例化，接口包装器由 `Resilient.of` 实例化，它通过这些元数据找到它们。配置在运行时读取。本项目的 CI 把本指南的应用构建为原生镜像（Mandrel，即 Quarkus 的 GraalVM 发行版，for JDK 25），并通过 HTTP 进行测试：一个带注解的类、接口和 REST 客户端包装器、就绪检查、指标，以及通过 `Uni` 和 `Multi` 提供的 `Mono` 和 `Flux` 方法（[响应式 bean](quarkus-beans.md#reactive)）。
