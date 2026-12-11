# Quarkus: 指标与健康检查

Quarkus 从注册表得到什么：指标、健康检查和每个实例的视图。

## 指标和健康检查 :id=observability

- **指标**：有 `quarkus-micrometer`（以及 `quarkus-micrometer-registry-prometheus` 这样的注册表）和 `resilience4cata-micrometer` 时，[Micrometer meter](micrometer.md) 会自动注册并出现在 `/q/metrics` 上。没有 Micrometer 但有 `quarkus-opentelemetry` 和 `resilience4cata-opentelemetry` 时，改为注册 [OpenTelemetry 指标](opentelemetry.md)（两者都存在时优先使用 Micrometer，与 SmallRye Fault Tolerance 的做法相同）。成功的调用不发布事件，因此没有开销。
- **健康检查**：有 `quarkus-smallrye-health` 时，`resilience4cata` 就绪检查（`/q/health/ready`）报告每个熔断器的状态和失败率。熔断器打开时它仍保持 **UP**：打开的熔断器是应用在保护自己免受失败依赖的影响，而不是把它移出负载均衡的理由。把应该让它变为 DOWN 的熔断器列在 `quarkus.resilience4cata.health.down-when-open` 中（`*` 表示全部）。
- 没有 HTTP 端点（在 dev 模式下有 [Dev UI 卡片](#dev-ui)）：如果你想暴露，`registry.snapshot().toMap()` 包含了一切，`ResilienceEvents` 则包含[事件历史](#dev-ui)。

## Dev UI :id=dev-ui

在 dev 模式下（`quarkus dev` 或 `./gradlew quarkusDev`），`/q/dev-ui` 上的 Dev UI 有一张 resilience4cata 卡片。它的 *Policies* 页面列出注册表到目前为止创建的每个策略实例，在页面可见时每两秒刷新一次：

| 策略 | 页面显示的内容 |
|---|---|
| 熔断器 | 状态、失败率和慢调用率、窗口中的调用（失败的、慢的） |
| 舱壁隔离 | 并发调用与最大值的对比、等待中的调用 |
| 限流器 | 可用许可与每周期许可数的对比 |
| 自适应限流 | 算法、当前限制及其边界、进行中的调用、最近一个窗口的延迟和长期延迟 |
| 重试、对冲请求 | 最大尝试次数（及延迟），设置了预算时还有预算的调用数以及允许的重试或对冲请求数 |
| 超时 | 超时时间 |

大多数实例在第一次调用其方法时创建（带注解类的实例在创建 bean 时创建），因此策略在被使用之后才会出现。尚无意义的值，例如达到 `minimumCalls` 之前的失败率，显示为短横线。

该页面还可以强制打开、禁用或重置熔断器，与 `registry.circuitBreaker(id)` 的作用相同：便于查看依赖宕机时应用的表现。卡片上的 *Guide* 链接会打开本节。

当 `quarkus.resilience4cata.events.buffer-size` 大于 0 时（从 1.4.0 起），卡片的 *Events* 页面列出每个实例最近的事件，最新的在前：时间、实例、事件类型（`Retry.Retrying`、`CircuitBreaker.StateTransition`、…）、其字段及其失败。默认值 0 不保留任何事件，因为历史会让每次拒绝、重试和降级都分配其事件，并保留事件携带的失败（[开销与内存](observability.md#history)）；只在 dev 模式下设置它：

```properties
%dev.quarkus.resilience4cata.events.buffer-size=50
```

历史是一个 bean，即 `ResilienceEvents`，其 `history()` 是 [`EventHistory`](observability.md#history)，大小为 0 时为 `null`：在其他模式下，注入它即可从你自己的端点提供这些事件。如果你有自己的 `ResilienceRegistry` producer，请在其上注册 `history()`（`.listen(ResilienceEvent.class, history)`）：否则页面会是空的，并且启动时会记录一条警告。

这一切在 dev 模式之外都不存在：添加卡片及其 JsonRPC 服务的构建步骤只在本地开发时运行，因此测试或生产构建中两者都没有。
