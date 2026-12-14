# Micronaut: 指标与健康检查

Micronaut 从注册表得到什么：指标、健康检查和每个实例的视图。

## 需要添加什么 :id=dependencies

每项功能都需要一个 Micronaut 模块，指标还需要一个 resilience4cata 模块。版本来自 Micronaut 平台和 resilience4cata BOM（[安装](micronaut.md#install)）。每个 Micrometer registry 都会带上 `micronaut-micrometer-core`，由它提供 `MeterRegistry` bean。

| 想要 | 添加 |
| --- | --- |
| 健康检查和 `resilience4cata` 端点 | `io.micronaut:micronaut-management` |
| `/prometheus` 上的指标 | `dev.resilience4cata:resilience4cata-micrometer`、`io.micronaut.micrometer:micronaut-micrometer-registry-prometheus` 和 management（[示例](#prometheus)） |
| 通过 OTLP 推送的指标 | `dev.resilience4cata:resilience4cata-micrometer` 和 `io.micronaut.micrometer:micronaut-micrometer-registry-otlp`（[OTLP](#otlp)） |
| 记录在你自己构建的 OpenTelemetry SDK 上的指标 | `dev.resilience4cata:resilience4cata-opentelemetry` 和你的 `OpenTelemetry` bean（[OpenTelemetry](#opentelemetry)） |

## 指标、健康检查与端点 :id=management

- **指标**：当类路径上有 `resilience4cata-micrometer` 且存在 `MeterRegistry` bean（来自 `micronaut-micrometer-core`）时，[Micrometer meter](micrometer.md) 会自动注册。成功的调用不发布事件，因此没有任何开销。
- **健康检查**：使用 `micronaut-management` 时，`resilience4cata` 健康指示器会报告每个熔断器（状态、失败率和慢调用比率、窗口中的调用）。熔断器打开时它仍保持 **UP**：打开的熔断器是应用在保护自己免受故障依赖的影响，而不是重启应用或将其移出负载均衡的理由。在 `resilience4cata.micronaut.health.down-when-open` 中列出应使其变为 DOWN（半开时为 UNKNOWN）的熔断器（`*` 表示全部）。它既不是 `@Liveness` 也不是 `@Readiness`，因此只计入 `/health`。
- **端点**：`GET /resilience4cata` 以 JSON 返回 `registry.snapshot()`（[其结构](observability.md#snapshots)），`GET /resilience4cata/{instance}` 返回某一个实例 id 的策略。最近的事件是一个单独的端点（[事件历史](#events)）。与 Micronaut 自己的端点一样，它默认是敏感的：通过 `endpoints.resilience4cata.enabled` 和 `endpoints.resilience4cata.sensitive` 进行配置。
- **强制打开熔断器，或重置它**：向 `POST /resilience4cata/{instance}` 发送 `{"circuitBreaker": "force-open"}` 会调用该熔断器的 `forceOpen()`，在重置之前拒绝所有调用；发送 `{"circuitBreaker": "reset"}` 会调用它的 `reset()`，使其回到关闭状态并清空窗口。响应是变更之后该实例的快照：没有熔断器使用该 id 时返回 404，其他值返回 400。与 Micronaut `loggers` 端点的写操作一样，即使读操作不敏感，它仍然是敏感的，直到 `endpoints.resilience4cata.write-sensitive` 设为 `false`。

### Prometheus :id=prometheus

一个完整的示例，从依赖到抓取。添加 Micronaut 的 Prometheus registry、management（提供端点）和本模块：

<!-- tabs:start -->

#### **Gradle**

```groovy
dependencies {
    implementation 'io.micronaut.micrometer:micronaut-micrometer-registry-prometheus'
    implementation 'io.micronaut:micronaut-management'
    implementation 'dev.resilience4cata:resilience4cata-micrometer'
}
```

#### **Gradle (Kotlin)**

```kotlin
dependencies {
    implementation("io.micronaut.micrometer:micronaut-micrometer-registry-prometheus")
    implementation("io.micronaut:micronaut-management")
    implementation("dev.resilience4cata:resilience4cata-micrometer")
}
```

#### **Maven**

```xml
<dependency>
  <groupId>io.micronaut.micrometer</groupId>
  <artifactId>micronaut-micrometer-registry-prometheus</artifactId>
</dependency>
<dependency>
  <groupId>io.micronaut</groupId>
  <artifactId>micronaut-management</artifactId>
</dependency>
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-micrometer</artifactId>
</dependency>
```

<!-- tabs:end -->

开启导出并开放端点（它默认是敏感端点）：

<!-- snippet: micronaut-prometheus-yaml -->
```yaml
micronaut:
  metrics:
    export:
      prometheus:
        enabled: true
endpoints:
  prometheus:
    sensitive: false
```

以一个调用已宕机库存服务的 bean 为例：

<!-- snippet: micronaut-prometheus-bean -->
```java
@Singleton
public class Inventory {

    @Retry(name = "inventory", maxAttempts = 2, delay = "10ms")
    @CircuitBreaker(name = "inventory", windowSize = 4, minimumCalls = 4)
    public int stock(String sku) {
        throw new IllegalStateException("inventory service down"); // a call to the service, down here
    }
}
```

两次调用各失败两次、第三次被打开的熔断器拒绝之后，`GET /prometheus` 包含以下几行。它们来自项目测试中的一次真实抓取，去掉了 `# HELP` 和 `# TYPE` 行以及应用的其他 meter：

<!-- snippet: micronaut-prometheus -->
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

### OTLP :id=otlp

要把指标推送到 OpenTelemetry collector，在 Micrometer 模块旁边加上 Micronaut 的 OTLP registry。它通过 OTLP 导出 Micrometer 的 meter，resilience4cata 的 meter 也随之导出，无需编写代码：

<!-- tabs:start -->

#### **Gradle**

```groovy
dependencies {
    implementation 'io.micronaut.micrometer:micronaut-micrometer-registry-otlp'
    implementation 'dev.resilience4cata:resilience4cata-micrometer'
}
```

#### **Gradle (Kotlin)**

```kotlin
dependencies {
    implementation("io.micronaut.micrometer:micronaut-micrometer-registry-otlp")
    implementation("dev.resilience4cata:resilience4cata-micrometer")
}
```

#### **Maven**

```xml
<dependency>
  <groupId>io.micronaut.micrometer</groupId>
  <artifactId>micronaut-micrometer-registry-otlp</artifactId>
</dependency>
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-micrometer</artifactId>
</dependency>
```

<!-- tabs:end -->

开启导出并指向你的 collector（Micrometer 的默认地址是 `http://localhost:4318/v1/metrics`）：

```yaml
micronaut:
  metrics:
    export:
      otlp:
        enabled: true
        url: http://collector:4318/v1/metrics
```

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

该模块只绑定 Micrometer，通往 OpenTelemetry 最简单的路是把这些 meter 通过 [OTLP](#otlp) 导出。[OpenTelemetry 指标](opentelemetry.md)适用于把指标记录在自己构建的 OpenTelemetry SDK（带 meter provider、reader 和 exporter）上的应用。添加模块：

<!-- tabs:start -->

#### **Gradle**

```groovy
dependencies {
    implementation 'dev.resilience4cata:resilience4cata-opentelemetry'
}
```

#### **Gradle (Kotlin)**

```kotlin
dependencies {
    implementation("dev.resilience4cata:resilience4cata-opentelemetry")
}
```

#### **Maven**

```xml
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-opentelemetry</artifactId>
</dependency>
```

<!-- tabs:end -->

并把这些 bean 放进一个 `@Factory`，与你的 `OpenTelemetry` bean 放在一起：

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
