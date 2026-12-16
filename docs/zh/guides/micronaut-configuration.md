# Micronaut: 配置

Micronaut 从哪里读取策略的设置、定制注册表的 Bean，以及关闭某些部分的开关。

## 配置 :id=configuration

策略读取应用配置中 `resilience4cata` 下的内容，键与[配置参考](../reference/configuration.md)中的相同，可用 kebab-case 或 camelCase：

<!-- snippet: micronaut-yaml -->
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
    '"dev.resilience4cata.micronaut.guide.StockClient#available(java.lang.String)"':
      timeout.value: 3s
```

- 包含字母、数字、`_` 和 `-` 以外字符的**实例 id**（派生的 `<type>#<method>(<parameter types>)`）中有点号，Micronaut 会把它解读为嵌套：请如上所示在 YAML 键中把 id 写在双引号内（`'"com.acme.StockClient#available(java.lang.String)"'`），或者为策略指定一个 `name`。
- **列表**（`retry-on`、`abort-on`、`record-on`、`ignore-on`）可以是 YAML 列表，也可以是以逗号分隔的值。
- **占位符**（`${…}`）会被解析。
- **优先级遵循 Micronaut 的规则**：命令行高于系统属性，高于环境变量，高于 `application-<environment>.yml`，高于 `application.yml`。环境变量使用 `resilience4cata-config` 的 [`R4C_` 或 `RESILIENCE4CATA_` 名称](configuration.md)，按原样读取，而不经过 Micronaut 的映射。类路径上的 `resilience4cata.properties` 文件仍然会被读取，优先级低于以上所有来源。
- **环境**：Micronaut 的环境（`application-prod.yml`）是自然的方式；resilience4cata 自己的 `profiles.<name>.*` 键也仍然有效，二者相互独立。
- 与 resilience4cata 的其他所有地方一样，配置在启动时读取一次：没有刷新，bean 也不是 `@Refreshable`。

**启动时校验。** 配置和注册表都是 `@Context` bean，因此未知的键或错误的值会阻止启动，并一次列出所有问题，指明设置它的文件（Micronaut 不保留行号）：

```text
Bean definition [dev.resilience4cata.config.ResilienceConfig] could not be loaded: Error instantiating bean of type [dev.resilience4cata.config.ResilienceConfig]

Message: Invalid resilience4cata configuration (2 problems):
  [R4C-CFG-001] unknown key 'resilience4cata.defaults.retry.max-atempts' (application.yml): ... Did you mean 'resilience4cata.defaults.retry.max-attempts'?
  [R4C-CFG-002] invalid value 'soon' for 'resilience4cata.defaults.retry.delay' (application.yml): ...
```

启动时，每个 `resilience4cata.instances.<id>.*` 键都必须匹配一个策略实例（[`R4C-CFG-013`](../errors.md#r4c-cfg-013)）。Micronaut 默认延迟创建单例，因此此时大多数 bean 的实例还不存在：未匹配的键只会被记录为警告，这可能是误报。当上下文急切地创建单例时（`eagerInitSingletons(true)`），单例的实例已经存在，未匹配的键会阻止启动，除非应用中有不是单例的受保护 bean（`@Prototype`、`@Refreshable`、请求作用域），它们的实例在创建时才出现：这种情况下仍然只是警告。`resilience4cata.micronaut.verify-instances`（`fail`、`warn`、`off`）会覆盖以上所有行为。

## 自定义注册表 :id=beans

以 Micronaut 的方式自定义注册表构建器，即使用 `BeanCreatedEventListener`，例如在代码中定义一个命名配置：

<!-- snippet: micronaut-customizer -->
```java
@Singleton
BeanCreatedEventListener<ResilienceRegistry.Builder> slowBackends() {
    return event -> event.getBean().retry("slow", retry -> retry.maxAttempts(5).delay(Duration.ofSeconds(1)));
}
```

监听器按 `@Order` 运行，并且在配置之前运行，因此配置胜出：上面的 `configs.slow.retry.delay` 覆盖监听器的延迟，并保留其 `maxAttempts`。`defaults.<policy>.*` 键会替换监听器为该策略设置的 `<policy>Defaults(...)`。

每个 `EventListener` bean 都按其泛型签名中的事件类型注册（原始类型的监听器接收所有事件）：

<!-- snippet: micronaut-listener -->
```java
@Singleton
EventListener<CircuitBreakerEvent.StateTransition> breakerAlerts(Alerts alerts) {
    return transition -> alerts.send(transition.id() + " is now " + transition.to());
}
```

监听器在引起事件的线程上运行（[事件](observability.md#events)）。监听器 bean 不得依赖受保护的 bean：注册表需要监听器，而受保护的 bean 需要注册表。

`Ticker` bean（testkit 的 `ManualClock`）会成为注册表的时钟。若要自己构建注册表，请声明一个带有 `@Replaces(ResilienceRegistry.class)` 的 bean；`ResilienceConfig` bean 仍然存在，可通过 `config.applyTo(builder)` 应用配置。

## 开关 :id=switches

| 属性 | 默认值 | 作用 |
|---|---|---|
| `resilience4cata.micronaut.verify-instances` | `warn`（急切创建单例时为 `fail`） | 对启动时不匹配任何实例的实例键采取 `fail`、`warn` 或 `off` |
| `resilience4cata.micronaut.exclude` | 空 | 不予处理的 bean 的全限定类名：不包装，也不检查 R4C-MN-004 和 R4C-MN-005。与 Spring 和 Quarkus 的 `exclude` 不同，当注解类使用 `-Ar4c.inject=micronaut` 编译时，它无法阻止该类被其生成的子类替换（Micronaut 在读取配置之前就选定了 bean 定义）。若要在所有框架中让某个类不带策略运行，请关闭这些策略：`resilience4cata.instances.<id>.<policy>.enabled=false` |
| `resilience4cata.micronaut.allow-retry-inside-transaction` | `false` | 允许在注解类的事务方法上使用 `@Retry`/`@Hedge`（所有尝试共用一个事务），而不是以 R4C-MN-005 失败 |
| `resilience4cata.micronaut.allow-missing-processor` | `false` | 为没有生成子类的注解类创建 bean（其策略不会运行），而不是以 R4C-MN-007 失败 |
| `resilience4cata.micronaut.health.enabled` | `true` | 健康指示器 |
| `resilience4cata.micronaut.health.down-when-open` | 空 | 打开时使健康状态变为 DOWN 的熔断器 id（或 `*`） |
| `resilience4cata.micronaut.metrics.enabled` | `true` | 注册 Micrometer meter |
| `resilience4cata.micronaut.context-propagation.enabled` | `true` | 把 Micronaut 的 `PropagatedContext` 带入策略在另一个线程上启动的工作（[上下文](async.md#context-frameworks)） *从 1.4.0 起。* |
