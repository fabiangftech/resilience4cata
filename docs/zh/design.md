# 设计决策

> **状态：已发布到 Maven Central，自 1.0.0 起稳定**（[更新日志](changelog.md)）。 六个 MVP 策略已端到端可用，支持同步和异步，适用于接口和带注解的类，此外还有外部配置、分类器、编程式 API、事件、快照和 testkit；参见[实现状态](#implementation-status)。初次接触？从[快速开始](start/quickstart.md)入手。本页还总结了在编写第一行代码之前（第 1 阶段）做出的设计决策。
>
> 西班牙语版本：[es/design.md](../es/design.md)

resilience4cata 是一个面向 **纯 Java 21+** 的弹性库：熔断器（circuit breaker）、重试（retry）、超时（timeout）、舱壁隔离（bulkhead）、限流器（rate limiter）和降级（fallback），通过 **注解** 声明，**无需 Spring、CDI 或 AspectJ** 即可工作，并且设计目标是 **开销低于 Resilience4j**。

## 为什么还要一个弹性库 :id=why-another-resilience-library

1. **无需框架的注解。** Resilience4j 的注解只有通过 Spring AOP、AspectJ 或 Micronaut 才能生效。SmallRye Fault Tolerance 的独立模式只支持编程式用法。没有任何主流库在纯 Java 中提供声明式弹性能力（[01 §1.3、§4.2](research/01-landscape.md)）。
2. **可度量的性能。** Resilience4j 在每次调用时都会分配内存（在其自身的 JMH 套件中，单独一个熔断器为 272 B/op），其默认滑动窗口会加锁，并且通过 JIT 无法内联的共享 lambda 来组合策略（[01 §1.7](research/01-landscape.md)、[03 §0](research/03-performance-internals.md)）。Polly v8（.NET）表明接近零内存分配是可以做到的。
3. **多配置作为一等特性**：支持继承的命名配置、profile、用户自定义的组合注解（如 `@ExternalCall`），以及无需重新编译的外部覆盖（[04 §6](research/04-api-and-configuration.md)）。

## 第 1 阶段做出的决策 :id=decisions-taken-in-phase-1

| 主题 | 决策 | 详情 |
|---|---|---|
| Java 基线 | Java 21+，在 21 和 25 上测试 | [架构](architecture.md#build-and-tooling) |
| 构建 | Gradle，使用精简的 Groovy DSL；约定插件用 Java 编写；版本目录。项目中不使用 Kotlin | [架构](architecture.md#build-and-tooling) |
| 注解机制 | **编译期注解处理器（APT）**，生成普通 Java 源码。`core` 中没有运行时代理、字节码生成或 agent | [架构](architecture.md#annotation-mechanism) |
| 框架 | 目前仅支持纯 Java | — |
| 模块 | 单词名称：`annotations`、`core`、`processor`、`config`、`testkit`、`micrometer`、`bom`，以及内部的 `benchmark`、`stress`、`examples` | [架构](architecture.md#modules) |
| `core` 依赖 | 除 JSpecify 外没有依赖（见下文） | [架构](architecture.md#modules) |
| MVP 策略 | `@CircuitBreaker`、`@Retry`、`@Timeout`、`@Bulkhead`、`@RateLimiter`、`@Fallback` | [特性](policies/README.md) |
| 性能约定 | 成功路径 0 B/op，热路径无锁，由 CI 中的 JMH 强制保证 | [特性](performance.md) |
| 文档 | `docs/en` 和 `docs/es` 中的纯 Markdown，由 Docsify 提供服务。英文为准 | [架构](architecture.md#documentation) |
| `annotations` 模块 | 与 `core` 分离 | [架构](architecture.md#modules) |
| 时长 | 字符串（`"250ms"`、`"2s"`、`"PT2S"`），由注解处理器校验 | [特性](policies/README.md) |
| Gradle 约定构建 | 名为 `conventions` 的 included build（保持单词命名规则） | [架构](architecture.md#build-and-tooling) |
| 注解处理器 | **必需。** 没有运行时代理作为后备。如果缺少生成的类，`Resilient.of` 会在启动时失败，并给出如何添加注解处理器的提示。无法加注解的代码使用 `core` 中的编程式 API | [架构](architecture.md#annotation-mechanism) |
| 注解保留策略 | `CLASS`：注解不会在运行时加载，因此 `annotations` 可以作为 `compileOnly` 依赖。如果将来增加代理后备，改为 `RUNTIME` 是兼容的变更 | [架构](architecture.md#annotation-mechanism) |
| 接口注解与实现注解 | 使用 `Resilient.of(interface, impl, registry)` 时，只有接口上的注解生效。在子类风格（`Resilient.create(Impl.class, registry)`）中——一个类只要自己声明了至少一个注解就会进入该风格——类上的注解 **优先**，按属性逐个合并：接口 < 接口方法 < 类 < 类方法（覆盖父类方法的方法优先于被覆盖的方法）。覆盖 `Object` 方法的方法只采用写在它们自身上的注解 | [架构](architecture.md#interface-vs-implementation-annotations) |
| 自调用 | 在子类风格中 **会被拦截**：`this.other()` 会经过生成的覆盖方法，因此其策略生效。在接口包装器风格中无法做到，因为用户实现内部的调用永远不会到达包装器；这一点已写入文档，需要该能力的用户应改为给非 final 类加注解 | [架构](architecture.md#self-invocation) |
| 空值注解 | JSpecify 作为 `core` 的真实（`api`）依赖：这是“零依赖”的唯一例外。它是一个只有几 KB 的纯注解 jar，为 IDE、Kotlin 和 NullAway 提供空值信息 | [架构](architecture.md#modules) |
| 热重载 | **不支持。** 注册表（registry）构建完成后配置即不可变；修改配置意味着重启应用。这使得热路径上的每个配置值都保存在 `final` 字段中 | [特性](guides/configuration.md) |
| 坐标 | 域名 `resilience4cata.dev`：Maven groupId `dev.resilience4cata`，根包 `dev.resilience4cata` | [架构](architecture.md#modules) |

## 1.0 的 API 决策 :id=api-decisions

在冻结前评审 API 时做出（[1.0 计划](plan-1.0.md)，第 1 阶段）。每一项都有意保留了当前的 API；1.0 之后再修改将需要新的主版本，除非该修改是纯新增的。

| 主题 | 决策 | 原因 |
|---|---|---|
| `@Timeout` 没有 `name` | 保留 | 超时没有值得按名称共享的状态；其 `value` 就是时长。以后添加 `name` 属于新增 |
| 构建器的列表参数（`retryOn(List<Class<? extends Throwable>>)`） | 保留 | 在调用处直接写 `List.of(A.class, B.class)` 能推断出正确的类型；只有类型为 `List<Class<? extends Exception>>` 的变量会被拒绝。为了放宽到 `Collection<…>` 而给每个列表属性增加第二种形式并不值得 |
| 参数顺序：`Resilient.of(type, delegate, registry)`、`Resilient.create(type, registry, args…)`、`Pipeline.builder(registry, id)` | 保留 | `create` 以构造函数的可变参数结尾，因此 registry 不能放在最后；`of` 和 `create` 都以类型开头，而 `Pipeline.builder` 没有类型可以放在开头 |
| 注解枚举 `LimitAlgorithm` 与 `AdaptiveLimitConfig.Algorithm` | 保留 | 注解枚举是顶层类型，单独叫 `Algorithm` 会含糊不清；配置枚举是嵌套类型，由配置的名称来限定。重命名配置枚举还会破坏由 0.13.0 生成、引用了它的代码 |
| 快照的结构（重试、超时和对冲请求的快照内嵌 `config`；舱壁隔离、限流器和自适应限流复制少量字段；熔断器的快照两者都没有） | 保留 | 每个快照携带运维人员在实时计数旁边会去看的内容；以后可以增加组件（保留旧构造函数），因此缺少的字段以后仍可加入 |
| 在窗口达到 `minimumCalls` 之前，`CircuitBreakerSnapshot` 的比率为 `-1` | 保留 | 已在 record 上写明，端点的 JSON 中显示的也是同样的 `-1`。以后可以添加 `hasRates()` 访问器 |
| `Pipeline.Builder.retry(String)` 与 `retry(Consumer)` 并存（每个策略都有相同的成对方法） | 保留 | `retry(null)` 存在歧义，但 null 在那里从来不是有意义的参数；`retry(String, Consumer)` 接受可为 null 的 consumer |
| `LockedOverride.policy` 是 `String` | 保留 | 它是策略的配置键（`retry`、`circuitBreaker`、…），与用户在属性文件中写的文本相同 |
| 两个名为 `ExhaustedResult` 的枚举（`Pipeline.ExhaustedResult`，以及注解中的那个，后者还有 `INHERIT`） | 保留 | 它们位于不同的模块，很少被同时导入；注解需要 `INHERIT`，而 pipeline 不能有它 |
| 三个集成的开关名称：`resilience4cata.spring.*` 和 `resilience4cata.micronaut.*`，而 Quarkus 是 `quarkus.resilience4cata.*`；Spring 用 `wrap` 和顶层的 `exclude`，Quarkus 用 `beans.enabled` 和 `beans.exclude`，Micronaut 没有总开关；健康检查在 Spring 中用 `management.health.resilience4cata.enabled` 关闭，而在 Micronaut 和 Quarkus 中用扩展自己的 `health.enabled` | 保留，有意为之 | 每个集成都遵循各自框架的惯例：Quarkus 扩展的配置位于 `quarkus.` 之下，Spring Boot 在 `management.health.` 下关闭健康指示器，Micronaut 只包装标注了 `@ResilientBean` 的 bean，因此没有需要开关的东西。统一的名称会让每个集成在自己的框架里显得格格不入。重命名会破坏 `contract/` 文件锁定的配置；以后可以添加别名 |

## 实现状态 :id=implementation-status

| 部分 | 状态 |
|---|---|
| `@Retry` | **已端到端完成**：注解、注解处理器的校验和代码生成、`RetryPolicy` 运行时、带默认值和命名配置的注册表、组合注解、类型级和方法级合并 |
| `@CircuitBreaker` | **已端到端完成**：基于计数和基于时间的窗口、无锁状态机、带 `maxWaitInHalfOpen` 的半开探测、慢调用、`recordOn`/`ignoreOn`、按 `name` 共享实例、嵌套在 `@Retry` 内部，以及通过 `registry.circuitBreaker(id)` 调用 `forceOpen`/`disable`/`reset` |
| `@Timeout` | **已端到端完成**（异步：见 *异步方法*）。同步方法：调用留在调用方线程上，一个共享的看门狗线程在调用超时时中断它（精度：`timeout / 16`，1–50 ms，从不提前）；之后中断标志总会被清除。按每次尝试生效，位于熔断器内部 |
| `@Bulkhead` | **已端到端完成**：基于 `maxConcurrent` 的信号量式限制；`maxWait = "0"` 时是一个无锁计数器，拒绝只做读取，否则是一个非公平信号量，用同一个计数器表示空闲槽位，并在不发生 pinning 的情况下挂起等待的虚拟线程；按 `name` 共享实例；位于最内层，因此只在方法运行期间占用槽位，等待槽位的时间计入 `@Timeout`。`maxWait > 0` 的异步方法以非阻塞方式等待：按 FIFO 排队，直接获得释放出的槽位（调用在新的虚拟线程上开始），并在 `maxWait` 之后被拒绝；同步和异步调用方共享槽位，两者之间大致公平 |
| `@RateLimiter` | **已端到端完成**：在一个 `long` 上用 GCRA（通用信元速率算法）实现每个 `period` 内 `permits` 个许可：空闲一段时间后最多突发 `permits` 个，之后每隔 `period / permits` 一个许可；没有后台线程，拒绝只做读取。配置 `maxWait` 时，调用预留下一个许可并睡眠到该许可到期；被中断的等待会归还许可。按 `name` 共享实例，可通过 `registry.rateLimiter(id)` 查看。该层位于熔断器内部，因此被熔断器拒绝的调用不会消耗许可 |
| `@Fallback` | **已端到端完成**（异步：见 *异步方法*），作为最外层，因此也能看到拒绝（`CallNotPermittedException`、`BulkheadFullException`、`RateLimitExceededException`、`CallTimeoutException`）。两种形式，都在编译期检查：一个有类型的处理器类（`FallbackHandler<T>`，`T` 可赋值给返回类型，public 无参构造函数，每个方法一个实例），它接收一个包含失败、尝试次数和参数的 `FallbackContext`；或者是带原始参数外加一个可选异常参数的同级方法，最具体的异常类型优先。使用接口包装器时，同级方法必须是 `default`、抽象或 `static` 的接口方法，因为生成的类无法调用 private 方法。`applyOn`/`skipOn` 过滤失败（`skipOn` 优先）。与 `@Retry` 一起使用时，降级在重试循环放弃的地方运行，因此无需在成功路径上分配任何内存就能知道尝试次数。处理器抛出的受检异常，如果方法声明了它就重新抛出，否则包装为 `UndeclaredThrowableException`。支持泛型方法：同级方法声明相同的类型参数（按位置，边界相同），并以显式类型实参调用；只有当结果类型不依赖于方法的类型参数时，处理器类才可用 |
| `@Hedge` | **已完成（仅异步）**，于 0.4.0：在 `delay` 时间内没有结果时再次发起同一调用，或者在出现 `hedgeOn` 中的失败后立即发起；第一个成功的胜出，其他尝试会通过每一个内层策略被取消（熔断器不做记录，舱壁隔离释放槽位）。每次调用一个表示进度的 `int`，通过 compare-and-set 修改，恰好决定一次结果；延迟在无锁异步定时器上执行（在 `ManualClock` 上则是精确的）；对冲预算（默认开启）限制额外负载。在同一方法上与 `@Retry` 互斥；同步方法目前是编译错误（[特性](policies/hedge.md)） |
| `@AdaptiveLimit` | **已完成**，于 0.6.0，同步和异步：一个限额会自行变化的舱壁隔离，在 `minLimit` 和 `maxLimit` 之间，根据调用的延迟调整（Netflix concurrency-limits：默认的 `GRADIENT2`，或 `AIMD`），每个窗口由窗口结束后完成调用的那个线程重新计算一次；丢弃（`dropOn`：默认是超时和舱壁已满）会让 AIMD 回退；仅支持快速失败，暂不支持 Vegas（[页面](policies/adaptive-limit.md)） |
| 异步方法 | 所有策略 **均已完成**：返回 `CompletionStage<T>` 或 `CompletableFuture<T>` 的方法会使用异步管道，由返回类型决定（无需额外注解）。在委托返回 stage 之前抛出的异常，或返回 `null` stage，都算作调用失败。重试是被调度的，从不睡眠：第一次尝试在调用方线程上运行，后续尝试在新的虚拟线程上运行。超时以 `CallTimeoutException` 让 future 失败，并取消迟到的 stage（`Future.cancel`）；它运行在一个无锁定时器上（条带化收件箱，每种时长一条通道，通过状态 CAS 取消），从不提前触发，最多迟约两个 tick（tick = 最短异步超时 / 16，1–50 ms），已经完成的 stage 会跳过定时器。舱壁隔离会一直占用槽位直到 stage 完成。限流器的 `maxWait` 预留许可，并在许可到期时以非阻塞方式开始调用。降级可以返回 `T` 或 `T` 的 stage。整个库只有一个守护定时器线程；它触发的一切都在虚拟线程上运行。支持通配符 stage（`CompletionStage<? extends X>`、`CompletableFuture<?>`）：策略、降级和分类器使用上界 `X`，降级也可以返回 `CompletionStage<? extends X>`。限制：不支持 `? super X` 或自定义 stage 类型。取消返回的 future 会取消委托的 stage，每一层都会释放自己持有的东西：舱壁释放槽位，断路器不记录任何结果，不会留下待执行的超时或退避，不会再开始新的尝试，也不会运行回退（`AsyncCancellationEndToEndTest`，`Pipeline.executeAsync` 同样如此） |
| `@Retry` / `@CircuitBreaker` 上的 `classifier` | **已完成**，同步和异步：一个 `Classifier<T>` 同时对结果和异常做出判断（`SUCCESS`、`FAILURE`、`IGNORE`），在编译期检查，每个方法一个实例。它取代 `retryOn`/`recordOn`（两者组合是编译错误）；`abortOn`/`ignoreOn` 仍然优先。`FAILURE` 结果会被重试，尝试次数用尽时原样返回（无 `@Fallback` 时），或者在 `onExhaustedResult = THROW` 时作为 `ResultRejectedException` 抛出并交给 `@Fallback`。抛出异常的分类器（无论是重试的还是熔断器的）会立即结束调用，并产生 `GaveUp` 事件（`CLASSIFIER_FAILED`）。没有分类器的方法生成的代码与之前相同（[特性](guides/classifiers.md)） |
| 编程式 API（`Pipeline`） | **已完成**：从 `ResilienceRegistry` 构建的不可变 pipeline，用于无法加注解的代码；策略、顺序和语义与生成的代码相同，支持同步和异步，带降级和分类器，`run(...)` 用于没有结果的调用，返回 stage 的异步降级，以及 `onExhaustedResult`；同步成功路径无内存分配（[特性](guides/pipeline.md)） |
| 事件与快照 | **已完成**：有类型的 sealed 事件（熔断器状态转换和拒绝、重试、超时、舱壁隔离和限流器拒绝、降级），在注册表构建器上注册，没人监听时没有开销；`registry.snapshot()` 以及各 handle 上的 `snapshot()` 返回只读 record（[特性](guides/observability.md)） |
| 测试支持（`testkit`） | **已完成**：`ManualClock` 通过 `Builder.ticker(...)` 驱动重试、熔断器、限流器、同步和异步超时、同步和异步舱壁等待以及异步延迟；通过 `Builder.random(...)` 使用带种子的抖动（[特性](guides/testing.md)） |
| 带注解的类（子类风格） | **已端到端完成**，同步和异步：声明了弹性注解的非 final 类会得到一个生成的 `<Class>$Resilient extends <Class>`，通过 `Resilient.create(Type.class, registry, constructorArgs...)` 或 `new Type$Resilient(registry, ...)` 创建。只有带策略的方法会被覆盖，每个都以 `super.method(...)` 结尾，因此自调用（`this.other()`）会被拦截。所实现接口和父类上的注解按属性逐个合并：接口 < 接口方法 < 类 < 类方法。final、sealed、abstract、内部类和 private 类、record、枚举，以及在方法级加了注解的 final 方法都是编译错误。只实现了带注解接口的类不会被处理：它通过 `Resilient.of` 获得接口的策略（[特性](guides/annotated-classes.md)） |
| 外部配置（`config` 模块） | **已完成（MVP）**：properties 文件、classpath 资源、环境变量（`R4C_…`）和系统属性（`r4c.…`）；默认值、命名配置、`extends`、profile、按实例覆盖（`instances.<id>.*`，优先于注解值）；同时在代码中和外部定义的命名配置按属性逐个采用外部值；严格校验，一次性报告所有问题，附带来源和“did you mean”（[特性](guides/configuration.md)），以及用于检查不匹配任何实例的覆盖 id 的 `verifyInstances(registry)`。；注解上的 `locked = true` 让其值不被按实例覆盖改变（[锁定](guides/configuration.md#locking-an-instance)）。尚未支持：YAML |
| Gradle 增量处理注册 | **已完成**：注解处理器注册为 isolating（`META-INF/gradle/incremental.annotation.processors`）；每个生成的类以被包装的接口作为唯一的 originating element，因此编辑一个无关文件只会重新编译该文件，编辑一个 bundle、处理器类或父接口只会重新处理使用它的接口 |
| JMH 基准测试 | 重试（一个和四个服务）、熔断器（计数和时间窗口）、超时、舱壁隔离和限流器（1 和 4 个线程）、异步方法、分类器以及编程式 `Pipeline`，与 Resilience4j 对比；完整的基线与新版本对比通过 `infra/bench.sh` 在 AWS 上并行运行（[基准测试](benchmarks.md)） |
| jcstress（`stress` 模块） | **已完成**：21 个针对无锁策略的 jcstress 测试（舱壁计数器、限流器突发和归还、熔断器状态转换和 quiet 状态、超时/看门狗的 stamp 协议、熔断器转换事件恰好发布一次），经过变异检查（18 个变异体捕获了 17 个；超时调用结束处一个仅 release 语义的 CAS 有测试守护，但在这台 Mac 上未能复现）。使用 `./gradlew :stress:jcstress -Pjcstress="-m quick"` 运行；`./gradlew build` 只编译它们 |
| 错误码 | **已完成**：每一个注解处理器诊断（`R4C-APT/ATR/CMP/ASY/CLS/FB/SUB`）、运行时包装和 pipeline 错误（`R4C-RT`）、注册表和策略配置错误（`R4C-REG`：无效值、未知或重复的命名配置、冲突的共享实例、未知的实例 id，附带“Did you mean …?”）以及配置问题（`R4C-CFG`）都有一个稳定的错误码，并在[错误参考](errors.md)中有一节，包含错误示例和修复方法；构建会编译注解处理器的示例 |
| 发布 | Maven Central 的配置已就绪（`r4c.publish`、`bom`、`centralBundle`）；已发布 0.1.0 到 0.13.0（`release.yml`）——参见[发布](releasing.md) |
| 用户指南 | **已完成**：[入门](start/quickstart.md)，每个代码片段都由 `examples/.../GuideTest.java` 编译并运行；GitHub 上的根目录 `README.md` |
| CI（GitHub Actions） | **已完成**，在 GitHub 上：每次 push 和 PR 在 JDK 21 和 25 上运行 `build`（`./gradlew build -PtestJdk=N`），每个 PR 运行 `alloc-gate`（`./gradlew :benchmark:allocationCheck`：40 个基准测试对照 `benchmark/allocation-budgets.properties` 中的 B/op 预算），每次 push 到 main 之后以及每晚运行 `stress`（jcstress quick，在 x86 和 ARM 上），每周运行 `stress-default`（jcstress 默认模式，在 x86 和 ARM 上），`stress-mutants`（手动：一次削弱一个保护条件并检查 jcstress 能否捕获，在 x86 和 ARM 上），每晚运行 `fuzz`（使用新种子运行模型测试和注解处理器的模糊测试），每周运行 `soak`（每个策略在负载下运行 2 小时，一个 Spring Boot、一个 Micronaut 和一个 Quarkus 应用各运行一小时，检查没有任何东西增长：[浸泡测试](benchmarks.md#soak-test)），每周运行 `mutation`（针对 `core`、`processor`、`config` 和 `reactor` 单元测试的 PIT 变异测试，报告没有被任何测试检测到的变异体），每周运行 `canary`（在项目采用之前，用每条框架版本线的最新发布运行框架模块的检查：[canary](verification.md#canary)），`sonar`（带覆盖率的 SonarCloud），在涉及构建或注解处理器的 PR 上运行 `consumer`（像用户那样，由一个 Gradle 项目和一个 Maven 项目在 class path 和 module path 上安装并使用已发布的构件），对工作流文件运行 `actionlint`；`release`（手动，在 `v<version>` 标签上）先运行完整的 `build`；Dependabot 负责版本目录和 actions，后者固定到提交 SHA |

## 异步启动的上下文（1.4.0） :id=context

状态：维护者已于 2026-12-04 **批准**，三项选择均按提议：这套 API、这些失败规则，以及放在 `resilience4cata-micrometer` 中的 Micrometer 桥接。core 从第 2 步起已实现（[步骤](#context-steps)）；下面的 API 是公开的，并会在整个 1.x 系列中保留（[路线图](roadmap.md#context)）。

### 问题 :id=context-problem

异步调用可能会在调用方从未见过的线程上继续执行。以下是库稍后启动工作的地方，每一处都在新的虚拟线程上（`Threads.startVirtual`）：

| 位置 | 由谁启动 | 目前捕获的内容 |
|---|---|---|
| 重试的下一次尝试（`RetryPolicy.AsyncAttempts`） | 共享的延迟定时器（`AsyncSupport.later`） | 上下文类加载器，在 `later` 中 |
| 对冲请求的下一次尝试（`HedgePolicy`），在其延迟之后，或在失败后立即发起 | 异步定时器，或 `later(0, …)` | 上下文类加载器 |
| 限流器的延迟启动（`RateLimiterPolicy.DelayedStart`） | `later(wait, …)` | 上下文类加载器 |
| 排队的舱壁隔离调用获得其槽位（`BulkheadPolicy`、`BulkheadWaiters`） | 释放槽位的那个调用 | 上下文类加载器，在创建等待者时 |
| 异步超时触发（`TimeoutTimer`） | 超时定时器 | 上下文类加载器，在条目被推入时 |

新线程不会继承任何 thread-local 值，这是有意为之（[异步方法](guides/async.md)）：启动它的线程属于另一个调用。因此 MDC、追踪 span、安全和区域设置的 thread-local 在尝试中、在策略的回调中、在降级中，以及在调用方于该线程上完成的依赖 stage 中都会缺失。同一个请求的日志和追踪会在没有任何错误的情况下丢失上下文。

为这份设计阅读代码时发现了一个相关的 bug。上下文类加载器本应是调用方的，正如[异步方法](guides/async.md)所说。但重试以及失败后的对冲请求是在 `later` 中捕获它的，而 `later` 运行在失败尝试的 stage 的回调里。当 stage 在另一个线程（例如 HTTP 客户端的线程）上完成时，类加载器就是那个线程的。下面的设计用一次捕获同时修复这两个问题。

### 设计 :id=context-design

**在调用开始时于调用方线程上捕获。在新线程上围绕工作进行恢复。之后撤销。**

```java
package dev.resilience4cata;

/** Carries a thread's context into the work the library starts on another thread for an asynchronous call. */
@FunctionalInterface
public interface ContextPropagator {

    /** On the caller's thread, when an asynchronous call starts. Must not hold anything that needs releasing. */
    Snapshot capture();

    @FunctionalInterface
    interface Snapshot {
        /** On the thread that runs the work, before it; the scope is closed after the work, on the same thread. */
        Scope restore();
    }

    @FunctionalInterface
    interface Scope extends AutoCloseable {
        @Override
        void close();
    }
}
```

在注册表上注册，按给定的顺序：

```java
ResilienceRegistry registry = ResilienceRegistry.builder()
        .contextPropagator(mdc)
        .contextPropagator(tracing)
        .build();
```

- **存放位置：**`PolicyEnvironment` 持有注册表的传播器，在构建时组合成一个；没有传播器时为 `null`。策略把它复制到一个 `final` 字段中，就像对时钟那样。
- **何时捕获：**在每个可能稍后启动工作的策略（重试、对冲请求、带 `maxWait` 的限流器、带 `maxWait` 的舱壁隔离、异步超时）的每次异步调用开始时，在调用方线程上，捕获到调用已有的状态对象中（`AsyncAttempts`、对冲请求的调用、`DelayedStart`、舱壁隔离的等待者、定时器条目）。快照在那里取代类加载器字段：类加载器成为快照的一部分，在同一时刻被捕获，从而修复上面的 bug。
- **在哪里恢复：**在 `Threads.startVirtual` 中，围绕任务：`try (Scope s = snapshot.restore()) { task.run(); }`。使用 `ManualClock` 时，任务在推进时钟的线程上运行，因此 `close()` 在那里很重要：它会把该线程原有的值放回去。
- **嵌套策略：**内层策略的异步启动在外层策略已恢复的上下文中运行，因此它会再次捕获相同的值。每一层每次调用捕获一次；只在最外层捕获一次需要新的生成代码，而由旧版注解处理器生成的代码必须能在这个 core 上继续工作。
- **同步调用：**什么都不做。它们的重试会睡眠，超时运行在调用方线程上。
- **Reactor：**不变。`Mono` 和 `Flux` 方法已经把 Reactor 的上下文传递给每次尝试，而 Reactor 自身的自动上下文传播在那里覆盖了 thread-local。
- **被取消的调用：**从未被恢复的快照会被丢弃。这就是 `capture()` 不能持有资源的原因。

### 传播器中的失败 :id=context-failures

- `capture()` 抛出异常：发生在调用方线程上，在策略开始调用时、开始任何尝试之前。在最外层策略中，异常会像它调用的任何代码抛出的那样到达调用方；在内层策略中，外层策略看到的是一次失败的尝试，与调用抛出的任何异常一样。
- `restore()` 抛出异常：没有任何尝试会在没有上下文的情况下开始。调用以该异常失败（尚未开始的尝试永远不会开始），因此不会有调用永远等待。只负责结束调用的工作（触发的异步超时、到期的舱壁隔离等待）仍会结束它，异常交给线程的未捕获异常处理器。
- `close()` 抛出异常：工作已经结束，其结果已设置，因此异常交给线程的未捕获异常处理器。

### 开销 :id=context-cost

- **没有传播器时：**在每个可能稍后启动工作的层中，每次异步调用一次 `null` 检查。状态对象保持原有大小：快照字段取代了类加载器字段。
- **有传播器时：**`capture()` 的开销，每次调用每层一次，对于没有稍后启动任何工作就结束的调用（第一次尝试就成功的重试）也是如此。只在调度工作时才捕获会读到错误的线程，正如类加载器的 bug 所示。MDC 的 `getCopyOfContextMap()` 每次捕获都会分配一个 map。
- **合并前测量：**异步基准测试在一个和四个线程下、修改前后的 JMH 数据，以及没有传播器时分配门禁保持不变。

### 集成 :id=context-integrations

- **Spring Boot、Micronaut、Quarkus：**注册每一个 `ContextPropagator` bean，按框架自身的排序方式排列（Spring Boot 上是 `@Order`/`Ordered`，Micronaut 上是 `@Order`，Quarkus 上是 `@Priority`，优先级最高的在前）。定制器在它们之后运行，因此仍可以再添加一个。
- **Micrometer 的上下文传播：**`resilience4cata-micrometer` 提供 `MicrometerContextPropagator.create()`，基于 `io.micrometer:context-propagation` 的 `ContextSnapshotFactory`。它用一个传播器携带该库知道的所有值（通过其 SLF4J 访问器的 MDC、Micrometer 的观测和追踪）。`create(ContextSnapshotFactory)` 可接受另一个 `ContextRegistry` 或 `clearMissing(true)`。该依赖保持可选（`compileOnly`、`requires static`），因为 Spring Boot 和 Micronaut 应用通常已经有它。
- **自行注册（1.4.0）：**Micronaut 声明一个其 `PropagatedContext` 的传播器（它就在 Micronaut 的 core 中），默认开启：没有上下文的调用方捕获一个共享的空快照，有上下文的调用方只多花几纳秒，且不分配内存。当类路径上同时有 `resilience4cata-micrometer` 和 `io.micrometer:context-propagation` 时，Spring Boot 声明一个 `MicrometerContextPropagator` bean（按名称的 `@ConditionalOnClass`、`@ConditionalOnMissingBean`），但仅在 `resilience4cata.spring.context-propagation.enabled=true` 时：`captureAll()` 在每次异步调用时分配 180 到 210 B，包括第一次尝试就成功的调用，而这正是热路径规则所保护的成功路径（[基准测试](benchmarks.md#context-defaults)）。在 `micronaut.propagation=scoped-value` 时不注册 Micronaut 的传播器，因为那时 `PropagatedContext.propagate()` 会抛出异常；这样这些应用会在没有上下文的情况下继续工作，而不是每次调用都失败。当存在 `quarkus-opentelemetry` 时，Quarkus 注册一个 `OpenTelemetryContextPropagator`（来自 `resilience4cata-opentelemetry`），默认开启（`quarkus.resilience4cata.context-propagation.enabled`，构建时）：OpenTelemetry 的上下文就是它的 tracing，而在我们的虚拟线程上（没有 Vert.x 上下文），Quarkus 的上下文存储会退回到 thread-local。SmallRye Context Propagation 在其 SPI 之外不提供按作用域的捕获与恢复，因此不携带其他内容。Micronaut 的 tracing 把 OpenTelemetry 的上下文作为 `PropagatedContext` 的一个元素保存，因此它的传播器已经携带了 span。
- **指南：**在[异步方法](guides/async.md)中增加一节，包含一个手写的 MDC 传播器，以及 Micrometer 的传播器。

### 测试 :id=context-tests

- 首先，一个目前会失败的测试：一个被重试的异步调用，其 stage 在另一个线程上完成，检查下一次尝试的类加载器。
- 针对上表每一行的确定性测试，使用 `ManualClock` 和包私有接缝：值在尝试、降级和依赖 stage 中被恢复，之后被移除；在工作开始前被取消的调用从不恢复；三个方法各自的失败。
- 由上一个发布版本生成的代码在这个 core 上运行（`-Pr4c.generatedBy=baseline`），同样获得传播，因为它位于 core 中。
- 对新路径进行变异测试（`:mutation:pitest`）。

### 步骤 :id=context-steps

1. 本设计已获批准（#202）。
2. `core`：API、捕获和恢复、类加载器修复、测试和 JMH 数据。已完成。
3. 各集成的 bean，以及 Micrometer 传播器。已完成。
4. 指南，覆盖每种语言。已完成。

## 调用与延迟指标（1.4.0） :id=call-metrics

状态：维护者于 2026-12-04 **批准**：三种策略及其结果、每个实例的配置键、每种结果一个计数和一个总耗时，以及同步重试的成功只由 1.4.0 处理器生成的代码计数（[路线图](roadmap.md#call-metrics)）。首次测量后，维护者选择用两个键代替一个，使计数永远不必为读取时钟付出代价（[开销](#call-metrics-cost)）；在实现导出器之前，又选择用耗时计数器代替计时器（[如何保存](#call-metrics-storage)）。已在 #209 和 #210 中完成。

### 计数内容 :id=call-metrics-outcomes

| 策略 | 指标（Micrometer、OpenTelemetry），标签 `outcome` | 结果 |
|---|---|---|
| Circuit breaker | `r4c.circuitbreaker.calls` | `success`、`failure`、`ignored`：breaker 对调用的分类 |
| Retry | `r4c.retry.calls` | `success_without_retry`、`success_with_retry`、`failure_without_retry`、`failure_with_retry` |
| Timeout | `r4c.timeout.calls` | `success`、`failure`、`timeout` |

- **拒绝**仍记录在 `r4c.calls.rejected` 中：被拒绝的调用从未执行，没有耗时。
- **重试的耗时**涵盖所有尝试及其间的等待，即调用方等待的时间。被 classifier 拒绝且没有剩余重试的结果算作失败，classifier 抛出异常也一样。
- **被取消的调用**不计数，与 breaker 对其窗口的处理一致。
- **禁用的超时**不计任何内容：它没有要计时的层。
- **共享同一 timeout id 的调用点**各自拥有自己的 timeout（不同于其他策略，那些策略的实例由调用点共享），但计入第一个调用点的计数器，以便句柄和导出器能看到每一次调用；由第一个调用点的键决定。

### 如何开启 :id=call-metrics-switch

- **每个实例两个键**，默认 `false`，与其他键一样通过默认值和命名配置继承，也可在 builder 中设置（`CircuitBreakerConfig.Builder.recordCalls(true)`）：
  - `recordCalls`（`defaults.circuitBreaker.recordCalls`、`instances.<name>.retry.recordCalls` 等）按结果统计调用次数。不读取时钟。
  - `recordLatency` 同样计数，并按结果累计耗时。每次调用读取两次时钟。
- **导出器跟随它：**Micrometer 和 OpenTelemetry 导出开启了该键的实例，没有单独的开关。关闭该键的实例不会导出任何新内容。
- **在代码中：**`CircuitBreakerHandle.callStats()`、`RetryHandle.callStats()` 和 `TimeoutHandle.callStats()` 返回一个 `CallStats`（`outcomes()`、`count(outcome)`、`timed()`、`totalNanos(outcome)`），两个键都关闭时返回 `null`。

### 如何保存 :id=call-metrics-storage

- **每种结果一个用于计数的 `LongAdder`**，开启 `recordLatency` 时再加一个用于纳秒总和，放在仅当某个键开启时才存在的 `CallCounters` 对象中。分段计数器避免同时计数的线程写入同一缓存行。
- **导出为两个计数器，没有直方图：**指标模块在采集时读取这些 adder。对开启了任一键的每个实例，`r4c.<policy>.calls` 统计调用次数（`FunctionCounter`，在 OpenTelemetry 中为 observable counter）；开启 `recordLatency` 时，`r4c.<policy>.calls.duration` 以秒为单位累计其耗时；平均耗时由两者的速率相除得到。最初的计划是在开启 `recordLatency` 时使用 `FunctionTimer`，但那样会把开启和未开启它的实例的计数放进两个 Prometheus 序列（`r4c_retry_calls_total` 和 `r4c_retry_calls_seconds_count`），而且 OpenTelemetry 无法让同一个名称对应两种仪器类型。百分位数需要分桶，之后可以添加而无需改动这里的任何内容。
- **时钟：**仅在 `recordLatency` 开启时，每次调用在开始和结束时各读取一次 registry 的时钟（测试中为 `ManualClock`）。breaker 仅在慢调用检测或 `recordLatency` 需要时才在开始时读取时钟。timeout 的异步截止对象仅在此时于子类中保存开始时间，因此关闭时对象不会变大。

### 生成的代码 :id=call-metrics-generated

breaker 和 timeout 通过生成的代码已经调用的方法看到每次调用，因此旧版处理器生成的代码也能得到计数。成功的同步重试不会调用 core：循环直接返回。1.4.0 处理器在返回前添加 `RetryPolicy.onSuccess(attempts, start)`，并将开始时间传给 `pause` 和 `onClassifierFailure`，以便计入被中断的等待和 classifier 失败。这将生成代码的级别提升到 3（`Abi`、`ReactorAbi`）。对于旧版处理器生成的代码，同步重试只计失败、不计成功：文档会说明需用 1.4.0 处理器重新构建。异步重试位于 core 中，无论生成代码的版本如何都会完整计数。

### 开销 :id=call-metrics-cost

- **关闭时：**三种策略中每次调用对一个 `final` 字段做一次 `null` 检查。无分配，不读时钟。
- **`recordCalls`：**每次调用、每个策略做一次分段累加；每个 adder 创建好其单元后不再分配。
- **`recordLatency`：**多读取两次时钟，并多做一次分段累加。在笔记本上的首次测量显示，读取时钟的开销远高于累加，四线程时更甚：因此分为两个键。数据见[基准测试](benchmarks.md#call-metrics)。
- **合并前测量：**JMH 单线程和四线程，修改前后，键关闭和开启（`CallStatsBenchmark`），且键关闭时分配门禁不变。

### 步骤 :id=call-metrics-steps

1. 本设计；两个配置键、core 中的计数、处理器的 `onSuccess`、测试和 JMH 数据。
2. Micrometer 和 OpenTelemetry 导出器、`contract/metrics.txt` 以及文档：FAQ、迁移页面和指标指南。

## 尝试指标（1.4.0） :id=attempt-metrics

状态：维护者于 2026-12-16 **批准**（[计划](plan-1.0.md)中的 R2-METRICS-2）：按实例统计重试的尝试次数，按序号和结果计数并计时，与调用计数并存（[见上文](#call-metrics)）。hedge 的尝试留到 1.5。

### 计数内容 :id=attempt-metrics-outcomes

| 指标（Micrometer、OpenTelemetry） | 类型 | 标签 |
|---|---|---|
| `r4c.retry.attempts` | counter（`{attempt}`） | `name`、`attempt` = `1` \| `2` \| `3` \| `4+`、`outcome` = `success` \| `failure` \| `rejected` |
| `r4c.retry.attempts.duration` | counter，秒 | `name`、`attempt`、`outcome` |

- **每次实际执行的尝试计数一次**，在其结束时：第三次尝试成功的调用计为尝试 `1` `failure`、`2` `failure` 和 `3` `success`。
- **`rejected`** 是以 `CallRejectedException` 结束的尝试：内层的 circuit breaker、bulkhead、rate limiter 或 adaptive limit 拒绝了它，或者[截止时间](guides/deadlines.md)已过。它没有在受保护的方法中花费时间。其他所有失败都是 `failure`，被 classifier 拒绝的结果和抛出异常的 classifier 也一样。
- **`attempt` 标签**最多到 `maxAttempts`，第 4 次及以后的尝试共用 `4+`，因此无论 `maxAttempts` 是多少，一个重试每个指标最多有十二个序列。
- **尝试的耗时**只包括该尝试本身，不含下一次尝试之前的等待。调用计数的耗时（[见上文](#call-metrics-outcomes)）涵盖所有尝试和等待。
- **禁用的重试**将其唯一一次尝试计为尝试 `1`。
- **被取消的异步尝试**不计数，与被取消的调用一样。
- **`Flux` 方法的尝试**覆盖其流直到第一个元素，即重试确定采用它的时刻。

### 如何开启 :id=attempt-metrics-switch

- **每个重试一个键**，`recordAttempts`，默认 `false`：`defaults.retry.recordAttempts`、`instances.<name>.retry.recordAttempts`、命名配置，或 `RetryConfig.Builder.recordAttempts(true)`。与 `recordCalls` 一样，没有注解属性。
- **单独开启时只计数**，不读取时钟。**同时开启 `recordLatency`** 时还会为每次尝试计时；最后一次尝试与调用共用调用结束时的那次时钟读取，每次被重试的尝试多花两次读取：它的结束，以及等待之后下一次尝试的开始。
- **这些键相互独立：**`recordLatency` 会开启调用计数（与 `recordCalls` 一样），但不会开启尝试计数；`recordAttempts` 不会开启任何调用计数。
- **在代码中：**`RetryHandle.attemptStats()` 返回一个 `AttemptStats`（`attempts()`、`outcomes()`、`count(attempt, outcome)`、`timed()`、`totalNanos(attempt, outcome)`），该键关闭时返回 `null`。
- **导出器跟随它**，没有单独的开关：开启了 `recordAttempts` 的实例导出 `r4c.retry.attempts`，从一开始就为每个尝试和结果各提供一个序列；`.duration` 序列仅在同时开启 `recordLatency` 时导出。

### 为什么是总和而不是直方图 :id=attempt-metrics-sums

Polly 将每次尝试的耗时报告为直方图（`resilience.polly.strategy.attempt.duration`，附带尝试序号以及是否被处理）。这里与调用计数一样，每个序列一个计数和一个总耗时：一次尝试的平均耗时是后者的速率除以前者的速率，而计数无需分桶就能回答计划提出的问题（第三次尝试是否曾经开始过？）。按尝试和结果划分的直方图会把十二个序列乘以分桶数，而且每次尝试写入直方图的开销高于一次分段累加。分桶以后可以在单独的键下添加，而无需改动这些指标。

### 生成的代码 :id=attempt-metrics-generated

同步重试的循环位于生成的代码中，因此必须由它说明每次尝试何时开始：1.4.0 处理器在 `r4c$start` 旁保留一个 `r4c$attemptStart`，用 `pause(delay, attempts, start)` 现在返回的值设置它，并将其传给 `onSuccess`、`onFailure`、`onFailedResult` 和 `onClassifierFailure`（三个新的重载；1.4 中不接受尝试开始时间的方法被就地修改，因为还没有任何发布版本包含它们）。开始时间为 `0` 表示“不记录”：旧版生成代码调用的方法传入的就是它，因此 1.4.0 之前生成的同步重试不计任何尝试，而不是只计失败、不计成功。生成代码的级别仍为 3（`Abi`）：它与调用计数在同一版本中发布。异步重试、`Mono` 和 `Flux` 方法（经由 `executeAsync`）以及 `Pipeline` 的循环位于 core 中，无论生成代码的版本如何都会统计尝试。

### 如何保存及其开销 :id=attempt-metrics-cost

- **每个尝试标签和结果一个 `LongAdder`**（开启 `recordLatency` 时再加一个用于纳秒），放在仅当该键开启时才存在的对象中。调用计数器和尝试计数器位于同一个字段之后，因此所有键都关闭的重试每次调用仍只需一次 `null` 检查。
- **关闭时：**除了这次检查之外没有其他开销。异步重试的每次调用状态大小不变：只有在为尝试计时时才使用保存尝试开始时间的子类。
- **开启时：**每次尝试一次分段累加，开启 `recordLatency` 时每次被重试的尝试多读取两次时钟。同步调用无分配（[已测量](benchmarks.md#attempt-metrics)）。

## 自动半开（1.4.0） :id=auto-half-open

状态：所有者于 2026-12-05 **批准**：一个配置键和一个 builder 方法，暂不提供注解属性：以后可以在不破坏任何东西的情况下添加，而已发布的属性在 1.x 内无法移除（[路线图](roadmap.md#auto-half-open)）。完成于 #213。

- **配置键：**`autoHalfOpen`，默认 `false`，与其他键一样按实例设置（`defaults.circuitBreaker.autoHalfOpen`、`instances.<name>.circuitBreaker.autoHalfOpen`），以及 `CircuitBreakerConfig.Builder.autoHalfOpen(true)`。它会启动后台工作，应用可能希望在生产环境开启、在测试中关闭：因此是配置键，而不是编译时固定的值。
- **每次打开一个任务，放在延迟定时器上。**每次从任何状态转为打开，都会通过 `PolicyEnvironment.later` 安排一个任务：即已经在执行重试退避的共享 scheduled executor，或注册表的 `Ticker`。最初的方案是 `TimeoutTimer` 的一条通道，但只要通道可达，它的线程就会每 `duration / 16`（1 到 50 ms 之间）醒来一次，也就是熔断器的整个生命周期；而打开很少发生，每次一个精确的任务，在两次打开之间没有任何开销。
- **同一个 compare-and-set。**任务用 `transition(open, halfOpen)` 转换它被安排时对应的打开阶段，与调用的做法相同。恰好一方成功；失败的调用会发现半开阶段并进行试探。阶段按对象身份比较，因此对应的那次打开已经结束（重置、强制打开、禁用或再次打开）的任务什么也不做，也绝不会缩短之后的一次打开。
- **试探从第一次调用开始。**任务创建的半开阶段处于*等待*状态：第一次调用通过 compare-and-set、不发布事件，把它换成同一代的已开始阶段，使 `maxWaitInHalfOpen` 从第一次试探开始计时。若从任务开始计时，在一段长于 `maxWaitInHalfOpen` 的无流量时期之后，第一次调用会让熔断器再次打开并被拒绝。
- **弱引用持有。**任务通过 `WeakReference` 持有熔断器，并持有不引用熔断器的打开阶段。打开期间被丢弃的熔断器会被回收；其任务在 `waitInOpen` 之后触发，什么也不做，也不会留下任何排队的东西。
- **事件。**`StateTransition(OPEN, HALF_OPEN)` 在任务的线程上发布：一个带有打开熔断器的线程的类加载器的新虚拟线程，或推进手动 ticker 的线程。打开事件在安排其任务之前发布，因此等待时间为零时也不会先发布半开。
- **开销：**每次调用的路径上没有任何开销：`acquire` 和 `onSuccess` 不变，半开路径多读取一个 `final` 字段。开启该键时，每次打开一个任务和三个小对象。
- **测试：**任务与调用的各种顺序，在一个按指令运行任务的 ticker 上重放，并通过一个接缝重放在任务转换之前读取了打开阶段的调用；同样的竞争用 jcstress 测试（`CircuitBreakerAutoHalfOpenStress`）；打开期间被回收的熔断器；以及真实定时器的端到端测试。每个竞争测试都经过了变异检查。

## 打开状态下逐渐增长的等待（1.4.0） :id=open-backoff

状态：所有者于 2026-12-05 **批准**：注解属性和配置键，默认乘数为 `1`、无上限（[路线图](roadmap.md#open-backoff)）。完成于 #214。

- **两个值，**与重试的 `multiplier` 和 `maxDelay` 相同：`waitInOpenMultiplier`（有限值，至少为 1，默认 `1`：即之前的固定等待）和 `maxWaitInOpen`（默认 `0`：无上限；否则不能短于 `waitInOpen`）。两者与 `waitInOpen` 一样，都是 `@CircuitBreaker` 属性、配置键和 builder 方法。注解处理器检查乘数（[R4C-ATR-004](errors.md#r4c-atr-004)）；builder 检查两者。
- **等待何时增长。**从关闭状态打开时等待 `waitInOpen`。由于试探失败或耗时超过 `maxWaitInHalfOpen` 而从半开再次打开时，等待时间为上一次等待乘以乘数，并受上限约束。关闭以及 `reset()` 会忘掉它。没有上限时，会溢出的等待时间保持为 `Long.MAX_VALUE` 纳秒。
- **没有抖动。**同时打开的多个实例会同时试探，与现在相同；以后可以加入抖动。
- **保存位置：**每个打开阶段携带自己的等待时间，之后的半开阶段把它传下去，因此状态仍是一个通过 compare-and-set 替换的不可变阶段：没有额外需要保持一致的字段。`autoHalfOpen` 按打开阶段的等待时间安排其任务。
- **开销：**每次调用没有任何开销。打开的熔断器与其阶段的等待时间比较，而不是与熔断器的字段比较；从关闭状态打开移到了单独的方法中，因此每次调用的 `record` 变得更小。
- **测试：**模型测试现在随机选取乘数和上限，其模型为每次打开给出文档规定的等待时间（必须出现 `wait grew`、`wait capped` 和 `wait back to waitInOpen`）；针对序列、`reset`、半开超时、溢出和校验的单元测试；注解处理器的属性；再次运行熔断器的 jcstress；每个测试都针对携带等待时间的各处做了变异检查。

## 受保护方法的清单（1.4.0） :id=manifest

状态：所有者于 2026-12-06 **批准**：默认关闭（[路线图](roadmap.md#manifest)）。完成于 #216。

- **默认关闭**，用 `-Ar4c.manifest=true` 开启。没人要求的文件只是 jar 中的噪音，而它的主要用途（审查策略变更）本来就需要用户把它提交到仓库。
- **通过 filer 写入类输出目录**：`META-INF/resilience4cata/manifest/<类型>.json`，每个受保护类型一个文件，该类型是唯一的来源元素。处理器因此仍然是 isolating 的，Gradle 的增量编译会删除已移除类型的清单。曾考虑过由用户指定目录：在 filer 之外写出的文件，Gradle 既不跟踪，也不会从构建缓存中恢复，而且在 Gradle daemon 中编译器的工作目录并不是项目目录。因此[指南](guides/configuration.md#manifest)改为用 Gradle 的 `Sync` 或 Maven 的 `copy-resources` 把清单复制到仓库中。
- **内容：** 按声明顺序排列的受保护方法，由外到内的策略，以及注解中写出的、合并后的属性（按注解声明的顺序，每行一个）。值保持书写形式（`"200ms"`），类使用擦除后的名称，枚举常量使用名称。默认值不会出现：否则一个默认值的变化就会重写所有清单，diff 也就无法再显示某人改了什么。外部配置不会反映在其中；`locked` 表明哪些值无法被外部配置修改。
- **契约：** 在整个 1.x 中 `format` 都是 `1`，`contract/manifest.txt` 列出各路径、它们的 JSON 类型以及 `kind` 的取值（处理器的 `ContractTest`）。
- **开销：** 运行时没有任何开销，因为没有任何东西读取它；无论是否开启该选项，生成的代码都相同。
- **测试：** 对每种策略、`@PolicyOrder`、类、方法与 bundle 属性的合并、嵌套类型，以及选项缺失、为 `false` 或无效（[R4C-APT-008](errors.md#r4c-apt-008)）的情况比对精确的清单。处理器的 fuzz 测试开启该选项编译，并检查每份清单都能解析、指向其生成类，且只列出该类持有的策略（经过变异检验）。ECJ 写出的清单与 javac 相同。

## 时间预算（1.4.0） :id=time-budgets

状态：所有者于 2026-12-06 **批准**，在编译时进行严格检查（[路线图](roadmap.md#time-budgets)）。完成于 #218。

- **`@TimeBudget("3s")`** 可放在方法、类型或 bundle 上，读取方式与 `@PolicyOrder` 相同：方法上的优先于类型上的。放在类型上时只作用于受保护的方法。它没有配置键：它声明的是一项要求，而它检查的正是配置后的值。
- **最坏情况**沿 `model.layers()` 从方法向外累加，因此 `@PolicyOrder` 会影响结果：方法本身没有上限；超时限制其内部的一切；舱壁或限流器加上其 `maxWait`；熔断器或自适应限流不增加任何东西；重试加上 `maxAttempts` 次尝试以及它们之间抖动之前的退避等待，并以 `maxDuration` 加一次尝试为上限；对冲请求加上 `(maxAttempts - 1) × delay`。被禁用的层不增加任何东西。溢出的求和没有上限。
- **只有一个类负责计算**，即 core 中的 `dev.resilience4cata.generated.WorstCase`，重试等待的也正是这个类算出的等待时间。处理器为此依赖 core（仅在处理器路径上），因此两次检查不可能得出不同的结论。
- **编译时是严格的：**使用注解的值，其余属性使用内置默认值。命名配置或外部配置可能设置其他值，而处理器看不到它们；只有依赖这些值才能满足的预算，并不是代码所声明的预算。超过预算是 [R4C-BUD-001](errors.md#r4c-bud-001)，没有上限是 [R4C-BUD-002](errors.md#r4c-bud-002)，`Flux` 是 [R4C-BUD-003](errors.md#r4c-bud-003)：它的超时在每个元素上重新开始。
- **创建时，**生成的构造函数在构建好方法的策略之后，用这些策略调用 `WorstCase.check`，失败时报 [R4C-REG-010](errors.md#r4c-reg-010)。它位于 core 而不是配置模块中，因为这些值也可能来自注册表的 builder。不会给调用增加任何东西。生成代码级别 3（即 1.4.0 的级别）已经涵盖了这次新增的调用。
- **不计入**（并且明确说明）：降级本身的耗时、超时定时器的延迟（最多约两个 tick），以及忽略中断的同步代码。
- **清单：**每个方法都有 `worstCase`（没有上限时为 `null`），带预算的方法还有 `timeBudget`。这些是新字段，`format` 仍为 `1`。
- **测试：**处理器的错误及其消息，类型、bundle、类和 `@PolicyOrder` 的情况；在 core 中逐层测试计算；在 `ManualClock` 上运行 400 次随机重试和超时的生成代码，耗时从不超过最坏情况，且在没有任何东西缩短等待时与之相等（经过变异检验）；创建时的检查；以及处理器的 fuzz 测试，它为带超时的方法添加预算，加入三种无效情况，并将清单与生成的检查进行比对（经过变异检验）。

## 事件历史（1.4.0） :id=event-history

Resilience4j 为每个实例保留一个最近事件的缓冲区，并通过 Actuator 端点提供，默认开启。resilience4cata 只在有人监听时才发布事件（[事件的代价](guides/observability.md#cost)），因此一个始终开启的历史会让每次拒绝、重试和降级都产生分配。所以 `EventHistory` 只是一个普通的监听器，各集成仅在设置了缓冲区大小时才注册它。

- **事件按发布时的样子存储**，即记录及其失败，而不是字符串：在调用路径上转换的代价会高于存储本身。`toMap` 在有人读取时才转换，每种记录类型一个分支，不使用反射，因此可以在原生镜像中工作。代价是内存：被保留的失败会保留其堆栈跟踪，每篇指南都说明了这一点。
- **每个实例 id 一个环**，在其第一个事件时用 `computeIfAbsent` 创建，因此一个嘈杂的实例不会挤掉安静实例的事件。环是一个 `AtomicReferenceArray` 加一个计数器：写入者用 `getAndIncrement` 取得一个槽位，并用 release 写入存储其事件。没有锁，除事件本身外没有分配，并且在环绕回之前两个写入者永远不会共享一个槽位。
- **读取是尽力而为的。** 读取者复制各个槽位并按 `nanoTime` 排序；复制期间写入的事件可能缺失，被覆盖的槽位可能显示一个更新的事件。这对于展示最近发生了什么的页面已经足够，而且它从不阻塞调用。jcstress 检查环的最初几个事件、一次覆盖以及写入期间的读取（`EventHistoryStress`）。
- **各集成会检查注册表是否调用历史。** 应用可能自己构建注册表，而集成无法向其添加监听器：当所使用的注册表不调用历史时，端点（以及 Quarkus 在启动时）会通过 `ResilienceRegistry.hasListener`（`@Internal`）记录一条警告。
- **不存储当天时间。** 事件携带注册表时钟的 `nanoTime`；时间在读取时计算，因此在测试中手动时钟会让它移动。
- **一个独立的端点 `resilience4cataevents`，** 而不是 `resilience4cata` 的新路径：它只在有历史时存在，并且其 JSON 有自己的契约（`contract/event-json.txt`）。Quarkus 也没有快照的 HTTP 端点，因此它的事件是一个 Dev UI 页面。

## 截止时间（1.4.0） :id=deadlines

状态：维护者于 2026-12-14 **批准**（[路线图](roadmap.md#deadlines)），分两个 pull request：`Deadline` API（#293），
然后是在方法上声明的截止时间，`@Timeout(total = ...)`（R2-POLICY-1，#294）。

- **core 中的 `Deadline`**，一个基于自身时钟的时间点：`after(Duration)` 基于 `System.nanoTime()`，
  `after(Duration, Ticker)` 用于 `ManualClock`。它通过回调打开，`run(Runnable)` 或 `call(Task)`（异常类型是一个参数，
  这样过滤器的 `IOException` 能原样通过），而不是一个可能被虚拟线程留着不关的 `AutoCloseable`。这就是
  `ScopedValue.where(...).run(...)` 的形状，它在 Java 21 中是 preview，因此之后的主版本可以改用它而不改变 API。
  嵌套时先到期的那个生效；不同时钟上的截止时间按各自剩余的时间比较。
- **放在 thread-local 中传递**（`dev.resilience4cata.internal.Deadlines`，不导出），异步调用则放在策略已经在调用方
  线程上捕获的上下文中（[`CallContext`](#context-design)），在新线程上围绕工作恢复，之后再放回去（手动时钟在推进
  它的线程上运行这些工作）。它不需要 `ContextPropagator`。既没有传播器也没有截止时间的上下文仍然只是类加载器，
  所以调用不会多分配任何东西。
- **在使用之前没有任何开销。** 策略调用 `Deadlines.current()`，在没有任何线程安装过截止时间时，它只读取一个静态
  字段并返回 `null`，不访问 thread-local。这个字段是普通字段：安装截止时间的线程会先按自己的程序顺序写它，而策略
  只读取自己所在线程的 thread-local，所以不需要其他线程的写入变得可见，也没有需要用 jcstress 测试的竞争。它从不
  被清除。另一种方案是注册表上的开关：不开就没有开销，但开关关闭时打开的截止时间会被悄无声息地忽略。
- **谁遵守它：** 超时（自身值与剩余时间中较小的那个；没有剩余时间时，在压栈或调用任何东西之前抛出
  `DeadlineExceededException`），重试（如果等待会用完剩余时间就不再尝试：`Reason.DEADLINE`，重新抛出最后一次失败），
  对冲（截止时间过后不再对冲：`SkipReason.DEADLINE`），限流器和舱壁（`maxWait` 以剩余时间为上限，只在调用需要等待
  时才询问）。异步重试或对冲用调用所捕获上下文中的截止时间做决定，绝不使用完成某次尝试的那个线程的 thread-local。
- **生成的代码不变，没有新级别。** 一切都在级别 1 到 3 的生成代码已经调用的 core 方法中。重试不会在开始时拒绝
  调用：生成的代码在 `try` 之外调用 `start()`，而该 `try` 的 `catch` 运行融合的降级，因此在那里拒绝会跳过降级。
  改由内部的超时拒绝，随后重试因截止时间而放弃。
- **`DeadlineExceededException`** 加入密封的 `CallRejectedException` 层级，每个超时预先分配一个且没有堆栈，熔断器
  从不记录它，就像本地限制的拒绝一样。被截止时间缩短的超时仍是 `CallTimeoutException`，带有 `cutByDeadline()`，
  `timeout()` 为它实际拥有的时间：外层策略把它当作任何超时处理，指南中说明了这一点。
- **降级带着调用方的截止时间运行**，所以它在截止时间之后发起的受保护调用会立即失败：调用方也在等这段时间。指南中
  说明了这一点。
- **`@Timeout(total = ...)`** 在生成的代码和 `Pipeline` 中，于每次调用外打开一个 `total` 长的截止时间：位于降级之内、
  其他所有层之外，`TimeoutPolicy.openTotal()` 和 `finally` 中的 `closeTotal(...)`（stage 则用 `executeTotalAsync`）。
  对这样的方法，降级不再融合进重试，因此调用方截止时间已过的调用在那里被拒绝，仍然会到达降级，这是第一个 pull
  request 在融合降级下做不到的。降级带着调用方的截止时间运行：它打开的截止时间记录了外层的那个，同步 `Pipeline`
  和异步降级会把它放回去。写了 `total` 而没写 `value` 时，`value` 就是 `total`。没有 `total` 的方法生成的代码与之前
  完全相同。`total` 也是一个配置键，由策略读取：它改变已声明 total 的值；在生成的代码不打开它的地方，注册表在创建
  实例时以 [R4C-REG-011](errors.md#r4c-reg-011) 失败，通过共享的命名配置也是如此，因此每次调用不做任何检查（`Pipeline` 按原样应用它）。时间预算的最坏情况以 `total` 为上限。不能用于 `Mono` 和 `Flux` 方法（[R4C-ASY-005](errors.md#r4c-asy-005)）。
  生成代码的级别仍为 3：1.4.0 是第一个具有级别 3 的版本，因此运行它的每个 core 都有 `openTotal`。
- **暂不支持：** `Mono` 和 `Flux`（Reactor 的上下文才是它们的位置）、`Flux` 的流式超时，以及因截止
  时间被拒绝的调用的事件（`r4c.calls.rejected` 还没有对应的种类）。
- **测试：** 指南中的时间线通过生成的代码在 `ManualClock` 上运行，同步和异步；在新虚拟线程上的重试能看到调用方的
  截止时间；每个策略在生产定时器上的行为；有和没有传播器时携带的上下文；指标契约列出了两个新的原因。

## 未决问题 :id=open-questions

目前没有未决问题。新的问题会添加在这里。

## 研究文档 :id=research-documents

| # | 文档 | 主题 |
|---|---|---|
| 01 | [现状概览](research/01-landscape.md) | 深入分析 Resilience4j、竞品、机会 |
| 02 | [注解机制](research/02-annotation-mechanisms.md) | APT 对比代理、ByteBuddy 和 agent，附我们自己的 JMH 测试 |
| 03 | [性能内部机制](research/03-performance-internals.md) | 各策略的算法和无锁设计，基准测试方法 |
| 04 | [API 与配置](research/04-api-and-configuration.md) | 特性分级、注解、配置模型 |
| 05 | [项目架构](research/05-project-architecture.md) | 模块、Gradle、JPMS、工具、文档、版本管理 |

**关于证据。** 每份研究文档都为其论断标注了类别：在源码或文档中已验证、已测量，或推断得出。文档 04 是根据已有知识撰写的，没有在线核对来源。其中的引用，尤其是 SmallRye 的注解名称和 MicroProfile 的执行顺序，在依赖之前必须先核实。关于 resilience4cata 的性能论断只有在经过测量后才有效；测量结果见[基准测试](benchmarks.md)。
