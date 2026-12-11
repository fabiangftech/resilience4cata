# Micronaut: 指标与健康检查

Micronaut 从注册表得到什么：指标、健康检查和每个实例的视图。

## 指标、健康检查与端点 :id=management

- **指标**：当类路径上有 `resilience4cata-micrometer` 且存在 `MeterRegistry` bean（来自 `micronaut-micrometer-core`）时，[Micrometer meter](micrometer.md) 会自动注册。成功的调用不发布事件，因此没有任何开销。
- **健康检查**：使用 `micronaut-management` 时，`resilience4cata` 健康指示器会报告每个熔断器（状态、失败率和慢调用比率、窗口中的调用）。熔断器打开时它仍保持 **UP**：打开的熔断器是应用在保护自己免受故障依赖的影响，而不是重启应用或将其移出负载均衡的理由。在 `resilience4cata.micronaut.health.down-when-open` 中列出应使其变为 DOWN（半开时为 UNKNOWN）的熔断器（`*` 表示全部）。它既不是 `@Liveness` 也不是 `@Readiness`，因此只计入 `/health`。
- **端点**：`GET /resilience4cata` 以 JSON 返回 `registry.snapshot()`（[其结构](observability.md#snapshots)），`GET /resilience4cata/{instance}` 返回某一个实例 id 的策略。最近的事件是一个单独的端点（[事件历史](#events)）。与 Micronaut 自己的端点一样，它默认是敏感的：通过 `endpoints.resilience4cata.enabled` 和 `endpoints.resilience4cata.sensitive` 进行配置。
- **强制打开熔断器，或重置它**：向 `POST /resilience4cata/{instance}` 发送 `{"circuitBreaker": "force-open"}` 会调用该熔断器的 `forceOpen()`，在重置之前拒绝所有调用；发送 `{"circuitBreaker": "reset"}` 会调用它的 `reset()`，使其回到关闭状态并清空窗口。响应是变更之后该实例的快照：没有熔断器使用该 id 时返回 404，其他值返回 400。与 Micronaut `loggers` 端点的写操作一样，即使读操作不敏感，它仍然是敏感的，直到 `endpoints.resilience4cata.write-sensitive` 设为 `false`。

### 事件历史 :id=events

从 1.4.0 起，`resilience4cata.micronaut.events.buffer-size` 大于 0 时，会在一个 [`EventHistory`](observability.md#history) bean 中保留每个实例 id 最近的事件，并添加 `resilience4cataevents` 端点：`GET /resilience4cataevents` 返回所有实例的事件，`GET /resilience4cataevents/{instance}` 返回某一个实例的事件，最早的在前（没有策略使用该 id 时返回 404）。与 `resilience4cata` 端点一样，它默认是敏感的。

```yaml
resilience4cata:
  micronaut:
    events:
      buffer-size: 50
endpoints:
  resilience4cataevents:
    sensitive: false
```

每个事件都有其 `id`、`type`（`Retry.Retrying`、`CircuitBreaker.StateTransition`、…）、`time` 和字段（[JSON](observability.md#history)）。默认值 0 不保留任何东西，也没有端点，因为历史会让每次拒绝、重试和降级都分配其事件，并保留事件携带的失败（[开销与内存](observability.md#history)）。不是 0 或更大数字的值会导致启动失败（[`R4C-MN-006`](../errors.md#r4c-mn-006)）。如果应用有 `Ticker` bean，历史会使用它。基于注入的 `ResilienceRegistry.Builder` 构建的自定义注册表（`@Replaces(ResilienceRegistry.class)`）会调用它；用 `ResilienceRegistry.builder()` 构建的注册表必须注册它（`.listen(ResilienceEvent.class, history)`），否则端点会是空的，并且启动时会记录一条警告。

### OpenTelemetry :id=opentelemetry

该模块只绑定 Micrometer。若要改为导出 [OpenTelemetry 指标](opentelemetry.md)，请添加 `dev.resilience4cata:resilience4cata-opentelemetry`，并在你的 `OpenTelemetry` bean 旁边的 `@Factory` 中添加以下 bean：

<!-- snippet: micronaut-opentelemetry -->
```java
@Singleton
@Bean(preDestroy = "close")
OpenTelemetryMetrics resilienceMetrics(OpenTelemetry openTelemetry) {
    return OpenTelemetryMetrics.create(openTelemetry);
}

@Singleton
BeanCreatedEventListener<ResilienceRegistry.Builder> resilienceCounters(OpenTelemetryMetrics metrics) {
    return event -> metrics.register(event.getBean()); // the counters' listener, before the registry is built
}

@Singleton
BeanCreatedEventListener<ResilienceRegistry> resilienceGauges(OpenTelemetryMetrics metrics) {
    return event -> {
        metrics.bindTo(event.getBean()); // the gauges, read at each collection
        return event.getBean();
    };
}
```

第一个监听器在注册表构建之前把计数器的监听器注册到构建器上，第二个在注册表创建时绑定仪表（gauge），`preDestroy = "close"` 在上下文停止时移除仪表。如果类路径上同时有 Micrometer，请设置 `resilience4cata.micronaut.metrics.enabled=false`，以免事件被计数两次。
