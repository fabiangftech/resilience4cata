# Spring Boot: 指标与健康检查

Spring Boot 从注册表得到什么：指标、健康检查和每个实例的视图。

## 需要添加什么 :id=dependencies

每项功能都需要 Spring Boot 的某个部分，指标还需要一个 resilience4cata 模块。版本来自 Spring Boot 和 resilience4cata BOM（[安装](spring.md#install)）。

| 想要 | 添加 |
| --- | --- |
| 健康检查和 `resilience4cata` 端点 | `org.springframework.boot:spring-boot-starter-actuator` |
| `/actuator/prometheus` 上的指标 | `dev.resilience4cata:resilience4cata-micrometer`、Actuator starter 和 `io.micrometer:micrometer-registry-prometheus`（[示例](#prometheus)） |
| 通过 OTLP 推送的指标 | `dev.resilience4cata:resilience4cata-micrometer` 和 `org.springframework.boot:spring-boot-starter-opentelemetry`（[OTLP](#otlp)） |
| 记录在你自己构建的 OpenTelemetry SDK 上的指标 | `dev.resilience4cata:resilience4cata-opentelemetry` 和一个 `SdkMeterProvider` bean（[OpenTelemetry](#opentelemetry)） |

## 指标、健康检查和端点 :id=actuator

- **指标**：当类路径上有 `resilience4cata-micrometer` 且存在一个 `MeterRegistry` bean（Spring Boot Actuator 的）时，[Micrometer meter](micrometer.md) 会自动注册。成功的调用不发布事件，因此没有开销。没有按调用的 observation（`ObservationRegistry`）：每次调用一个会在每次成功时进行内存分配并读取时钟。
- **健康检查**：`resilience4cata` 健康指示器报告每个熔断器（状态、失败率和慢调用率、窗口中的调用）。熔断器打开时它仍保持 **UP**：打开的熔断器是应用在保护自己免受失败依赖的影响，而不是重启它或把它移出负载均衡的理由。把应该让它变为 DOWN（半开时为 UNKNOWN）的熔断器列在 `resilience4cata.spring.health.down-when-open` 中（`*` 表示全部）。除非你添加它，否则它不属于 liveness 或 readiness 组。
- **端点**：`GET /actuator/resilience4cata` 以 JSON 返回 `registry.snapshot()`（[它的结构](observability.md#snapshots)），`GET /actuator/resilience4cata/{instance}` 返回一个实例 id 的策略。最近的事件是一个单独的端点（[事件历史](#events)）。像任何端点一样暴露它：`management.endpoints.web.exposure.include=health,resilience4cata`。
- **强制打开熔断器，或重置它**：向 `POST /actuator/resilience4cata/{instance}` 发送 `{"circuitBreaker": "force-open"}` 会调用该熔断器的 `forceOpen()`，在重置之前拒绝所有调用；发送 `{"circuitBreaker": "reset"}` 会调用它的 `reset()`，使其回到关闭状态并清空窗口。响应是变更之后该实例的快照：没有熔断器使用该 id 时返回 404，其他值返回 400。端点的访问权限默认是只读的，因此只有设置 `management.endpoint.resilience4cata.access=unrestricted` 后这个操作才会响应。请把它放在 actuator 的安全控制之后。

### Prometheus :id=prometheus

一个完整的示例，从依赖到抓取。添加 Actuator、Micrometer 的 Prometheus registry 和本模块：

<!-- tabs:start -->

#### **Gradle**

```groovy
dependencies {
    implementation 'org.springframework.boot:spring-boot-starter-actuator'
    implementation 'io.micrometer:micrometer-registry-prometheus'
    implementation 'dev.resilience4cata:resilience4cata-micrometer'
}
```

#### **Gradle (Kotlin)**

```kotlin
dependencies {
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("io.micrometer:micrometer-registry-prometheus")
    implementation("dev.resilience4cata:resilience4cata-micrometer")
}
```

#### **Maven**

```xml
<dependency>
  <groupId>org.springframework.boot</groupId>
  <artifactId>spring-boot-starter-actuator</artifactId>
</dependency>
<dependency>
  <groupId>io.micrometer</groupId>
  <artifactId>micrometer-registry-prometheus</artifactId>
</dependency>
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-micrometer</artifactId>
</dependency>
```

<!-- tabs:end -->

暴露抓取端点：

<!-- snippet: spring-prometheus-properties -->
```properties
management.endpoints.web.exposure.include=health,prometheus
```

以一个调用已宕机库存服务的 bean 为例：

<!-- snippet: spring-prometheus-bean -->
```java
@Service
public class Inventory {

    @Retry(name = "inventory", maxAttempts = 2, delay = "10ms")
    @CircuitBreaker(name = "inventory", windowSize = 4, minimumCalls = 4)
    public int stock(String sku) {
        throw new IllegalStateException("inventory service down"); // a call to the service, down here
    }
}
```

两次调用各失败两次、第三次被打开的熔断器拒绝之后，`GET /actuator/prometheus` 包含以下几行。它们来自项目测试中的一次真实抓取，去掉了 `# HELP` 和 `# TYPE` 行以及应用的其他 meter：

<!-- snippet: spring-prometheus -->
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

要把指标推送到 OpenTelemetry collector，在 Micrometer 模块旁边加上 Spring Boot 的 OpenTelemetry starter。该 starter 通过 OTLP 导出 Micrometer 的 meter，resilience4cata 的 meter 也随之导出，无需编写代码：

<!-- tabs:start -->

#### **Gradle**

```groovy
dependencies {
    implementation 'org.springframework.boot:spring-boot-starter-opentelemetry'
    implementation 'dev.resilience4cata:resilience4cata-micrometer'
}
```

#### **Gradle (Kotlin)**

```kotlin
dependencies {
    implementation("org.springframework.boot:spring-boot-starter-opentelemetry")
    implementation("dev.resilience4cata:resilience4cata-micrometer")
}
```

#### **Maven**

```xml
<dependency>
  <groupId>org.springframework.boot</groupId>
  <artifactId>spring-boot-starter-opentelemetry</artifactId>
</dependency>
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-micrometer</artifactId>
</dependency>
```

<!-- tabs:end -->

它们会发往 Micrometer 的默认地址 `http://localhost:4318/v1/metrics`。把 `management.otlp.metrics.export.url` 指向你的 collector。 Spring Boot 3.5 没有 OpenTelemetry starter，改为添加 `io.micrometer:micrometer-registry-otlp`：同一个属性照样适用。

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

自动配置只绑定 Micrometer，通往 OpenTelemetry 最简单的路是把这些 meter 通过 [OTLP](#otlp) 导出。[OpenTelemetry 指标](opentelemetry.md)适用于把指标记录在自己构建的 OpenTelemetry SDK 上的应用：Spring Boot 的 `OpenTelemetry` bean只有在你声明了带 reader 和 exporter 的 `SdkMeterProvider` bean 之后才会记录指标。添加模块：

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

并在你的 `OpenTelemetry` bean 旁边声明三个 bean：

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
