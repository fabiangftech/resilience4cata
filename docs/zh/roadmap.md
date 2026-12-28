# 路线图：Resilience4j 有的功能 :id=roadmap

Resilience4j 提供而 resilience4cata 没有的功能、我们对每一项的决定，以及工作的顺序。[迁移页面](migrate/from-resilience4j.md#when)会链接到这里。本页也规划了 Resilience4j 做不到的事，因为它在运行时决定一切：在编译时对一个方法的全部策略进行检查（[超越 Resilience4j](#beyond)）。1.x 之后的工作规划在[迈向 2.0 和 3.0](vision.md)中。

每项决定在其 pull request 开始之前都只是提议：所有者会在那里确认或修改它。实现某一项的 pull request 会在这里以及[计划](plan-1.0.md#after-10)中把它标记为已完成，并写上编号。

## 每一项都遵守的规则 :id=rules

- **在 1.x 内保持兼容。** 只做增加：新的属性、配置键、指标和模块。默认值不变，因此应用在升级之后、主动开启之前，行为保持不变（[兼容性](reference/compatibility.md)）。
- **功能关闭时，热路径保持原样。** 成功时不分配内存，没有锁，也不读取该功能不需要的时钟。涉及某个策略的项目要附上前后的 JMH 数据（一个和四个线程），并通过内存分配门禁。
- **以测量为准，不做承诺。** 在测量之前，任何项目都不声称其开销或速度（[基准测试](benchmarks.md)）。
- **与其他部分一样有文档、有测试：** 覆盖每种语言，代码片段能编译和运行，每个新属性在[配置参考](reference/configuration.md)中有一行。

## 概览 :id=summary

| Resilience4j | resilience4cata 现状 | 决定 |
|---|---|---|
| Feign 装饰器（`resilience4j-feign`） | `Resilient.of` 包装 Feign 客户端 | 已覆盖（[Feign](guides/http-calls.md#feign)） |
| 用于任意 future 的 `TimeLimiter` | 带 `timeout(...)` 和 `executeAsync` 的 `Pipeline` | 已覆盖（[Pipeline](guides/pipeline.md)） |
| 熔断器的 `initialState` | `enabled = false`，或在启动时调用 handle 的 `forceOpen()` / `disable()` | 已覆盖（[handle](policies/circuit-breaker.md#handle)） |
| Spring Boot 3 | `resilience4cata-spring-boot3`（1.3.0） | 已覆盖（[Spring Boot 3](guides/spring.md#spring-boot-3)） |
| 每次调用的成功和延迟指标 | 按实例的 `recordCalls` 和 `recordLatency`（1.4.0） | 已覆盖（[指标](guides/micrometer.md#call-metrics)） |
| 上下文传播器（`ContextPropagator`） | 注册表上的 `ContextPropagator`（1.4.0） | 已覆盖（[异步方法](guides/async.md#context)） |
| Retrofit 和 Vert.x 装饰器 | `Resilient.of` 包装客户端 | 已覆盖（[Retrofit](guides/http-calls.md#retrofit)、[Vert.x](guides/http-calls.md#vertx)） |
| 自动的 open → half-open | 按实例的 `autoHalfOpen`（1.4.0） | 已覆盖（[熔断器](policies/circuit-breaker.md#auto-half-open)） |
| `waitIntervalFunctionInOpenState` | `waitInOpenMultiplier` 和 `maxWaitInOpen`（1.4.0） | 已覆盖，仅指数增长（[熔断器](policies/circuit-breaker.md#attributes)） |
| 事件端点（`/actuator/circuitbreakerevents`……） | `EventHistory` 和 `resilience4cataevents` 端点（1.4.0） | 已覆盖，需显式开启（[可观测性](guides/observability.md#history)） |
| 对阻塞调用的对冲请求 | 编译错误（`R4C-HDG-001`） | [按需](#on-request) |
| 根据测得延迟确定的对冲延迟 | 固定的 `delay` | [按需](#on-request) |
| RxJava 2 和 3 操作符 | 对其类型报编译错误 | [按需](#on-request) |
| CDI（Jakarta EE、Helidon、Open Liberty） | 仅 Quarkus | [按需](#on-request) |
| Spring Cloud CircuitBreaker 实现 | 无 | [按需](#on-request) |
| 公平的舱壁隔离、`drainPermissionsOnResult`、`transitionOnResult` | 无 | [按需](#on-request) |
| 线程池舱壁隔离 | 基于虚拟线程的信号量舱壁隔离 | [不计划](#not-planned) |
| 缓存（`resilience4j-cache`） | 无 | [不计划](#not-planned) |
| 在运行时修改配置 | 只解析一次 | [不计划](#not-planned) |
| Kotlin 协程和 `Flow` | 无 | [不计划](#not-planned) |
| AspectJ、21 之前的 Java | 无 | [不计划](#not-planned) |

Resilience4j 没有的：

| 功能 | 决定 |
|---|---|
| 在编译时写出每个受保护方法的清单 | 已在 1.4.0 完成，需显式开启（[配置](guides/configuration.md#manifest)） |
| 在编译时和启动时检查时间预算 | 已在 1.4.0 完成（[时间预算](policies/README.md#time-budget)） |
| 传递到嵌套受保护调用中的截止时间 | 已在 1.4.0 完成（[截止时间](guides/deadlines.md)） |

## 第 1 阶段：迁移者最先缺少的东西（1.4.0） :id=phase-1

### 调用和延迟指标，可选开启 :id=call-metrics

**已完成**，见 #209 和 #210，用于 1.4.0：按实例的 `recordCalls` 和 `recordLatency`，导出为 `r4c.<policy>.calls` 和 `r4c.<policy>.calls.duration`（[Micrometer](guides/micrometer.md#call-metrics)、[设计](design.md#call-metrics)、[开销](benchmarks.md#call-metrics)）。

### 异步启动的上下文 :id=context

**已完成**，见 #204、#205 和 #207，用于 1.4.0：[异步方法](guides/async.md#context)。

延迟的异步重试、对冲请求、限流器的等待以及排队的舱壁隔离调用会在新的虚拟线程上启动，不带调用方的 `ThreadLocal` 或 MDC（[异步方法](guides/async.md)）。Resilience4j 为其线程池舱壁隔离和对冲请求提供了 `ContextPropagator`。

- **内容：** 在注册表 builder 上注册的传播器：它在调用方线程上捕获一个值，在新线程上的尝试前后恢复它，并在之后清除。
- **做法：** 放在 `core` 中，不引入依赖。没有传播器时不捕获任何东西，因此开销是一次检查。一个通往 Micrometer 的 context-propagation 库的 `micrometer` 桥接可以携带 MDC、追踪以及该库所知道的其他一切，无需为每个值单独写一个传播器。
- **完成标准：** 对每条启动虚拟线程的路径（重试、对冲请求、限流器、舱壁隔离）都有确定性测试，包括被取消的调用，并有一节带 MDC 示例的指南。

### Retrofit 和 Vert.x :id=retrofit-vertx

**已完成**，见 #208：[Retrofit](guides/http-calls.md#retrofit) 和 [Vert.x](guides/http-calls.md#vertx)，并分别说明了一种不起作用的返回类型及其原因。

两者都是现有集成可能已经覆盖的接口客户端或 future 类型，就像 #199 中的 Feign 一样。

- **Retrofit：** 用 `Resilient.of` 包装方法返回 `CompletableFuture` 的客户端。返回 Retrofit 的 `Call` 的方法只在构建 `Call` 时受保护，因此指南必须说明哪些返回类型可用。
- **Vert.x：** `Future` 可以用 `toCompletionStage()` 转换；检查它上面的策略，以及 event loop 是否需要额外处理。
- **完成标准：** 在 `examples` 中针对真实 HTTP 服务器的测试，并在 [HTTP 调用指南](guides/http-calls.md)中为每一个写一节，或者写明某一个为何不可行。

## 第 2 阶段：熔断器和端点（1.4.0） :id=phase-2

### 自动转换为半开 :id=auto-half-open

**已完成**，见 #213，用于 1.4.0：按实例的 `autoHalfOpen`，默认关闭（[熔断器](policies/circuit-breaker.md#auto-half-open)、[设计](design.md#auto-half-open)）。

### 打开状态下逐渐增长的等待 :id=open-backoff

**已完成**，见 #214，用于 1.4.0：`waitInOpenMultiplier` 和 `maxWaitInOpen`，作为注解属性和配置键（[熔断器](policies/circuit-breaker.md#attributes)、[设计](design.md#open-backoff)）。

### 事件历史端点 :id=event-endpoints

Resilience4j 的 Actuator 端点会列出最近的事件（`/actuator/circuitbreakerevents`、`retryevents`……）。

- **内容：** 一个可选开启的、有界的缓冲区，保存每个实例最近的事件，由已经列出实例的 Spring Boot、Micronaut 和 Quarkus 端点展示。
- **做法：** 缓冲区就是一个监听器：事件只在有人监听时才会创建，因此这一项设置是唯一会让它们分配内存的东西。默认关闭。
- **完成标准：** 端点的契约文件包含新路径，指南说明开启它的代价。

**已完成**，见 #219，用于 1.4.0：`EventHistory`、Spring Boot 和 Micronaut 的 `resilience4cataevents` 端点、Quarkus Dev UI 的 *Events* 页面（[可观测性](guides/observability.md#history)、[设计](design.md#event-history)）。

## 超越 Resilience4j :id=beyond

注解处理器在代码运行之前就能看到一个方法的全部策略、它们的顺序和取值。Resilience4j 在运行时分别配置每个策略，因此无法把它们加在一起。下面各项正是利用了这一点。

### 受保护方法的清单（第 2 阶段，1.4.0） :id=manifest

**已完成**，见 #216，用于 1.4.0，默认关闭：`-Ar4c.manifest=true` 写出 `META-INF/resilience4cata/manifest/<类型>.json`（[配置](guides/configuration.md#manifest)、[设计](design.md#manifest)）。

### 时间预算（第 2 阶段，1.4.0） :id=time-budgets

**已完成**，见 #218，用于 1.4.0：`@TimeBudget("3s")`，在编译时按注解的值检查，在创建实例时按配置后的值检查（[时间预算](policies/README.md#time-budget)、[设计](design.md#time-budgets)）。

### 跨调用的截止时间（第 3 阶段，1.4.0） :id=deadlines

如今，一个受保护的方法调用另一个方法时，会把自己的全部预算都交给它。

- **内容：** 带预算的调用会开始一个截止时间，其中的受保护调用只能得到剩余的时间：重试在其延迟过去之后若已无剩余时间，就不再开始新的尝试；超时取其自身值与剩余时间中较小的那个，因此截止时间会切断开始时剩余时间少于所需的尝试。不能用于 `Mono` 和 `Flux`。
- **做法：** 像[异步启动的上下文](#context)一样传递，因此异步尝试也会保留它。它会在有截止时间的调用上读取时钟，所以必须在热路径上前后测量；没有截止时间时没有开销。
- **完成标准：** 用 `ManualClock` 对同步和异步的嵌套调用进行确定性测试，给出有无截止时间时的 JMH 数据，并有一篇指南展示如何传递来自请求头的截止时间。
- **状态：** 已在 1.4.0 完成：`Deadline` API（#293）和方法上的截止时间 `@Timeout(total = ...)`（#294）（[设计](design.md#deadlines)、[指南](guides/deadlines.md)）。

## 按需 :id=on-request

在用户带着使用场景提出需求时才实现，因为每一项都会增加需要在整个 1.x 系列中维护的 API 或模块。

- **对阻塞调用的对冲请求。** 第 2 次及之后的尝试需要自己的线程，以及一种不再等待落败者的方式；目前带 `@Hedge` 的同步方法会报 [`R4C-HDG-001`](errors.md#r4c-hdg-001)。
- **根据测得延迟确定的对冲延迟**，例如最近调用的某个百分位。它首先需要[调用指标](#call-metrics)提供的计时。
- **RxJava 3**，作为一个像 `resilience4cata-reactor` 那样构建的 `resilience4cata-rxjava3` 模块。RxJava 2 已不再维护。
- **CDI**，作为面向 Jakarta EE 运行时的可移植扩展。Quarkus 由其自己的构建时扩展覆盖。
- **Spring Cloud CircuitBreaker 实现**，让基于 Spring Cloud 的 `CircuitBreakerFactory` 编写的代码（以及 Spring Cloud OpenFeign 的熔断器开关）使用 resilience4cata 的熔断器。目前该开关应保持关闭（[OpenFeign](guides/spring-beans.md#openfeign)）。
- **小的策略选项：** 舱壁隔离中为同步调用方提供的公平等待、限流器中的 `drainPermissionsOnResult`、把熔断器转到某个状态的结果（`transitionOnResult`）。

## 不计划 :id=not-planned

- **在运行时修改配置。** 配置只解析一次，并保存在热路径上的 `final` 字段中；修改需要重启（[设计](design.md)）。
- **线程池舱壁隔离。** 它的作用是限制阻塞工作占用的平台线程。这里的异步工作在虚拟线程上启动，而返回 `CompletableFuture` 的方法上的 `@Bulkhead` 会限制调用数并让其余调用排队（[异步舱壁隔离](policies/bulkhead.md#async)）。必须在自己的线程池上运行的工作，仍然可以在受保护的方法内部提交给那个 executor。
- **缓存。** 缓存是一个独立的关注点，已有成熟的库（Caffeine、JCache、各框架的缓存）；请把缓存放在受保护的调用之前。
- **Kotlin 协程和 `Flow`。** 注解处理器是 Java 处理器，Kotlin 源码只能通过 kapt 使用它，而且按规定构建中不含 Kotlin。Kotlin 代码可以对非挂起的调用使用被包装的接口和 `Pipeline`。
- **AspectJ 和 21 之前的 Java。** 这个库的存在就是为了不需要织入，而且它的异步策略会启动虚拟线程。
