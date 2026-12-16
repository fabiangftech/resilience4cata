# Quarkus: 配置

Quarkus 从哪里读取策略的设置、定制注册表的 Bean，以及关闭某些部分的开关。

## 配置 :id=configuration

策略读取应用 `resilience4cata.`（或 `r4c.`）下的配置，使用[配置参考](../reference/configuration.md)中的键，camelCase 或 kebab-case 均可：

<!-- snippet: quarkus-properties -->
```properties
resilience4cata.defaults.retry.delay=50ms
resilience4cata.defaults.circuit-breaker.minimum-calls=20
resilience4cata.configs.slow.retry.delay=500ms
resilience4cata.instances.orders.circuit-breaker.failure-rate-threshold=25
resilience4cata.instances."dev.resilience4cata.quarkus.guide.PaymentsGateway#charge(java.lang.String,long)".timeout.value=3s
%dev.resilience4cata.defaults.retry.max-attempts=2
```

- 值来自 SmallRye Config，因此每个 Quarkus 来源都可以使用：`application.properties`、YAML（`quarkus-config-yaml`）、`.env`、系统属性、`-D` 以及表达式（`${…}`）。
- **Profile 遵循 Quarkus**：`%dev.`、`%test.`、`%prod.` 以及你自己的。resilience4cata 自己的 `profiles.<name>.*` 键也继续有效。
- **优先级遵循 Quarkus**：系统属性高于环境变量，环境变量高于 `application.properties`。环境变量使用 `resilience4cata-config` 的 [`R4C_` 或 `RESILIENCE4CATA_` 名称](configuration.md)（SmallRye 无法把它们映射回 camelCase 键）。类路径上的 `resilience4cata.properties` 文件仍然会被读取，优先级低于以上所有来源。
- 包含字母、数字、`_` 和 `-` 以外字符的**实例 id**（派生的 `<type>#<method>(<parameter types>)`）要放在双引号中，如上所示。
- 与 resilience4cata 的其他地方一样，配置只在启动时读取一次：没有重新加载。
- `quarkus.resilience4cata.` 下的键是扩展自己的[开关](#switches)。

**启动时校验。** 注册表在应用启动时创建，因此未知的键或错误的值会终止应用，并一次性列出所有问题，以及每个键被设置的文件和行号：

```text
ERROR [io.quarkus.runtime.Application] Failed to start application
dev.resilience4cata.config.ConfigException: Invalid resilience4cata configuration (1 problem):
  [R4C-CFG-001] unknown key 'resilience4cata.defaults.retry.maxAtempts' (application.properties:2). Did you mean 'resilience4cata.defaults.retry.maxAttempts'? ...
```

启动时还会把 `resilience4cata.instances.<id>.*` 键与到目前为止创建的策略实例进行核对（[`R4C-CFG-013`](../errors.md#r4c-cfg-013)）。Quarkus 延迟创建 bean，因此默认是警告（`quarkus.resilience4cata.verify-instances=warn`）：接口的包装器在启动时创建，但带注解的类只在第一次使用时创建，除非它们是 `@Startup` bean。当每个受保护的类都在启动时创建时，请设置为 `fail`。

## Customizer 和监听器 :id=beans

`ResilienceRegistryCustomizer` bean 可以调整注册表 builder，例如在代码中定义一个命名配置：

<!-- snippet: quarkus-customizer -->
```java
@Singleton
public class ResilienceSetup implements ResilienceRegistryCustomizer {

    @Override
    public void customize(ResilienceRegistry.Builder builder) {
        builder.retry("slow", retry -> retry.maxAttempts(5).delay(Duration.ofSeconds(1)));
    }
}
```

Customizer 按 `@Priority` 顺序运行，在属性之前，因此属性优先：上面的 `resilience4cata.configs.slow.retry.delay` 会覆盖 customizer 的延迟，并保留它的 `maxAttempts`。

每个 `EventListener` bean 都会按其 bean 类型中的事件类型注册（原始类型的监听器会收到所有事件）：

<!-- snippet: quarkus-listener -->
```java
@Produces
@Singleton
EventListener<CircuitBreakerEvent.StateTransition> breakerAlerts(Alerts alerts) {
    return transition -> alerts.send(transition.id() + " is now " + transition.to());
}
```

`Ticker` bean（testkit 的 `ManualClock`）会成为注册表的时钟。产生了自己的 `ResilienceRegistry` bean 的应用会替换扩展的那个（此时不会应用 customizer、监听器和指标）；`ResilienceConfig` bean 仍然存在，可以用 `config.applyTo(builder)` 构建它。

## 开关 :id=switches

| 属性 | 阶段 | 默认值 | 作用 |
|---|---|---|---|
| `quarkus.resilience4cata.beans.enabled` | 构建 | `true` | 让生成的类成为 bean（子类替换带注解的类，包装器代替接口 bean） |
| `quarkus.resilience4cata.beans.exclude` | 构建 | 空 | 不做处理的 bean 类（全限定名） |
| `quarkus.resilience4cata.allow-retry-inside-transaction` | 构建 | `false` | 允许在带注解类的 `@Transactional` 方法上使用 `@Retry`/`@Hedge`，而不是以 R4C-QK-002 失败 |
| `quarkus.resilience4cata.allow-missing-processor` | 构建 | `false` | 即使某个 bean 带有 resilience4cata 注解但没有生成类（其策略不会运行）也照常构建，而不是以 R4C-QK-008 失败 |
| `quarkus.resilience4cata.health.enabled` | 构建 | `true` | 存在 SmallRye Health 时的就绪检查 |
| `quarkus.resilience4cata.metrics.enabled` | 构建 | `true` | 把注册表绑定到 Micrometer 或 OpenTelemetry |
| `quarkus.resilience4cata.context-propagation.enabled` | 构建 | `true` | 把 OpenTelemetry 的上下文带入策略在另一个线程上启动的工作（[上下文](async.md#context-frameworks)） *从 1.4.0 起。* |
| `quarkus.resilience4cata.verify-instances` | 运行时 | `warn` | 对启动时不匹配任何东西的实例键采取 `fail`、`warn` 或 `off` |
| `quarkus.resilience4cata.health.down-when-open` | 运行时 | 空 | 打开时让就绪检查变为 DOWN 的熔断器 id（或 `*`） |
