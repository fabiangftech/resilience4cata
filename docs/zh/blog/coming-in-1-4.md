# resilience4cata 1.4.0 将于 1 月 1 日发布：即将到来的内容

resilience4cata 1.4.0 将于 2027 年 1 月 1 日发布。这是 1.0 以来最大的一个版本：七项新功能，大多是从 Resilience4j 迁移过来的人最先想要的。它们都已经合并到 `main` 并通过了测试。本文介绍它们做什么、代价是多少，以及哪些保持不变。

*2026 年 12 月 10 日 · 作者 [fabiangftech](https://github.com/fabiangftech)，resilience4cata 的作者*

## 不主动开启就什么都不变 :id=nothing-changes-unless-you-ask

所有新功能默认关闭，只有 12 月 11 日加入的一个例外：Micronaut 以及使用 OpenTelemetry 的 Quarkus 现在会自动把调用方的上下文带入异步重试、对冲和等待（[如何关闭](../guides/async.md#context-frameworks)）。1.3.0 的 API、生成的代码和配置都保持原样，任何 1.x 处理器生成的代码都能继续在 1.4.0 上运行。升级就是改一个版本号。构建中有一处变化：处理器现在依赖 `resilience4cata-core`，用于时间预算的计算。Gradle 和 Maven 会自动把它放到处理器路径上，应用的类路径不变。

## 跟随异步调用的上下文 :id=context-that-follows-asynchronous-calls

异步重试会在新的虚拟线程上开始下一次尝试，对冲、限流器的延迟启动、舱壁中排队的调用以及触发的异步超时也是如此。在此之前，MDC、追踪 span 和其他线程局部变量都留在了调用方的线程上。在 1.4.0 中，注册表上的 `ContextPropagator` 会在调用开始时捕获它们，并在这些工作周围恢复它们：

<!-- not-compiled: excerpt; the compiled version is in guides/async.md -->
```java
ResilienceRegistry registry = ResilienceRegistry.builder()
        .contextPropagator(new MdcPropagator())
        .build();
TrackingClient tracking = Resilient.of(TrackingClient.class, http, registry);

MDC.put("requestId", "r-42");
CompletableFuture<String> status = tracking.track("p-1");
// every attempt, the retries on new virtual threads included, logs with requestId=r-42
```

`resilience4cata-micrometer` 新增了 `MicrometerContextPropagator`，一个传播器就能覆盖 Micrometer 上下文传播库所知道的一切：observation、追踪和 MDC。Spring Boot、Micronaut 和 Quarkus 会自动注册 `ContextPropagator` bean。参见[异步方法](../guides/async.md#context)。

## 调用计数与延迟 :id=call-counts-and-latency

`recordCalls` 按结果统计熔断器、重试和超时的调用次数。`recordLatency` 还会累加它们的耗时。Micrometer 和 OpenTelemetry 将它们导出为 `r4c.circuitbreaker.calls`、`r4c.retry.calls` 和 `r4c.timeout.calls`，并以结果作为标签：

<!-- not-compiled: configuration -->
```properties
instances.payments.circuitBreaker.recordCalls=true
instances.payments.retry.recordLatency=true
```

它们默认关闭，因为它们有代价。`recordCalls` 不读取时钟，而 `recordLatency` 每次调用读取两次。各自的代价见[基准测试](../benchmarks.md#call-metrics)。参见 [Micrometer](../guides/micrometer.md#call-metrics)。

## 自行转换状态、每次等待更久的熔断器 :id=a-circuit-breaker-that-moves-on-its-own-and-waits-longer-each-time

**`autoHalfOpen`。** 在此之前，没有流量的打开状态熔断器，在 `waitInOpen` 过去很久之后，其快照、健康检查和指标中仍然显示 `OPEN`。设置 `autoHalfOpen=true` 后，它会在等待结束时转为半开，就像 Resilience4j 的 `automaticTransitionFromOpenToHalfOpenEnabled` 那样。每次打开会在库的延迟定时器上占用一个任务，关闭时则没有任何开销。

**打开状态下逐渐增长的等待。** `waitInOpenMultiplier` 和 `maxWaitInOpen` 会在熔断器每次从半开再次打开时延长等待。这样，一个持续失败的依赖被探测的频率会越来越低：

<!-- not-compiled: excerpt; the compiled version is in policies/circuit-breaker.md -->
```java
@CircuitBreaker(waitInOpen = "10s", waitInOpenMultiplier = 2, maxWaitInOpen = "5m")
Receipt charge(Order order);   // 10 s, 20 s, 40 s… up to 5 min; 10 s again once it closes
```

参见[熔断器](../policies/circuit-breaker.md#auto-half-open)。

## 由编译器检查的时间预算 :id=time-budgets-checked-by-the-compiler

一个尝试三次、超时 800 ms、退避不断增长的重试，耗时可能远超调用方的预期。`@TimeBudget` 声明一次调用（包括各策略在内）最多可以花多长时间。处理器会算出这次调用最长可能的耗时，超出预算就让构建失败：

<!-- snippet: policies-time-budget -->
```java
import dev.resilience4cata.annotation.Retry;
import dev.resilience4cata.annotation.TimeBudget;
import dev.resilience4cata.annotation.Timeout;

public interface QuoteApi {

    @TimeBudget("3s")                             // 3 × 800ms + waits 200ms + 400ms = 3s: fits
    @Retry(maxAttempts = 3, delay = "200ms")
    @Timeout("800ms")
    String quote(String symbol);
}
```

改成 `@Timeout("1s")` 后，同一个方法就无法编译，错误信息会逐项列出这个总和：

<!-- not-compiled: compiler output -->
```text
error: [R4C-BUD-001] quote has @TimeBudget("3s"), but with the annotations' values (and the built-in defaults for those left unset) a call can take 3.6s:
    the method: no bound of its own
    Timeout: at most 1s = 1s
    Retry: 3 attempts × 1s + waits 200ms + 400ms = 3.6s
```

配置可以在启动时修改这些值，所以生成的构造器会用配置后的值再检查一次。调用本身没有任何开销。参见[时间预算](../policies/README.md#time-budget)。

## 受保护方法的清单 :id=a-manifest-of-the-protected-methods

使用 `-Ar4c.manifest=true` 时，处理器会为每个受保护的类型写出一个 JSON 文件。其中列出各个方法、由外到内的策略、注解设置的属性，以及每个方法的最坏情况和预算。把它提交到仓库后，策略的变化就会出现在 pull request 的 diff 中，评审者可以看到。参见[配置](../guides/configuration.md#manifest)。

## 每个实例的最近事件 :id=the-last-events-of-each-instance

`EventHistory` 保存每个实例的最近事件，并以 JSON 形式输出：

<!-- not-compiled: excerpt; the compiled version is in guides/observability.md -->
```java
EventHistory history = EventHistory.create(50); // the last 50 events of each instance id
ResilienceRegistry registry = ResilienceRegistry.builder()
        .listen(ResilienceEvent.class, history)
        .build();
```

在 Spring Boot 和 Micronaut 中，`events.buffer-size` 大于 0 时会添加只读端点 `resilience4cataevents`。在 Quarkus 中，会在 Dev UI 中添加一个 *Events* 页面。它默认关闭：开启后，每次拒绝、重试、超时和降级都会分配一个事件对象。参见[可观测性](../guides/observability.md#history)。

## 更快，并修复了一个性能退化 :id=faster-and-one-regression-fixed

- **第一次尝试已经成功的异步重试**会立即返回，不再跟踪这次调用。
- **竞争下的限流器**从 1.1.0 起变慢了。那个版本为了修复一个竞态，把读取时钟的位置挪到了四个线程争抢许可的地方。1.4.0 重新先读取时钟，并在等待或拒绝之前再读一次，从而保留了 1.1.0 的修复。

| | 线程 | 1.3.0 | 1.4.0 |
|---|---:|---:|---:|
| 异步重试，第一次尝试已完成 | 1 | 24.9 ns, 48 B | **8.8 ns**, 24 B |
| `Mono` 上的重试 + 熔断器 + 超时 + 舱壁 | 1 | 197.6 ns, 357 B | **172.3 ns**, 280 B |

在四个线程下，限流器获取一个空闲许可在修复前需要 513 ns，修复后为 184 ns，而 Resilience4j 为 268 ns。作为代价，一次拒绝的开销从 34 ns 增加到 68 ns，因为多了一次时钟读取。与 Resilience4j 2.4.0 相比，1.4.0 在 152 组可比较的场景中有 147 组更快。落后的五组都是修复前四个线程下的这个限流器。

> [!MEASURED]
> AWS `c7g.xlarge`（Graviton3），JDK 21，1.3.0 与 1.4.0 在同一批机器上运行，每次调用的纳秒数和字节数。来自 [1.4.0 对比 1.3.0 与 Resilience4j 2.4.0](../benchmarks.md#release-1-4) 和[竞争下的限流器](../benchmarks.md#rate-limiter-clock-first)。

## 1.4.0 之后 :id=after-140

*12 月 21 日更新：*原计划在 1.5.0 推出的[跨调用的截止时间](../guides/deadlines.md)也进入了 1.4.0，同时还有整个调用的上限 `@Timeout(total = "3s")`、每个重试的尝试计数，以及 `Pipeline` 的策略顺序。有了截止时间，在另一个受保护调用内部发起的受保护调用只能得到剩余的时间：重试不会开始一次来不及完成的尝试，超时会取其自身值与剩余时间中较小的那个。详见[变更日志](../changelog.md#unreleased)。

## 在 1 月 1 日之前 :id=until-1-january

以上内容都已在 `main` 上，有文档，并在 Java 21 和 25、GraalVM 原生镜像以及 Spring Boot、Micronaut 和 Quarkus 中通过了测试。如果其中某项功能正是你在等的，或者它有不适合你应用的地方，请在 GitHub 上提交 [issue](https://github.com/fabiangftech/resilience4cata/issues) 或发起[讨论](https://github.com/fabiangftech/resilience4cata/discussions)。在发布之前还来得及修改。完整列表见[变更日志](../changelog.md#unreleased)。
