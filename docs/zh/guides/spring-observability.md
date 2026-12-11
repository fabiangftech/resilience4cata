# Spring Boot: 指标与健康检查

Spring Boot 从注册表得到什么：指标、健康检查和每个实例的视图。

## 指标、健康检查和端点 :id=actuator

- **指标**：当类路径上有 `resilience4cata-micrometer` 且存在一个 `MeterRegistry` bean（Spring Boot Actuator 的）时，[Micrometer meter](micrometer.md) 会自动注册。成功的调用不发布事件，因此没有开销。没有按调用的 observation（`ObservationRegistry`）：每次调用一个会在每次成功时进行内存分配并读取时钟。
- **健康检查**：`resilience4cata` 健康指示器报告每个熔断器（状态、失败率和慢调用率、窗口中的调用）。熔断器打开时它仍保持 **UP**：打开的熔断器是应用在保护自己免受失败依赖的影响，而不是重启它或把它移出负载均衡的理由。把应该让它变为 DOWN（半开时为 UNKNOWN）的熔断器列在 `resilience4cata.spring.health.down-when-open` 中（`*` 表示全部）。除非你添加它，否则它不属于 liveness 或 readiness 组。
- **端点**：`GET /actuator/resilience4cata` 以 JSON 返回 `registry.snapshot()`（[它的结构](observability.md#snapshots)），`GET /actuator/resilience4cata/{instance}` 返回一个实例 id 的策略。最近的事件是一个单独的端点（[事件历史](#events)）。像任何端点一样暴露它：`management.endpoints.web.exposure.include=health,resilience4cata`。
- **强制打开熔断器，或重置它**：向 `POST /actuator/resilience4cata/{instance}` 发送 `{"circuitBreaker": "force-open"}` 会调用该熔断器的 `forceOpen()`，在重置之前拒绝所有调用；发送 `{"circuitBreaker": "reset"}` 会调用它的 `reset()`，使其回到关闭状态并清空窗口。响应是变更之后该实例的快照：没有熔断器使用该 id 时返回 404，其他值返回 400。端点的访问权限默认是只读的，因此只有设置 `management.endpoint.resilience4cata.access=unrestricted` 后这个操作才会响应。请把它放在 actuator 的安全控制之后。

### 事件历史 :id=events

从 1.4.0 起，`resilience4cata.spring.events.buffer-size` 大于 0 时，会在一个 [`EventHistory`](observability.md#history) bean 中保留每个实例 id 最近的事件，并添加只读的 `resilience4cataevents` 端点：`GET /actuator/resilience4cataevents` 返回所有实例的事件，`GET /actuator/resilience4cataevents/{instance}` 返回某一个实例的事件，最早的在前（没有策略使用该 id 时返回 404）。

```properties
resilience4cata.spring.events.buffer-size=50
management.endpoints.web.exposure.include=health,resilience4cata,resilience4cataevents
```

```json
{"events": [
  {"id": "payments", "type": "Retry.Retrying", "time": "2027-01-12T09:30:01.204Z", "attempt": 1, "delay": "PT0.2S",
   "failure": {"type": "java.net.ConnectException", "message": "Connection refused"}},
  {"id": "payments", "type": "CircuitBreaker.StateTransition", "time": "2027-01-12T09:30:01.731Z", "from": "CLOSED", "to": "OPEN"}
]}
```

默认值 0 不保留任何东西，也没有端点：Resilience4j 的事件端点默认开启，而这些不是，因为历史会让每次拒绝、重试和降级都分配其事件，并保留事件携带的失败（[开销与内存](observability.md#history)）。为负数的大小会导致启动失败（[`R4C-SPR-007`](../errors.md#r4c-spr-007)）。如果应用有 `Ticker` bean，历史会使用它，因此在测试中它会跟随手动时钟；你自己的 `EventHistory` bean 会替换它。如果你有自己的 `ResilienceRegistry` bean，请在其上注册历史（`.listen(ResilienceEvent.class, history)`）：否则端点会是空的，并且启动时会记录一条警告。

### OpenTelemetry :id=opentelemetry

自动配置只绑定 Micrometer。要改为导出 [OpenTelemetry 指标](opentelemetry.md)，请添加 `dev.resilience4cata:resilience4cata-opentelemetry`，并在你的 `OpenTelemetry` bean 旁边添加三个 bean：

<!-- snippet: spring-opentelemetry -->
```java
@Bean
OpenTelemetryMetrics resilienceMetrics(OpenTelemetry openTelemetry) {
    return OpenTelemetryMetrics.create(openTelemetry); // closed with the context
}

@Bean
ResilienceRegistryCustomizer resilienceCounters(OpenTelemetryMetrics metrics) {
    return metrics::register; // the counters' listener, before the registry is built
}

@Bean
SmartInitializingSingleton resilienceGauges(OpenTelemetryMetrics metrics, ResilienceRegistry registry) {
    return () -> metrics.bindTo(registry); // the gauges, read at each collection
}
```

customizer 在注册表构建之前注册计数器的监听器，gauge 在所有单例都存在后绑定，指标 bean 随 context 一起关闭，从而移除 gauge。如果类路径上也有 Micrometer，请设置 `resilience4cata.spring.metrics.enabled=false`，以免事件被统计两次。
