# Quarkus: 指标与健康检查

Quarkus 从注册表得到什么：指标、健康检查和每个实例的视图。

## 需要添加什么 :id=dependencies

每项功能都需要一个 Quarkus 扩展，指标还需要一个 resilience4cata 模块。版本来自 Quarkus 平台和 resilience4cata BOM（[安装](quarkus.md#install)）。

| 想要 | 添加 |
| --- | --- |
| `/q/health/ready` 上的健康检查 | `io.quarkus:quarkus-smallrye-health` |
| `/q/metrics` 上的指标 | `dev.resilience4cata:resilience4cata-micrometer` 和 `io.quarkus:quarkus-micrometer-registry-prometheus`（[示例](#prometheus)） |
| 通过 OTLP 推送的指标 | `dev.resilience4cata:resilience4cata-opentelemetry` 和 `io.quarkus:quarkus-opentelemetry`，并设置 `quarkus.otel.metrics.enabled=true`（[OpenTelemetry](#opentelemetry)） |
| Dev UI 卡片 | 无需添加：开发模式下自带（[Dev UI](#dev-ui)） |

## 指标和健康检查 :id=observability

- **指标**：有 `quarkus-micrometer`（以及 `quarkus-micrometer-registry-prometheus` 这样的注册表）和 `resilience4cata-micrometer` 时，[Micrometer meter](micrometer.md) 会自动注册并出现在 `/q/metrics` 上。没有 Micrometer 但有 `quarkus-opentelemetry` 和 `resilience4cata-opentelemetry` 时，改为注册 [OpenTelemetry 指标](opentelemetry.md)（两者都存在时优先使用 Micrometer，与 SmallRye Fault Tolerance 的做法相同）。成功的调用不发布事件，因此没有开销。
- **健康检查**：有 `quarkus-smallrye-health` 时，`resilience4cata` 就绪检查（`/q/health/ready`）报告每个熔断器的状态和失败率。熔断器打开时它仍保持 **UP**：打开的熔断器是应用在保护自己免受失败依赖的影响，而不是把它移出负载均衡的理由。把应该让它变为 DOWN 的熔断器列在 `quarkus.resilience4cata.health.down-when-open` 中（`*` 表示全部）。
- 没有 HTTP 端点（在 dev 模式下有 [Dev UI 卡片](#dev-ui)）：如果你想暴露，`registry.snapshot().toMap()` 包含了一切，`ResilienceEvents` 则包含[事件历史](#dev-ui)。

### Prometheus :id=prometheus

一个完整的示例，从依赖到抓取。添加 Quarkus 的 Prometheus registry 和本模块，无需任何配置：

<!-- tabs:start -->

#### **Gradle**

```groovy
dependencies {
    implementation 'io.quarkus:quarkus-micrometer-registry-prometheus'
    implementation 'dev.resilience4cata:resilience4cata-micrometer'
}
```

#### **Gradle (Kotlin)**

```kotlin
dependencies {
    implementation("io.quarkus:quarkus-micrometer-registry-prometheus")
    implementation("dev.resilience4cata:resilience4cata-micrometer")
}
```

#### **Maven**

```xml
<dependency>
  <groupId>io.quarkus</groupId>
  <artifactId>quarkus-micrometer-registry-prometheus</artifactId>
</dependency>
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-micrometer</artifactId>
</dependency>
```

<!-- tabs:end -->

以一个调用已宕机库存服务的 bean 为例：

<!-- snippet: quarkus-prometheus-bean -->
```java
@ApplicationScoped
public class Inventory {

    @Retry(name = "inventory", maxAttempts = 2, delay = "10ms")
    @CircuitBreaker(name = "inventory", windowSize = 4, minimumCalls = 4)
    public int stock(String sku) {
        throw new IllegalStateException("inventory service down"); // a call to the service, down here
    }
}
```

两次调用各失败两次、第三次被打开的熔断器拒绝之后，`GET /q/metrics` 包含以下几行。它们来自项目测试中的一次真实抓取，去掉了 `# HELP` 和 `# TYPE` 行以及应用的其他 meter：

<!-- snippet: quarkus-prometheus -->
```text
r4c_calls_rejected_total{kind="circuitbreaker",name="inventory"} 1.0
r4c_circuitbreaker_failure_rate_percent{name="inventory"} NaN
r4c_circuitbreaker_slow_call_rate_percent{name="inventory"} NaN
r4c_circuitbreaker_state{name="inventory",state="closed"} 0.0
r4c_circuitbreaker_state{name="inventory",state="disabled"} 0.0
r4c_circuitbreaker_state{name="inventory",state="forced_open"} 0.0
r4c_circuitbreaker_state{name="inventory",state="half_open"} 0.0
r4c_circuitbreaker_state{name="inventory",state="open"} 1.0
r4c_circuitbreaker_transitions_total{from="closed",name="inventory",to="open"} 1.0
r4c_retry_gave_up_total{name="inventory",reason="max_attempts"} 2.0
r4c_retry_gave_up_total{name="inventory",reason="not_retryable"} 1.0
r4c_retry_retries_total{name="inventory"} 2.0
```

每次调用重试了一次（`r4c_retry_retries_total`），两次尝试后放弃（`max_attempts`）。第四次失败打开了熔断器，它拒绝了第三次调用（`r4c_calls_rejected_total`）；重试不会重试被拒绝的调用，所以立即放弃（`not_retryable`）。熔断器打开期间失败率为 NaN。所有 meter 及其标签见 [Micrometer](micrometer.md#metrics)，仪表盘用的 PromQL 见 [Grafana 面板](micrometer.md#grafana)。

### OpenTelemetry :id=opentelemetry

若要改为导出 [OpenTelemetry 指标](opentelemetry.md)，把 Micrometer 依赖换成 Quarkus OpenTelemetry 和本模块：

<!-- tabs:start -->

#### **Gradle**

```groovy
dependencies {
    implementation 'io.quarkus:quarkus-opentelemetry'
    implementation 'dev.resilience4cata:resilience4cata-opentelemetry'
}
```

#### **Gradle (Kotlin)**

```kotlin
dependencies {
    implementation("io.quarkus:quarkus-opentelemetry")
    implementation("dev.resilience4cata:resilience4cata-opentelemetry")
}
```

#### **Maven**

```xml
<dependency>
  <groupId>io.quarkus</groupId>
  <artifactId>quarkus-opentelemetry</artifactId>
</dependency>
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-opentelemetry</artifactId>
</dependency>
```

<!-- tabs:end -->

Quarkus OpenTelemetry 默认只导出 trace，需要开启指标：

<!-- snippet: quarkus-opentelemetry-properties -->
```properties
quarkus.otel.metrics.enabled=true
```

随后扩展会把 registry 绑定到应用的 `OpenTelemetry`，无需代码：计数器和 gauge 的名称与属性与 Micrometer 的 meter 相同（`r4c.calls.rejected`、`r4c.circuitbreaker.state` 等），instrumentation scope 为 `dev.resilience4cata`，并通过 Quarkus 的导出器发送，默认以 OTLP 发往 `quarkus.otel.exporter.otlp.endpoint`。如果类路径上也有 Micrometer，扩展只绑定 Micrometer；`quarkus.resilience4cata.metrics.enabled=false` 两者都不绑定。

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
