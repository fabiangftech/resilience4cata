# Spring Boot: 配置

Spring Boot 从哪里读取策略的设置、定制注册表的 Bean，以及关闭某些部分的开关。

## 配置 :id=configuration

策略读取应用 `resilience4cata` 下的属性，使用[配置参考](../reference/configuration.md)中的键，kebab-case 或 camelCase 均可：

<!-- snippet: spring-yaml -->
```yaml
resilience4cata:
  defaults:
    retry:
      delay: 50ms
    circuit-breaker:
      minimum-calls: 20
  configs:
    slow:
      retry.delay: 500ms
  instances:
    orders:
      circuit-breaker.failure-rate-threshold: 25
    "[dev.resilience4cata.spring.guide.StockClient#available(java.lang.String)]":
      timeout.value: 3s
```

- 包含字母、数字、`_` 和 `-` 以外字符的**实例 id**（派生的 `<type>#<method>(<parameter types>)`）要放在方括号中，就像 Spring 书写 map 键那样：YAML 中为 `"[com.acme.StockClient#available(java.lang.String)]"`，`.properties` 中为 `resilience4cata.instances[com.acme.StockClient#available(java.lang.String)].timeout.value=3s`。
- **列表**（`retry-on`、`abort-on`、`record-on`、`ignore-on`）可以是 YAML 列表或逗号分隔的值。
- **占位符**（`${…}`）会被解析。
- **优先级遵循 Spring**：命令行参数和测试属性高于系统属性，系统属性高于环境变量，环境变量高于 `application-<profile>.yml`，后者高于 `application.yml`。环境变量使用 `resilience4cata-config` 的 [`R4C_` 或 `RESILIENCE4CATA_` 名称](configuration.md)。类路径上的 `resilience4cata.properties` 文件仍然会被读取，优先级低于以上所有来源。
- **Profile**：Spring 的 profile 文档（`application-prod.yml`、`spring.config.activate.on-profile`）是自然的方式；resilience4cata 自己的 `profiles.<name>.*` 键也继续有效（`resilience4cata.profiles.active: ${spring.profiles.active:}` 把两者联系起来）。
- 与 resilience4cata 的其他地方一样，配置只在启动时读取一次：没有刷新。

**启动时校验。** 未知的键或错误的值会终止启动，并一次性列出所有问题，以及它们被设置的文件和行号：

```text
***************************
APPLICATION FAILED TO START
***************************

Description:

Invalid resilience4cata configuration (1 problem):

    [R4C-CFG-001] unknown key 'resilience4cata.defaults.retry.max-atempts' (class path resource [application.yml] - 4:20). Did you mean 'resilience4cata.defaults.retry.max-attempts'? ...
```

单例创建完成后，每个 `resilience4cata.instances.<id>.*` 键都必须匹配一个策略实例，否则启动会以 [`R4C-CFG-013`](../errors.md#r4c-cfg-013) 失败。如果有延迟加载的 bean 或之后才构建的 pipeline，请设置 `resilience4cata.spring.verify-instances=warn`（在 `spring.main.lazy-initialization=true` 下的默认值）。

该模块为 `defaults` 键和下面的开关提供 Spring Boot 配置元数据，读取它的 IDE 会用它来补全和说明这些键。

## Customizer 和监听器 :id=beans

`ResilienceRegistryCustomizer` bean 可以调整注册表 builder，例如在代码中定义一个命名配置：

<!-- snippet: spring-customizer -->
```java
@Bean
ResilienceRegistryCustomizer slowBackends() {
    return builder -> builder.retry("slow", retry -> retry.maxAttempts(5).delay(Duration.ofSeconds(1)));
}
```

Customizer 按 `@Order` 运行，在属性之前，因此属性优先：上面的 `configs.slow.retry.delay` 会覆盖 customizer 的延迟，并保留它的 `maxAttempts`。`defaults.<policy>.*` 键会替换 customizer 对该策略的 `<policy>Defaults(...)`。

每个 `EventListener` bean 都会按其泛型签名中的事件类型注册（原始类型的监听器会收到所有事件）：

<!-- snippet: spring-listener -->
```java
@Bean
EventListener<CircuitBreakerEvent.StateTransition> breakerAlerts(Alerts alerts) {
    return transition -> alerts.send(transition.id() + " is now " + transition.to());
}
```

监听器在引发事件的线程上运行（[事件](observability.md#events)）。监听器 bean 不得依赖受保护的 bean：注册表需要监听器，而受保护的 bean 需要注册表。

`Ticker` bean（testkit 的 `ManualClock`）会成为注册表的时钟。定义了自己的 `ResilienceRegistry` bean 的应用会替换自动配置的那个（此时不会应用 customizer 和监听器 bean）；`ResilienceConfig` bean 仍然存在，可以用 `config.applyTo(builder)` 构建它。

## 开关 :id=switches

| 属性 | 默认值 | 作用 |
|---|---|---|
| `resilience4cata.spring.wrap` | `true` | 用包装器替换带注解接口的 bean |
| `resilience4cata.spring.exclude` | 空 | 不做处理的 bean 名称：不生成子类、不包装、不检查 |
| `resilience4cata.spring.allow-retry-inside-transaction` | `false` | 允许在带注解类的事务方法上使用 `@Retry`/`@Hedge`（所有尝试共用一个事务），而不是以 R4C-SPR-004 失败 |
| `resilience4cata.spring.allow-missing-processor` | `false` | 即使某个 bean 带有 resilience4cata 注解但没有生成类（其策略不会运行）也照常启动，而不是以 R4C-SPR-006 失败 |
| `resilience4cata.spring.verify-instances` | `fail`（延迟初始化时为 `warn`） | 对不匹配任何东西的实例键采取 `fail`、`warn` 或 `off` |
| `resilience4cata.spring.health.down-when-open` | 空 | 打开时让健康状态变为 DOWN 的熔断器 id（或 `*`） |
| `resilience4cata.spring.metrics.enabled` | `true` | 注册 Micrometer meter |
| `resilience4cata.spring.context-propagation.enabled` | `false` | 当 class path 上有 `io.micrometer:context-propagation` 时注册一个 `MicrometerContextPropagator`（[上下文](async.md#context-frameworks)） *从 1.4.0 起。* |
| `management.health.resilience4cata.enabled` | `true` | 健康指示器 |
