# Micrometer

把策略的行为导出到任何 Micrometer 后端（Prometheus、Datadog、OTLP 等）：针对重试、拒绝、熔断器状态转换、超时和降级的计数器，以及针对每个熔断器、舱壁和限流器状态的仪表（gauge）。

`resilience4cata-micrometer` 模块（自 0.3.0 起可用）构建在 `core` 的[事件和句柄](observability.md)之上；`core` 本身不依赖 Micrometer。它以传递依赖的形式引入 `io.micrometer:micrometer-core`（版本 1.17.1，即测试所用的版本）。

## 安装 :id=install

与其他模块一样导入 BOM（[安装](../start/installation.md)），然后添加该模块：

<!-- tabs:start -->

#### **Gradle**

```groovy
dependencies {
    implementation platform('dev.resilience4cata:resilience4cata-bom:1.3.0')
    implementation 'dev.resilience4cata:resilience4cata-micrometer'
}
```

#### **Gradle (Kotlin)**

```kotlin
dependencies {
    implementation(platform("dev.resilience4cata:resilience4cata-bom:1.3.0"))
    implementation("dev.resilience4cata:resilience4cata-micrometer")
}
```

#### **Maven**

```xml
<!-- with resilience4cata-bom imported in <dependencyManagement> -->
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-micrometer</artifactId>
</dependency>
```

<!-- tabs:end -->

使用 JPMS 时，添加 `requires dev.resilience4cata.micrometer;`（它对 `dev.resilience4cata.core` 和 `micrometer.core` 都使用 `requires transitive`）。

## 设置 :id=setup

围绕你已经在构建的注册表，只需三行：

<!-- snippet: micrometer-setup -->
```java
MeterRegistry meterRegistry = new SimpleMeterRegistry(); // in your app: the registry you already export
MicrometerMetrics metrics = MicrometerMetrics.create(meterRegistry);
ResilienceRegistry registry = metrics.register(ResilienceRegistry.builder()) // counters, from events
        .build();
metrics.bindTo(registry); // gauges, for every breaker, bulkhead and rate limiter, even those created later
```

- `register(builder)` 向构建器添加一个事件监听器并返回该构建器，因此你可以在 `build()` 之前继续配置它（`.retry(…)`、`.listen(…)`、[外部配置](configuration.md)）。它必须在 `build()` 之前运行：监听器在注册表构建时就固定了。
- `bindTo(registry)` 为已存在的实例以及注册表此后创建的每个实例注册仪表。实例在包装服务（`Resilient.of`、`Resilient.create`）或构建 `Pipeline` 时创建，因此你可以在 `build()` 之后、包装任何东西之前立即绑定。

注解服务和 [pipeline](pipeline.md) 以相同方式报告。`name` 标签是实例 id：注解中设置的 `name`；没有名称时是派生 id `pkg.Type#method(java.lang.String)`；或者是 pipeline id。

## 指标 :id=metrics

名称和标签就是[可观测性](observability.md#metric-names)中的那些；Prometheus 列显示 `PrometheusMeterRegistry` 如何导出它们（点变为下划线，计数器加上 `_total`，百分比单位变为 `_percent` 后缀）。

| Meter | 类型 | 标签 | 在 Prometheus 中 |
|---|---|---|---|
| `r4c.calls.rejected` | 计数器 | `name`、`kind` = `circuitbreaker` \| `ratelimiter` \| `adaptivelimit` \| `bulkhead` | `r4c_calls_rejected_total` |
| `r4c.circuitbreaker.transitions` | 计数器 | `name`、`from`、`to` | `r4c_circuitbreaker_transitions_total` |
| `r4c.retry.retries` | 计数器 | `name` | `r4c_retry_retries_total` |
| `r4c.retry.gave.up` | 计数器 | `name`、`reason` | `r4c_retry_gave_up_total` |
| `r4c.hedge.hedged` | 计数器 | `name`、`reason` | `r4c_hedge_hedged_total` |
| `r4c.hedge.won` | 计数器 | `name` | `r4c_hedge_won_total` |
| `r4c.hedge.skipped` | 计数器 | `name`、`reason` | `r4c_hedge_skipped_total` |
| `r4c.hedge.failed` | 计数器 | `name` | `r4c_hedge_failed_total` |
| `r4c.adaptivelimit.limit.changes` | 计数器 | `name` | `r4c_adaptivelimit_limit_changes_total` |
| `r4c.timeout.timed.out` | 计数器 | `name` | `r4c_timeout_timed_out_total` |
| `r4c.fallback.applied` | 计数器 | `name` | `r4c_fallback_applied_total` |
| `r4c.circuitbreaker.state` | 仪表 | `name`、`state` | `r4c_circuitbreaker_state` |
| `r4c.circuitbreaker.failure.rate` | 仪表，百分比 | `name` | `r4c_circuitbreaker_failure_rate_percent` |
| `r4c.circuitbreaker.slow.call.rate` | 仪表，百分比 | `name` | `r4c_circuitbreaker_slow_call_rate_percent` |
| `r4c.bulkhead.concurrent.calls` | 仪表 | `name` | `r4c_bulkhead_concurrent_calls` |
| `r4c.bulkhead.waiting.calls` | 仪表 | `name` | `r4c_bulkhead_waiting_calls` |
| `r4c.bulkhead.max.concurrent` | 仪表 | `name` | `r4c_bulkhead_max_concurrent` |
| `r4c.ratelimiter.available.permits` | 仪表 | `name` | `r4c_ratelimiter_available_permits` |
| `r4c.adaptivelimit.limit` | 仪表 | `name` | `r4c_adaptivelimit_limit` |
| `r4c.adaptivelimit.concurrent.calls` | 仪表 | `name` | `r4c_adaptivelimit_concurrent_calls` |
| `r4c.circuitbreaker.calls` | 函数计数器 | `name`、`outcome` = `success` \| `failure` \| `ignored` | `r4c_circuitbreaker_calls_total` |
| `r4c.circuitbreaker.calls.duration` | 函数计数器，秒 | `name`、`outcome` | `r4c_circuitbreaker_calls_duration_seconds_total` |
| `r4c.retry.calls` | 函数计数器 | `name`、`outcome` = `success_without_retry` \| `success_with_retry` \| `failure_without_retry` \| `failure_with_retry` | `r4c_retry_calls_total` |
| `r4c.retry.calls.duration` | 函数计数器，秒 | `name`、`outcome` | `r4c_retry_calls_duration_seconds_total` |
| `r4c.timeout.calls` | 函数计数器 | `name`、`outcome` = `success` \| `failure` \| `timeout` | `r4c_timeout_calls_total` |
| `r4c.timeout.calls.duration` | 函数计数器，秒 | `name`、`outcome` | `r4c_timeout_calls_duration_seconds_total` |
| `r4c.retry.attempts` | 函数计数器 | `name`、`attempt` = `1` \| `2` \| `3` \| `4+`、`outcome` = `success` \| `failure` \| `rejected` | `r4c_retry_attempts_total` |
| `r4c.retry.attempts.duration` | 函数计数器，秒 | `name`、`attempt`、`outcome` | `r4c_retry_attempts_duration_seconds_total` |

标签值为小写：状态 `closed`、`open`、`half_open`、`forced_open`、`disabled`；重试原因 `max_attempts`、`max_duration`、`not_retryable`、`interrupted`、`classifier_failed`、`budget_exhausted`；对冲请求原因 `delay`、`failure`（`hedged`）以及 `budget_exhausted`、`rejected`、`aborted`（`skipped`）（后续版本新增的原因会自动出现）。

各个 meter 何时出现：

- **计数器** 在其第一个事件时注册：从未重试过的服务还没有 `r4c_retry_retries_total` 序列。在 PromQL 中，需要零值时用 `… or vector(0)` 填补空缺。
- **仪表** 在实例被绑定时注册：熔断器的五个 `state` 序列（一个为 1，其余为 0）、它的两个比率、舱壁的三个仪表、限流器的一个以及自适应限流的两个。重试、对冲请求、超时和降级没有仪表。
- **比率为 NaN**：直到熔断器的窗口中有 `minimumCalls` 次调用为止；在熔断器打开、强制打开或禁用期间（此时没有窗口）；以及对于慢调用比率，在慢调用检测关闭时（没有 `slowCallDuration`）。Prometheus 把 NaN 作为值存储；图表中显示为空缺。
- **调用计数** 在实例被绑定时注册，仅针对开启了 `recordCalls` 或 `recordLatency` 的实例，从一开始每个结果就有一个序列；`.duration` 序列仅在开启 `recordLatency` 时存在。其他实例没有这些序列（[下文](#call-metrics)）。
- **尝试计数** 同样如此，仅针对开启了 `recordAttempts` 的重试，从一开始每个尝试标签和结果就有一个序列；`.duration` 序列仅在同时开启 `recordLatency` 时存在（[下文](#attempt-metrics)）。

## Prometheus 中显示的内容 :id=prometheus

这些示例中的 `PaymentGateway` 具有 `@Retry(maxAttempts = 3)`、`@CircuitBreaker(windowSize = 4, minimumCalls = 4)`、每秒 100 个许可的限流器以及大小为 10 的舱壁，全部命名为 `payments`。在针对一个已宕机的网关发起两次调用之后（第一次调用失败三次；第四次失败使熔断器打开，熔断器拒绝了第二次调用的重试），一次抓取包含以下各行。它们来自项目测试中一次真实的 `PrometheusMeterRegistry` 抓取，去掉了 `# HELP` 和 `# TYPE` 行：

<!-- snippet: micrometer-prometheus -->
```text
r4c_bulkhead_concurrent_calls{name="payments"} 0.0
r4c_bulkhead_max_concurrent{name="payments"} 10.0
r4c_bulkhead_waiting_calls{name="payments"} 0.0
r4c_calls_rejected_total{kind="circuitbreaker",name="payments"} 1.0
r4c_circuitbreaker_failure_rate_percent{name="payments"} NaN
r4c_circuitbreaker_slow_call_rate_percent{name="payments"} NaN
r4c_circuitbreaker_state{name="payments",state="closed"} 0.0
r4c_circuitbreaker_state{name="payments",state="disabled"} 0.0
r4c_circuitbreaker_state{name="payments",state="forced_open"} 0.0
r4c_circuitbreaker_state{name="payments",state="half_open"} 0.0
r4c_circuitbreaker_state{name="payments",state="open"} 1.0
r4c_circuitbreaker_transitions_total{from="closed",name="payments",to="open"} 1.0
r4c_ratelimiter_available_permits{name="payments"} 98.0
r4c_retry_gave_up_total{name="payments",reason="max_attempts"} 1.0
r4c_retry_gave_up_total{name="payments",reason="not_retryable"} 1.0
r4c_retry_retries_total{name="payments"} 3.0
```

失败率为 NaN，因为熔断器是打开的。限流器显示 100 个许可中还剩 98 个：四次尝试各占用一个，而重试延迟期间又恢复了一些（测试运行在[手动时钟](testing.md)上，因此数字是精确的）。

## 调用计数与延迟 :id=call-metrics

*从 1.4.0 起。*

Resilience4j 统计每一次调用并为其计时。resilience4cata 只对你选择的实例这样做，因为它会给每次调用带来一些开销（[开销](../benchmarks.md#call-metrics)）。在配置中为熔断器、重试或超时的某个实例、某个命名配置或默认值开启它（也可以在它们的 builder 上开启）：

- `recordCalls = true` 按结果统计调用次数，不读取时钟；
- `recordLatency = true` 同样计数，并按结果累计耗时。

```properties
instances.payments.retry.recordLatency=true
```

在 Spring Boot 中，它位于 `resilience4cata` 之下（[Spring Boot](spring-configuration.md#configuration)），所有写法见[配置参考](../reference/configuration.md#key-forms)。

每个结果都是一个计数器，因此仪表板从中读取速率。耗时是第二个计数器，单位为秒：某个结果的平均耗时等于耗时的速率除以调用次数的速率。没有直方图，因此没有百分位数。在名为 `accounts` 的重试上开启 `recordLatency`，经过一次首次尝试即成功、耗时 120 ms 的调用和一次在第二次尝试时成功、耗时 200 ms 的调用后，一次抓取包含以下内容（项目测试中的真实抓取）：

<!-- snippet: micrometer-prometheus-calls -->
```text
r4c_retry_calls_total{name="accounts",outcome="failure_with_retry"} 0.0
r4c_retry_calls_total{name="accounts",outcome="failure_without_retry"} 0.0
r4c_retry_calls_total{name="accounts",outcome="success_with_retry"} 1.0
r4c_retry_calls_total{name="accounts",outcome="success_without_retry"} 1.0
r4c_retry_calls_duration_seconds_total{name="accounts",outcome="failure_with_retry"} 0.0
r4c_retry_calls_duration_seconds_total{name="accounts",outcome="failure_without_retry"} 0.0
r4c_retry_calls_duration_seconds_total{name="accounts",outcome="success_with_retry"} 0.2
r4c_retry_calls_duration_seconds_total{name="accounts",outcome="success_without_retry"} 0.12
```

- **重试的耗时** 涵盖所有尝试及其间的等待，即调用方等待的时间。
- **熔断器** 统计它对调用的分类；它拒绝的调用记录在 `r4c.calls.rejected` 中。
- **共享同一超时 id 的调用点**（用同一个 id 构建的 pipeline）合并计数，由第一个调用点的键决定。
- **同步重试的成功** 只在 1.4.0 或更高版本处理器生成的代码中才会统计：请用它重新构建（[设计](../design.md#call-metrics-generated)）。

## 尝试 :id=attempt-metrics

*从 1.4.0 起。*

重试的调用计数说明调用是否需要重试；它的尝试计数说明调用走了多远：第三次尝试是否曾经开始过，以及除去等待之外每次尝试耗时多久。在重试的配置中或其 builder 上设置 `recordAttempts = true`，即可按序号和结果统计其尝试次数；同时开启 `recordLatency` 时，还会累计它们的耗时。单独开启时不读取时钟。

```properties
instances.search.retry.recordAttempts=true
instances.search.retry.recordLatency=true
```

`attempt` 标签是尝试的序号，最多到 `maxAttempts`，第 4 次及以后的尝试合并在 `4+` 中。`outcome` 为 `success`、`failure`，或者在内层策略（熔断器、舱壁、限流器或自适应限流）拒绝了该尝试或[截止时间](deadlines.md)已过时为 `rejected`。在名为 `attempted` 的重试（`maxAttempts = 2`）上开启两个键，经过一次调用，其第一次尝试在 100 ms 后失败，一秒后的第二次尝试在 50 ms 内成功，一次抓取包含以下内容（项目测试中的真实抓取）：

<!-- snippet: micrometer-prometheus-attempts -->
```text
r4c_retry_attempts_total{attempt="1",name="attempted",outcome="failure"} 1.0
r4c_retry_attempts_total{attempt="1",name="attempted",outcome="rejected"} 0.0
r4c_retry_attempts_total{attempt="1",name="attempted",outcome="success"} 0.0
r4c_retry_attempts_total{attempt="2",name="attempted",outcome="failure"} 0.0
r4c_retry_attempts_total{attempt="2",name="attempted",outcome="rejected"} 0.0
r4c_retry_attempts_total{attempt="2",name="attempted",outcome="success"} 1.0
r4c_retry_attempts_duration_seconds_total{attempt="1",name="attempted",outcome="failure"} 0.1
r4c_retry_attempts_duration_seconds_total{attempt="1",name="attempted",outcome="rejected"} 0.0
r4c_retry_attempts_duration_seconds_total{attempt="1",name="attempted",outcome="success"} 0.0
r4c_retry_attempts_duration_seconds_total{attempt="2",name="attempted",outcome="failure"} 0.0
r4c_retry_attempts_duration_seconds_total{attempt="2",name="attempted",outcome="rejected"} 0.0
r4c_retry_attempts_duration_seconds_total{attempt="2",name="attempted",outcome="success"} 0.05
```

- **尝试的耗时** 只包括该尝试本身：调用的耗时（在 `r4c.retry.calls.duration` 中）还涵盖了等待。
- **`recordLatency` 不会开启尝试计数**，`recordAttempts` 也不会开启调用计数：每个都是独立的键（[配置参考](../reference/configuration.md#retry)）。
- **同步重试的尝试** 只在 1.4.0 或更高版本处理器生成的代码中才会统计。异步重试、`Mono` 和 `Flux` 方法以及 pipeline 无论生成代码的版本如何都会统计（[设计](../design.md#attempt-metrics-generated)）。
- **是总和而不是直方图，** 与调用计数一样：一次尝试的平均耗时等于 `.duration` 的速率除以尝试次数的速率（[原因](../design.md#attempt-metrics-sums)）。

## Grafana 面板 :id=grafana

大多数服务所需面板的 PromQL：

| 面板 | 查询 | 说明 |
|---|---|---|
| 每秒拒绝数，按策略 | `sum by (instance, kind) (rate(r4c_calls_rejected_total[5m]))` | 堆叠时间序列 |
| 当前打开的熔断器 | `sum by (instance) (r4c_circuitbreaker_state{state=~"open\|forced_open"})` | 统计值或状态时间线；持续几分钟 `> 0` 时告警 |
| 熔断器状态转换 | `increase(r4c_circuitbreaker_transitions_total{to="open"}[1h])` | 反复振荡的熔断器会打开很多次 |
| 每秒重试数 | `sum by (instance) (rate(r4c_retry_retries_total[5m]))` | 与你的请求速率对比 |
| 按原因的放弃次数 | `sum by (instance, reason) (increase(r4c_retry_gave_up_total[1h]))` | `not_retryable` 包括被打开的熔断器阻止的调用 |
| 失败率 | `r4c_circuitbreaker_failure_rate_percent` | 达到 `minimumCalls` 之前以及打开期间有空缺 |
| 舱壁饱和度 | `r4c_bulkhead_concurrent_calls / r4c_bulkhead_max_concurrent` | 1 表示已满；同时绘制 `r4c_bulkhead_waiting_calls` |
| 限流器余量 | `min by (instance) (r4c_ratelimiter_available_permits)` | 接近 0 表示调用方正在被限流 |
| 每秒超时数 | `sum by (instance) (rate(r4c_timeout_timed_out_total[5m]))` | |
| 每秒降级数 | `sum by (instance) (rate(r4c_fallback_applied_total[5m]))` | 降级回答所占的比例 |
| 每秒调用数，按结果 | `sum by (name, outcome) (rate(r4c_retry_calls_total[5m]))` | 需开启 `recordCalls` 或 `recordLatency`；`r4c_circuitbreaker_calls_total` 和 `r4c_timeout_calls_total` 同理 |
| 平均耗时 | `rate(r4c_retry_calls_duration_seconds_total[5m]) / rate(r4c_retry_calls_total[5m])` | 需开启 `recordLatency`；按结果 |
| 每秒第三次尝试数 | `sum by (name) (rate(r4c_retry_attempts_total{attempt="3"}[5m]))` | 需开启 `recordAttempts`；0 表示没有调用需要第三次尝试 |
| 平均尝试耗时 | `sum by (name, attempt) (rate(r4c_retry_attempts_duration_seconds_total[5m])) / sum by (name, attempt) (rate(r4c_retry_attempts_total[5m]))` | 需开启 `recordAttempts` 和 `recordLatency` |

## 基数 :id=cardinality

每个序列都带有 `name`，其他标签的取值集合是固定的，因此序列数量随实例数量增长，而不随流量增长：

- 一个熔断器：7 个仪表序列，外加最多 25 个 `transitions` 序列（实际上只有发生过的少数几种转换）和一个 `rejected`；
- 一个重试：一个 `retries` 序列，以及每个出现过的原因各一个 `gave.up` 序列；
- 一个对冲请求：最多两个 `hedged` 序列、一个 `won`、一个 `failed`，以及每个出现过的原因各一个 `skipped` 序列；
- 一个舱壁：3 个仪表和一个 `rejected`；一个限流器：1 个仪表和一个 `rejected`；一个超时或一个降级：一个计数器。
- 开启 `recordCalls` 时：熔断器或超时多 3 个序列，重试多 4 个；开启 `recordLatency` 时数量翻倍。
- 开启 `recordAttempts` 时：每个尝试标签 3 个序列，因此一个重试最多 12 个；同时开启 `recordLatency` 时数量翻倍。

让实例 id 保持有界：它们来自你的代码（注解的 `name`、方法、pipeline id），因此本来就是有界的，除非你用请求数据构建 pipeline id。永远不要这样做，无论是为了指标还是为了策略本身——那样策略将永远无法共享状态。优先使用由调用同一依赖的方法共享的 `name`：每个依赖一个序列比每个方法一个序列更易读。不要自己把异常类或消息添加为标签：实际上它们是无界的。

## 生命周期 :id=lifecycle

- **每个 `MeterRegistry` 一个 `MicrometerMetrics`。** 要导出到多个后端，请给它一个 `CompositeMeterRegistry`。一个 `MicrometerMetrics` 可以服务多个弹性注册表：在每个构建器上调用 `register`，在每个注册表上调用 `bindTo`。Micrometer 仅通过名称和标签识别 meter，因此如果两个已绑定的注册表中有 id 相同的实例，它们的计数器会相加，而报告的是先绑定的注册表的仪表。
- **`bindTo` 是幂等的**（对同一注册表而言），并且可以从任何线程安全调用，类中的其他所有方法也是如此。
- **没有任何东西会让被丢弃的注册表保持存活。** 仪表以弱引用持有策略（Micrometer 的默认行为），因此 meter 注册表永远不会让 `ResilienceRegistry` 保持可达；一旦该注册表被垃圾回收，它的仪表就报告 NaN，直到之后绑定的某个注册表创建了相同 id 的实例，由该实例的仪表取而代之。反过来，已绑定的注册表会让 `MicrometerMetrics` 及其 meter 注册表保持可达，这正是它运行期间你所需要的。
- **`close()`** 从 meter 注册表中移除它注册的每个 meter，停止计数事件，并停止为新实例注册仪表。服务继续正常工作。当你在应用结束之前丢弃一个注册表时（在测试中，或组件重启时），请调用它：

<!-- snippet: micrometer-close -->
```java
metrics.close(); // removes every meter it registered; the services keep working
```

## 开销 :id=cost

- **成功的调用** 没有任何额外开销：它不发布事件，仪表也不在调用路径上。
- **事件**（重试、拒绝、状态转换、超时、降级）的开销是按实例 id 查找缓存的计数器、一次数组读取以及 Micrometer 的递增。每个计数器的第一个事件会把它注册到 Micrometer。除事件记录本身之外，缓存命中的事件不分配任何内存（有测试检查这一点）。如果 Micrometer 抛出异常（例如拒绝某个 meter 的注册表），`core` 会把异常交给线程的未捕获异常处理器，调用继续进行。
- **抓取** 读取句柄；两个比率各获取一次熔断器快照，这会遍历熔断器的窗口。
- **创建实例**（包装服务或构建 pipeline 时）会列出一次注册表的实例，以注册新的仪表。
- 开启 **`recordCalls` 或 `recordLatency`** 时，每次调用都会累加到策略中的分段计数器，`recordLatency` 还会读取两次时钟（[已测量](../benchmarks.md#call-metrics)）；抓取时读取这些计数器。关闭时没有任何变化。
- 开启 **`recordAttempts`** 时，每次尝试都会累加到一个分段计数器，同时开启 `recordLatency` 时，每次被重试的尝试还会多读取两次时钟（[已测量](../benchmarks.md#attempt-metrics)）。

该模块的开销尚未测量。
