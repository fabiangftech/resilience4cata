# 迈向 2.0 和 3.0：弹性策略的编译器 :id=vision

resilience4cata 起初是一个不用代理的弹性库：注解处理器写出框架原本要在运行时构建的代码。因为处理器在代码运行之前就能看到一个方法的全部策略，它可以做到比一个库更多的事：检查这些策略，解释它们加起来意味着什么，并把每一个策略与生产环境中观察到的情况联系起来。本页为 2.0 和 2.x 系列规划了这一方向；只有当这些工作需要破坏性变更时才会有 3.0。

[路线图](roadmap.md)涵盖 Resilience4j 已有的功能和 1.x 系列的工作；本页涵盖之后的工作。这里的每项决定在其 pull request 开始之前都只是提议：所有者会在那里确认或修改它。完成的任务会在这里标记为已完成，并写上其 pull request 的编号。各项检查按照它们能防止真实事故的证据排序（[来源](#sources)）。

## 思路 :id=idea

一个受保护的方法要经过六个步骤：**声明 → 校验 → 规划 → 生成 → 证明 → 观察**。其中大多数如今已经存在，但计划留在处理器内部，遥测也不知道它的存在。

| 步骤 | 1.4.0（2027 年 1 月 1 日） | 状态 |
|---|---|---|
| 声明 | 策略注解、[组合注解](guides/bundles.md)、`@PolicyOrder`；一项期望，[`@TimeBudget`](policies/README.md#time-budget) | 时间是唯一可以声明的期望 |
| 校验 | 编译时的 `R4C-*` 错误（[错误码](errors.md)） | 只有错误：还没有警告或提示 |
| 规划 | 各层的顺序、[时间预算](policies/README.md#time-budget)的最坏情况、[清单](guides/configuration.md#manifest) | 需主动开启：写出的属性以及最坏情况 |
| 生成 | 每个方法一段直线代码，`<Type>$Resilient` | 已完成 |
| 证明 | `testkit` 及其 `ManualClock`（[测试](guides/testing.md)） | 基于生成代码的场景只存在于本仓库的测试中 |
| 观察 | [Micrometer](guides/micrometer.md) 和 [OpenTelemetry](guides/opentelemetry.md) 指标 | 与计划没有关联 |

比一个库更多，意味着让**编译出的计划成为产品**：团队可以阅读它、在版本之间比较它、对它进行推理，并用它对照实际运行的情况。据我们所知，没有其他库或代理会从代码生成这样的计划：服务网格和库只在运行时展示其实际生效的配置（Envoy 的配置转储、`istioctl proxy-config`、Resilience4j 的端点）；.NET 的标准 HTTP 弹性处理器会在启动时检查其超时与断路器窗口是否一致；而服务网格在运行时用预算限制重试，却不事先分析。`core` 中的运行时依然保留，作为执行计划的引擎。

团队声明两件事：它应用什么，即策略；以及它对这些策略有什么期望，即一份**契约**：调用方最多可以等待多长时间，方法最多可以开始多少次尝试，一个实例中最多可以同时运行多少个调用，以及重复执行它是否安全。`@TimeBudget` 就是这份契约的第一个条款，编译器已经在用策略来检查它。契约是架构师的工具：一个在 pull request 中审查的上限，由构建用它所知道的值检查，并由每个实例用它运行时的值再检查一次。

## 一个操作，一个 pull request :id=example

契约在一个方法上能带来什么。重试和超时，连同限定整个操作的 [`total`](policies/timeout.md#total)（R2-POLICY-1），从 1.4.0 起即可编译；契约（R2-CONTRACT-1）尚在计划中，其语法在它的 pull request 中确定。

<!-- not-compiled: the contract is planned, not built -->
```java
@ResilienceContract(maxLatency = "500ms", maxAttempts = 2, sideEffects = IDEMPOTENT)
@Retry(maxAttempts = 2, delay = "50ms", backoff = FIXED)
@Timeout(value = "200ms", total = "500ms")   // 200 ms per attempt, 500 ms for the whole operation
Quote quotePrice(String sku);
```

**契约成立。** 一次调用能持续多久，以及能开始多少次尝试，是两个问题，分别检查。

- *耗时。* 两次各自用满其超时的尝试需要 200 + 50 + 200 = 450 ms，在 `maxLatency` 之内。
- *尝试次数。* 重试允许两次，因此最多开始两次：`maxAttempts = 2` 成立。

**一个 pull request 把尝试次数提高到三次。** 截止时间仍然限定耗时，但不限定尝试次数。

- *耗时。* 用满每个超时的序列需要 200 + 50 + 200 + 50 + 200 = 700 ms。截止时间会截断它：第三次尝试本应在 500 ms 时开始，此时已没有剩余时间，因此不会开始，调用方最多等待 500 ms。`maxLatency` 仍然成立。
- *尝试次数。* 如果前两次尝试各在 10 ms 内失败，第三次尝试在 10 + 50 + 10 + 50 = 120 ms 时开始，此时截止时间还剩 380 ms。只要在等待之后还有剩余时间，重试就会开始一次尝试，因此截止时间允许三次尝试，`maxAttempts = 2` 不成立。一条更严格的规则，即不开始无法按时完成的尝试，被提议留待以后实现（R3-ADAPT-1）；它不会改变这个例子，因为 380 ms 多于 200 ms 的超时。

**诊断信息**指出具体场景，而不只是总和（其措辞在 R2-CONTRACT-1 的 pull request 中确定）：

```text
quotePrice: @ResilienceContract(maxAttempts = 2), but 3 attempts can start:
    attempt 1 fails after 10ms, wait 50ms
    attempt 2 fails after 10ms, wait 50ms
    attempt 3 starts at 120ms, with 380ms of the 500ms deadline left
  An early failure leaves room for a third attempt: the deadline cuts only the slow sequence (700ms).
```

为了计算尝试次数，检查假设之前的每一次尝试都在被重试的失败所能达到的最早时刻失败，并且每次等待都取抖动之后的最短值。只有当规则在其允许的每一种场景中都阻止某次尝试开始时，这次尝试才不计入；只截断慢序列的截止时间不会去掉任何一次。

**变更在哪里被发现**取决于它在哪里做出：

- *在注解中。* 构建失败：在编译时，契约用处理器所知道的值来检查，即注解中写出的值和内置的默认值。
- *在某次部署的配置中。* 构建看不到它。只有当项目的 CI 用该部署的配置运行计划检查（R2-PLAN-2）时，这一检查才会在 pull request 中显示它。
- *始终，在创建实例时。* 契约会用实际生效的配置再检查一次；违反它的覆盖配置会让 `Resilient.of` 或 `Resilient.create` 在任何调用之前失败，就像如今的时间预算一样（[R4C-REG-010](errors.md#r4c-reg-010)）。

**在生产环境中**，Micrometer 和 OpenTelemetry 报告发生了什么；基于它们的仪表盘和告警（在 Grafana 之类的工具中）属于团队。带序号的尝试（R2-METRICS-2）显示第三次尝试是否曾经结束过，逻辑调用的耗时给出它们的平均等待。它们报告的是观察到的情况的总和，而不是计划所允许的情况：它们无法说明最慢的调用等待了多久，也无法说明是否有某次调用违反了某个条款（[遥测能显示什么](#telemetry-semantics)）。

**嵌套的重试。** 一个自带三次尝试重试的调用方，每次尝试调用 `quotePrice()` 一次。如果它的每次尝试都只到达 `quotePrice()` 一次，`quotePrice()` 保持其两次尝试，没有任何客户端库、代理或远程服务自行重试，也没有外层截止时间截断它们，那么调用方的一次调用最多可以向服务发出 3 × 2 = 6 次调用：这是这些条件下的上限，而不是测量值。指标是聚合值：`quotePrice()` 的尝试次数除以调用方的逻辑调用次数得到的是平均值，无法说明某一次原始调用是否达到了六次。要按原始调用检查放大，需要把每次尝试与引起它的调用关联起来：截止时间的进程内上下文把外层调用带入嵌套调用中（R3-ANALYSIS-4），而一条 trace 会把每次尝试放在其逻辑调用的 span 之下，因此可以按根调用计算尝试次数。

**贯穿各个系列。** 现在（1.4.0）还没有尝试次数的条款。没有 `total` 时，`@TimeBudget("500ms")` 只会因时间而让这项变更失败，因为三次尝试可能需要 3 × 200 ms + 50 ms + 50 ms = 700 ms（[R4C-BUD-001](errors.md#r4c-bud-001)）。有了 `total = "500ms"`，最坏情况被限定在 500 ms，时间就够用了，也就没有任何检查能看到第三次尝试：只有 `maxAttempts` 将来能看到。在 2.0 中，计划默认写出，其中包含每个条款的余量，因此审查者能看到一项改动让操作离其上限近了多少；嵌套的情况由 R3-ANALYSIS-4 在运行时报告。

## 契约计算什么 :id=contract-semantics

契约的两种实现在同一个方法上必须给出相同的答案。因此每个条款都写明它计算的单位以及哪些不在其内，而检查无法证明的条款会失败：它从不默认通过。R2-CONTRACT-1 实现这些语义；其诊断信息的措辞和错误码在它的 pull request 中确定。

### 单位 :id=contract-units

| 单位 | 是什么 | 上限 |
|---|---|---|
| 逻辑调用 | 调用方对受保护方法的一次调用，直到它返回或失败，包括回退 | — |
| 尝试 | 一次穿过重试或对冲之内各层的过程。即使其中某一层拒绝了它，它也算作已经开始。既没有重试也没有对冲的方法，每次逻辑调用进行一次尝试 | `maxAttempts` |
| 委托调用 | 到达方法的尝试：没有任何层拒绝它 | —（至多 `maxAttempts`） |
| 进行中的尝试 | 仍被舱壁或自适应限流计入的委托调用：从拿到其槽位开始，直到方法返回、其 stage 完成或其流结束，或者直到它被取消 | `maxConcurrency` |
| 调用方的等待 | 从调用开始到逻辑调用返回或失败的时间，不包括回退自身的时间 | `maxLatency` |

每个条款只限定一个单位，不限定其他任何东西：

- **`maxLatency`** 限定调用方的等待，与时间预算相同。不在其内的有：回退自身的时间；晚触发几个 tick 的定时器；忽略超时中断的同步代码；异步方法在返回其 stage 之前花费的时间，这段时间没有任何超时覆盖（[超时](policies/timeout.md#async-the-future-fails)）；以及超时取消之后仍在运行的工作。它不限定一个请求的端到端延迟，后者包括背后服务的工作。
- **`maxAttempts`** 限定一次逻辑调用可以开始的尝试，采用[计数规则](#example)。被拒绝的尝试也计入，因为它已经开始，所以一次调用的委托调用从不多于 `maxAttempts`，但可能更少。
- **`maxConcurrency`** 限定一个实例中进行中的尝试。只有已启用、并且计算尝试的舱壁或自适应限流才能满足它：位于对冲之内的，或者在没有对冲的方法上位于任何位置的，因为重试的各次尝试从不重叠。位于对冲之外的舱壁或自适应限流计算的是逻辑调用，而每个逻辑调用都可能让对冲的全部尝试同时进行，因此它限定的是其限值乘以对冲的 `maxAttempts`。不在该条款之内的有：超时放弃的工作（位于超时之内的舱壁在超时取消尝试时释放其槽位）、其他实例和副本，以及背后服务的并发。按 `name` 共享的舱壁或自适应限流把其各个方法合在一起限定，因此只要其限值不更大，就满足每个方法的条款。
- **`sideEffects`** 由团队声明，从不推断：处理器不读取方法体。计划按声明原样打印它，与检查计算出的值分开。

### 对冲与舱壁 :id=contract-hedge

同一个数字会因顺序不同而构成两种不同的上限：

<!-- not-compiled: the contract is planned, not built -->
```java
@ResilienceContract(maxConcurrency = 5)
@Hedge(maxAttempts = 3, delay = "50ms")
@Bulkhead(maxConcurrent = 5)
CompletableFuture<Quote> quote(String sku);
```

- *在默认顺序下*，舱壁位于对冲之内，计算的是尝试：最多 5 次尝试同时进行，条款成立。
- *使用 `@PolicyOrder({BULKHEAD, HEDGE})` 时*，舱壁计算的是逻辑调用。五个调用，每个最多有三次重叠的尝试（当对冲预算允许时），最多会让 15 次尝试同时进行。条款不成立，诊断信息会指出顺序：`quote: maxConcurrency = 5, but 15 attempts can be in flight: the bulkhead (5) is outside the hedge (3 attempts)`。

想要限制调用方而不是尝试的团队不写 `maxConcurrency`；计划无论如何都会显示这两个数字。

### 被禁用的策略、配置和顺序 :id=contract-inputs

- **被禁用的策略什么也不限制。** `enabled = false` 的舱壁或自适应限流会接纳每个调用，被禁用的超时不限定任何时间，因此它们都不能满足条款。如果是在注解中写出的，构建会失败。被禁用的重试或对冲进行一次尝试，`maxAttempts` 也按一次计算。
- **配置。** 在编译时，检查使用写出的值和内置的默认值。配置仍然可以改变的策略（具名 `config`、配置键、未写出的 `enabled`）会在计划中标记为在创建实例时再次检查，其编译时的结果不算作对某次部署已经证明。创建实例时，实际生效的配置按同样的规则决定：当某个舱壁正是满足 `maxConcurrency` 的那一个时，`defaults.bulkhead.enabled=false` 会让 `Resilient.of` 或 `Resilient.create` 失败。[锁定](guides/configuration.md)的注解值是最终的。
- **共享的名称。** 按 `name` 共享的策略用它创建后所拥有的配置来检查，这份配置对其所有方法都是同一份（[R4C-REG-008](errors.md#r4c-reg-008)）。
- **顺序。** 检查读取实际生效的顺序，包括 `@PolicyOrder`：也就是生成的代码所运行的顺序。
- **矛盾。** 同一个方法上的 `@TimeBudget` 和 `maxLatency` 是写了两次的同一个条款，无论其值如何，构建都会失败。类型上的契约与其方法上的契约逐条款合并，优先级与策略属性相同：接口、接口方法、类、类方法。

### 支持的方法 :id=contract-support

| 方法 | `maxLatency` | `maxAttempts` | `maxConcurrency` | `sideEffects` |
|---|---|---|---|---|
| 同步 | 是 | 是 | 是，在方法运行期间 | 是 |
| `CompletionStage`、`CompletableFuture` | 是，不包括返回 stage 所花的时间 | 是 | 是，直到 stage 完成或被取消 | 是 |
| `Mono` | 是，来自其各次尝试的超时：那里不能使用 `total`（[R4C-ASY-005](errors.md#r4c-asy-005)） | 是 | 是，直到它完成或被取消 | 是 |
| `Flux` | 否：构建失败 | 是：重试发起的订阅 | 是，直到流结束或被取消 | 是 |
| `Pipeline` | 暂不支持：R2-CONTRACT-3 | | | |

[`Flux`](guides/reactor.md#flux) 的 `@Timeout` 限定的是没有元素的时间，因此一个持续发出元素的流可以无休止地运行，也没有任何策略限定整个流。`maxLatency` 在那里无法证明，会被拒绝，就像如今 `Flux` 上的时间预算一样（[R4C-BUD-003](errors.md#r4c-bud-003)），直到[截止时间](guides/deadlines.md)能够限定整个流。

### 条款无法证明时 :id=contract-unproved

只有当检查根据计划证明了一个条款时，它才成立；未知或没有上限的值不能证明它。缺少舱壁或自适应限流、它被禁用、方法的形式不支持该条款：每一种情况都会失败，诊断信息说明为什么无法证明该条款，而不只是说明它失败了。只有在创建实例时才知道的值会在那时检查，计划会说明这一点。团队没有写出的条款不检查。

### 演算实例 :id=contract-cases

每个实例都是 R2-CONTRACT-1 的一个验收测试，也是本文档每种语言中的一个示例：

| 实例 | 结果 |
|---|---|
| 三次尝试的对冲，默认顺序下容量为 5 的舱壁，`maxConcurrency = 5` | 成立：5 次尝试同时进行 |
| 同上，使用 `@PolicyOrder({BULKHEAD, HEDGE})` | 编译时失败：15 次尝试同时进行 |
| `enabled = false` 的容量为 5 的舱壁，`maxConcurrency = 5` | 编译时失败：没有并发限制 |
| 被 `defaults.bulkhead.enabled=false` 禁用的容量为 5 的舱壁，`maxConcurrency = 5` | 创建实例时失败 |
| 500 ms 截止时间下的三次尝试，`maxAttempts = 2` | 因一次早期失败而不成立（[上文](#example)） |
| 带 `@Timeout("5s")` 的 `Flux`，`maxLatency = "10s"` | 编译时失败：没有任何东西限定整个流 |
| 带 `@Timeout("200ms")` 和回退的 `CompletableFuture` 方法，`maxLatency = "300ms"` | 成立；计划注明不计入回退自身的时间和返回 stage 所花的时间 |

## 计划检查证明什么 :id=plan-semantics

只有当同一份代码在每次构建中都给出同一份计划，并且不完整的输入不能被当作证明时，计划检查（R2-PLAN-2）才有价值。以下是 R2-PLAN-1 到 R2-PLAN-3 所实现的规则；字段名在它们的 pull request 中确定。

### 三种值 :id=plan-values

| 种类 | 位置 | 是什么 |
|---|---|---|
| 声明的 | 编译出的计划，`attributes` | 写出的属性，已与类型级注解和 bundle 合并。默认值不出现，与如今的清单相同（[设计](design.md#manifest)） |
| 计算的 | 编译出的计划，`worstCase` 及之后的字段 | 处理器根据声明的值和内置的默认值通过算术推导出的结果：最坏情况、尝试次数、每个条款的余量 |
| 解析的 | 解析后的计划（R2-PLAN-3），在运行时 | 实例在其配置解析之后所拥有的值。从不出现在编译出的计划中 |

计算的值只凭计划就能重现。每份计划都写明其**规则集**（ruleset）：一个编号，标识产生其计算值的内置默认值表和算术，每个规则集都在本文档中公布。它只在某个默认值或算术改变时才改变，从不随每次发布而改变，因此两者都不改变的升级不会重写任何计划。改变了其中之一的升级会改变规则集那一行以及受其影响的计算值，检查会把这些变化报告为来自规则集，与代码中的变化分开。每个策略还列出它从默认值中取得的属性的名称，不带其值，这样读者就能看出哪些数字不是代码选择的。

### 1.x 中的预览和格式 2 :id=plan-format

在 2.0 之前，编译出的计划就是 `-Ar4c.manifest=true` 写出的清单，带有新的字段：`format` 保持为 `1`，如[兼容性](reference/compatibility.md#beyond-java)所承诺的那样，为 1.4.0 编写的读取方会忽略它不认识的字段。仍标记为预览的字段可能在次版本之间改变；格式的页面会说明是哪些字段，一个字段离开预览时会进入 `contract/manifest.txt`，从此禁止改变它。在 2.0 中，计划默认写出，`format` 变为 `2`，只针对无法通过添加实现的内容：默认开启以及字段的删除或重命名。迁移指南会列出每一项，例如：

```text
// format 1 (1.x, with the preview fields)
{ "format": 1, "ruleset": 1, "type": "com.acme.QuoteClient", "methods": [ … ] }
// format 2 (2.0): written by default; renamed or removed fields are listed in the migration guide
{ "format": 2, "ruleset": 1, "type": "com.acme.QuoteClient", "methods": [ … ] }
```

计划检查能读取这两种格式，因此在 1.x 中提交的基线可以与 2.0 的构建进行比较。

### 标识、顺序和发现 :id=plan-identity

- **标识。** 一份计划由其模块和其类型的二进制名称标识；一个方法由其名称和擦除后的参数类型标识，与如今的 `method` 相同（`charge(java.lang.String,long)`），因此重载的方法彼此区分。模块由构建给出（Gradle 项目路径或 Maven 的 `groupId:artifactId`），因为处理器不知道它。
- **顺序。** 文件按标识比较，从不按位置比较：在其类型内移动的方法不算变化。在一个文件内部，顺序与格式 1 保持一致，相同的输入总是写出相同的字节，无论在 javac 还是 ECJ 上。
- **发现。** 检查从不列出 class path。它的输入是明确的：已提交基线所在的目录，以及构建所指定模块的类输出目录。在每个类输出中，每个生成的 `$Resilient` 类都必须有其计划，每份计划也都必须有其生成的类，因此无论构建是干净的还是增量的，也无论复制它的是 Gradle 的 `Sync` 还是会保留已移除类型文件的 Maven `copy-resources`，过时的计划都会被发现。
- **依赖。** 只有当构建指定某个库时，该库的计划才是输入。它的计划写明产生它的规则集，因此由不同 1.x 处理器编译的库可以一起检查。

### 结果 :id=plan-outcomes

检查会报告它比较了什么以及它无法比较什么。只有没有任何变化的完整比较才会通过：

| 输入 | 结果 |
|---|---|
| 相同的计划，干净构建或增量构建 | 通过 |
| 某个声明的值改变 | 失败，并指出变化："`search`：`Retry.maxAttempts` 3 → 5；最坏情况 3.6s → 7.2s" |
| 规则集改变 | 失败，指出规则集以及它改变的每个计算值，与代码的变化分开 |
| 某个类型或方法被删除 | 失败，并指出它，直到基线删除它 |
| 生成的类没有其计划，或计划没有其类 | 失败：计划缺失或已过时 |
| 一个类型出现在两个模块中 | 失败：计划重复 |
| 检查不认识的 `format` | 失败，指出该格式以及所需的检查版本 |
| 没有上限或未知的值（`worstCase` 为 `null`） | 作为一个值进行比较；它从不算作满足某个条款（[契约](#contract-unproved)） |
| 1.4.0 之前生成的类，没有计划 | 未覆盖：会被列出，除非项目将其列为已接受，否则检查失败 |
| 完全没有计划 | 失败：空的输入什么也证明不了 |

覆盖情况与变化分开报告：有多少受保护的类型有计划，以及哪些没有。

### 检查一次部署 :id=plan-deployment

一次部署的解析后计划在测试中计算，无需启动应用：检查读取该部署的配置文件和明确提供给它的环境，从不读取所在机器自身的环境，并在一个桩实现之上创建每个实例，正如 `Resilient.of` 已经允许的那样。只读取 resilience4cata 的键，其中没有任何一个保存机密，因此检查不需要生产环境的凭据；确实保存凭据的文件不应提供给它。提交到仓库的解析后计划保存解析出的值以及每个值来自的键，从不保存文件的其他键、它在磁盘上的位置，或环境中不属于 resilience4cata 键的值。R2-PLAN-3 的端点遵循同样的规则。

### 演算实例 :id=plan-cases

每个实例都是 R2-PLAN-1 或 R2-PLAN-2 的一个验收测试，也是本文档每种语言中的一个示例：

| 实例 | 结果 |
|---|---|
| 同一份代码的两次构建，一次干净构建，一次增量构建 | 字节相同；检查通过 |
| 改变某个内置默认值的升级 | 规则集改变，检查指出它改变的计算值 |
| 删除一个受保护的类型，使用 Maven 的 `copy-resources` | 过时的计划被发现；检查失败 |
| 两个模块，各有自己的受保护类型 | 每份计划由其模块标识；一处变化只报告一次，在其所在的模块中 |
| 某次部署的 `instances.search.retry.maxAttempts=5`，对照契约中的 `maxAttempts = 3` | 该部署的解析后计划违反该条款；检查在 CI 中失败，早于实例在启动时失败 |

## 遥测能显示什么 :id=telemetry-semantics

指标告诉团队一个策略随时间如何表现；它们不能证明每次调用都遵守了其契约。本节说明什么把一个指标与一份计划关联起来，现有的每个计数器计算什么，以及什么只有测试或完整的 trace 才能显示。它不规定任何新的指标、标签或 tracing API：这些在 R2-METRICS-4、R3-ANALYSIS-4 和 R3-TRACE-2 的 pull request 中确定。

### 三种标识 :id=telemetry-identity

| 标识 | 它指称什么 | 在哪里找到 |
|---|---|---|
| 方法 | 一个受保护的方法：其类型的二进制名称和其擦除后的签名，与[计划](#plan-identity)标识它的方式相同 | 计划。它也是没有 `name` 的策略的实例 id（[可观测性](guides/observability.md)） |
| 策略实例 | 一个注册表中的一个策略：其类型和其实例 id，即给它的 `name`，或从其方法派生的 id | 计划、指标的 `name` 标签、事件和快照 |
| 部署 | 实例运行所在的服务、副本和注册表 | 不在库的标签中：由导出器添加，如 OpenTelemetry 的 resource 或 Prometheus 的 `job` 和 `instance` 标签 |

指标通过策略实例与计划关联：其类型和其 `name` 标签。这种关联是一对多的。没有 `name` 的策略属于一个方法，因此其指标属于该方法。被多个方法共享的 `name` 是一个实例，其指标是这些方法调用的总和：

<!-- not-compiled: an illustration of a shared name -->
```java
@Retry(name = "catalog", maxAttempts = 3)
List<Item> search(String query);

@Retry(name = "catalog", maxAttempts = 3)
List<Item> suggest(String prefix);
```

`r4c.retry.attempts{name="catalog", attempt="3"}` 计算两个方法的第三次尝试。关联会指向两者，没有任何指标说明某次尝试是哪个方法发起的：想要把各个方法分开的团队给每个方法各自的 `name`。不会为此添加带有方法的标签，也不会添加带有调用 id 或 trace id 的标签，那会无限增长。两个服务中或两个注册表中的同一个 `name`，只能通过部署的标签区分，这些标签由团队的导出器设置。

### 计数器计算什么 :id=telemetry-units

按[契约](#contract-units)的单位，1.4.0 的指标计算：

| 单位 | 指标 | 不在其内的 |
|---|---|---|
| 逻辑调用，已结束 | `r4c.retry.calls`、`r4c.circuitbreaker.calls`、`r4c.timeout.calls`，需开启 `recordCalls` | 被取消的调用；被禁用的超时什么也不计算 |
| 逻辑调用，被某一层拒绝 | `r4c.calls.rejected`，该层作为 `kind` | — |
| 尝试，已结束 | `r4c.retry.attempts`，按 `attempt`（`1`、`2`、`3`、`4+`）和 `outcome`，需开启 `recordAttempts` | 被取消的异步尝试；对冲的尝试，直到 1.5 |
| 在重试之内被拒绝的尝试 | `r4c.retry.attempts{outcome="rejected"}`：内层或已过的截止时间拒绝了它，因此方法没有被调用 | — |
| 委托调用 | `outcome` 为 `success` 或 `failure` 的尝试 | 被取消的尝试 |
| 进行中的尝试 | `r4c.bulkhead.concurrent.calls` 和 `r4c.adaptivelimit.concurrent.calls`，在每次抓取时读取的 gauge | 两次抓取之间发生的事情：看不到峰值 |
| 调用方的等待 | `.duration` 计数器，需开启 `recordLatency`：秒数的总和 | 任何单次调用：总和给出平均值，而不是最大值或百分位数 |

缺失不等于零。键被关闭的实例不导出任何序列，而不存在的序列什么也证明不了。较旧的生成代码提供的更少：1.4.0 之前生成的同步重试计算其失败，但不计算其成功，也不计算尝试（[设计](design.md#call-metrics-generated)）；异步、`Mono`、`Flux` 和 `Pipeline` 重试无论生成代码的版本如何都计算全部。读取指标的检查把这样的实例报告为未覆盖，从不报告为通过。这些指标保持原样：缺少的东西在它们旁边添加。

### 按调用的一致性 :id=telemetry-conformance

两个问题需要两种工具：

- **监控**问的是一个策略随时间如何表现：速率、平均值、第三次尝试多久结束一次。总和与计数可以回答它，而且代价很小。它们从不证明每次调用都在某个条款之内：耗时的总和掩盖了其最大值，尝试的计数掩盖了是哪次调用发起了它们。
- **一致性**问的是某一次调用是否违反了其契约。只有那次调用的完整记录才能回答它：每次尝试、其结果和其时间，关联到其逻辑调用以及它之上的原始调用。完整的记录可以显示违反。它无法为它没有记录的调用作保证：被采样的 trace 和缺失的上下文会让调用不被看到，检查会报告它看到了多少调用，与它发现的情况分开。

在 R3-ANALYSIS-4 和 R3-TRACE-2 能够承诺按调用的一致性之前，它需要：

- **上下文到达嵌套调用。** 截止时间的进程内上下文已经能到达异步尝试；每种方法（同步、异步、`Mono`、`Flux`、`Pipeline`）只有在有测试证明之后才算支持，上下文没有到达的调用计为未看到，从不计为没有嵌套的调用。
- **采样被写明。** 被采样掉的 trace 或缺失的 span 会让那次调用成为未知，从不算作一致。
- **其开销需要显式开启。** 按原始调用计数会在每次调用时读取并携带状态，因此它默认关闭，并且像对热路径的任何改动一样，在改动前后进行测量。
- **一个进程。** 上下文不跨越网络；跨服务的拓扑来自 trace 或服务网格，从不只来自计划文件。

确定性测试可以断言精确的一致性，因为它记录每一次调用：`testkit` 在一个桩实现之上用 `ManualClock` 运行生成的代码，因此每次尝试、等待和截断都是已知的，如 R3-SIM-1 所述。

### 演算实例 :id=telemetry-cases

每个实例都是 R2-METRICS-4、R3-ANALYSIS-4 或 R3-TRACE-2 的一个验收测试，也是本文档每种语言中的一个示例：

| 实例 | 能显示什么 |
|---|---|
| `search` 和 `suggest` 共享重试 `catalog` | 指标关联到两个方法；没有任何指标把一次尝试归于其中之一 |
| 内层熔断器拒绝了重试的第二次尝试 | 它计为尝试 `2` `rejected`：已经开始，但没有调用方法 |
| 调用方在异步调用的第二次尝试期间取消了它 | 该调用和那次尝试都不计入；第一次尝试计入 |
| 一条 trace 丢失了一次嵌套调用的 span | 那次原始调用被报告为未知，看到的调用数减少一个 |
| 一个使用 `ManualClock` 和失败两次的桩实现的测试 | 断言恰好看到三次尝试及其时间，如果计划只允许两次则失败 |

## 一次重放证明什么 :id=replay-semantics

一组有限的场景本身无法证明一个上限：失败时刻、抖动和重叠的对冲都是连续的，而两种最坏情况（最长的等待和最多的尝试次数）来自不同的路径。本节说明 R3-SIM-1 声称什么、其搜索如何被限定，以及它从不声称什么。它补充时间预算的算术（[设计](design.md#time-budgets)），而不是重复它。

### 三种工具，三种声称 :id=replay-claims

| 工具 | 它显示什么 | 它不显示什么 |
|---|---|---|
| 算术上限 | 所支持模型的每一次执行的上限：编译时和创建实例时的 `WorstCase` | 某次执行会达到它：上限可能偏松，例如重试的 `maxDuration` 上限加上一次尝试 |
| 见证 | 一次具体的执行，以确定的方式构建，并用 `ManualClock` 在生成的代码上运行，它达到某个值 | 当见证停留在上限之下时，上限是紧的；关于它没有运行的执行的任何事情 |
| 穷举分析 | 一个有限抽象模型（见下文）的每一次执行 | 该模型之外的任何事情：其他时序、其他策略、不配合中断的工作 |

### 模型 :id=replay-model

每次尝试以一个有限集合中的某个结果结束，结束于它可能花费的时间的某个边界：

- **成功**，或**不被重试的失败**：路径结束。
- **被重试的失败**，最早（立即）或最晚（就在其超时之前）。
- **超时**，在其值处，或在截止时间截断它的地方。
- **被内层拒绝**（断路器、舱壁、限流器、自适应限流、已过的截止时间），不花费时间，并计为一次尝试。

每次等待取抖动之后的最短值或最长值。等待结束时截止时间已没有剩余时间的尝试不会开始，如[截止时间指南](guides/deadlines.md)所示；相等算作没有剩余时间。各层按实际生效的顺序读取，包括 `@PolicyOrder`，因此包住重试的超时和每次尝试的超时给出不同的模型。决定取决于历史的策略（断路器的窗口、对冲预算、自适应限流），按让路径变长的准入方式建模：它接纳，或者在拒绝会被重试的地方立即拒绝。对冲的尝试在其延迟处开始，或在 `hedgeOn` 中列出的失败之后提前开始。

与契约一样，不在模型之内的有：回退自身的时间、定时器的延迟、忽略中断的同步代码、异步方法返回其 stage 所花的时间，以及取消之后仍在进行的工作。

对于超时和截止时间下的重试，边界足以得到两种最坏情况：最长的等待来自最晚的失败和最长的等待，最多的尝试次数来自最早的失败和最短的等待。因此两个见证都直接构建；穷举分析用于检查模型本身，以及路径长度不随其时间单调变化的组合。

### 有界搜索 :id=replay-search

四种继续的结果和两种等待让每次被重试的尝试有八种选择，因此 N 次尝试的重试有 8^(N−1) 个前缀：三次尝试为 64 个，十次约为 1.34 亿个。因此搜索是有界的：

- **限制**状态数、尝试次数和模拟时间，并在报告中写明。
- **剪枝**只在可靠的地方进行：已过截止时间的前缀结束；到达相同状态（尝试序号、已用时间、剩余时间）的前缀被合并。
- **确定性：**结果按固定顺序尝试，任何随机选择都来自报告打印出的种子，因此一次运行可以重放。
- **三种结果：***完整*，有限模型的每个状态都被访问过；*截断*，达到了某个限制，附带访问过的内容和停止它的限制，并且从不报告为完整；*反例*，一次超出上限或契约的执行，附带其 trace。

### 一个测试确立什么 :id=replay-oracle

- **没有任何运行过的执行超出算术上限。** 在 `ManualClock` 上运行的生成代码就是判定依据；失败时会打印 trace，以及它偏离计划时间线的第一步。时间预算已经在随机的重试和超时上测试了这一点。
- **每种最坏情况都有自己的见证。** 对于[示例](#example)，在其尝试次数提高到三次之后（每次 200 ms 超时，等待 50 ms，`total = "500ms"`）：

```text
longest wait     attempt 1 times out at 200ms, wait 50ms
                 attempt 2 times out at 450ms, wait 50ms
                 500ms: no time left, attempt 3 does not start              -> 500ms, 2 attempts
most attempts    attempt 1 fails at once, wait 50ms
                 attempt 2 fails at once, wait 50ms
                 attempt 3 starts at 100ms                                  -> 3 attempts
```

- **反例会让测试失败。** 开始了第四次尝试、或让调用方等待 520 ms 的生成代码会失败，并给出其 trace 和它离开计划的那一步。

与本页其余部分一样，不在范围之内的有：负载、网络时序、对算法表现的预测，以及对整个集群的保证。

## 规则 :id=rules

- **真正的主版本，由条件而不是日期启动。** 2.0 是[兼容性](reference/compatibility.md)意义上的主版本：它可以打破 1.x 所保持的内容。任何破坏性变更都会在其工作开始之前列在下面对应版本的小节中，并附带迁移指南。只有满足[其条件](#gate-2)时主版本才会开始，而且没有需要它的破坏性变更就不会发布主版本：2.0 之后的工作在 2.x 的次版本中发布，只有当其中某一项需要破坏性变更时才会有 3.0。
- **先主动开启，主版本中默认开启。** 主版本默认开启的功能，会先在上一个系列的某个次版本中以主动开启的方式发布（在稳定之前标记为 `@Experimental`），以便在成为默认值之前就得到使用。
- **证据优先。** 各项检查按照其能防止事故的证据顺序来实现。分析得出的发现以提示的形式报告：只有项目明确要求时，构建才会因其失败，契约就是这样一种要求。无效的声明仍然是错误，就像如今每一个 `R4C-*` 错误码一样。
- **热路径保持不变。** 成功时不分配内存，没有锁，不读取功能不需要的时钟；任何对策略的修改都要附上前后的 JMH 数据。分析发生在编译时和创建实例时，从不发生在调用中。
- **检查，而不是合成。** 团队选择策略及其数值；编译器用契约来检查它们，只推导出能由契约通过算术得出的值，并像写出的值一样打印在计划中。它从不选择需要它所没有的数据的数值：背后服务的延迟、错误率或容量。
- **自适应停留在计划之内。** 在运行时，策略可以降低一个限值并把它恢复到其上限，或者放弃计划允许的工作，例如一次无法在截止时间之前完成的尝试，但从不超出计划的最坏情况。每一个这样的决定都是一个事件和一项指标，并且可以在生效之前先观察；观察显示的是控制器何时会采取行动，而不是它最终会稳定在哪里。
- **按调用，而不是按系统。** 计划限定的是一次调用和一个实例能做什么。亚稳态故障取决于速率、队列和实例数量，因此通过计划的每一项检查并不能证明一个系统不会出现这类故障。
- **以测量为准，不做承诺。** 在测量之前不声称任何开销或速度（[基准测试](benchmarks.md)）。
- **库止于遥测。** 它通过 Micrometer 和 OpenTelemetry 发出指标；仪表盘和告警属于 Grafana 之类的工具。
- **注解处理器能看到什么。** 一个在 javac 和 ecj 上运行的处理器（本处理器在两者上都经过测试）只能看到签名，看不到方法体，也无法列出其依赖中的资源。因此，哪个受保护的方法调用了哪个，只能在运行时发现，而不是在编译时。

## 1.x：执行引擎 :id=line-1

已完成：八种策略，同步、异步和 Reactor（[策略](policies/README.md)）；由测试固定的语义（什么是一次尝试、什么会被重试、每次尝试的超时或包住整个重试的超时、什么会被取消、断路器记录什么）；组合注解和 `@PolicyOrder`（1.3.0）；时间预算、清单、截止时间以及下面标记为已完成的任务（1.4.0）。*已在 1.4.0 完成*表示已合并到 `main` 并随 1.4.0 发布，该版本计划于 2027 年 1 月 1 日发布；在该版本发布到 Maven Central 之前，它只存在于快照版本中。

1.x 剩下的工作，与其兼容。下面各节的任务也会先在这里以主动开启的方式发布：2.0 的*发布*一列和 2.x 的引言说明了何时发布。

| ID | 任务 | 完成标准 |
|---|---|---|
| R1-TEST-1 | **已在 1.4.0 完成**（#284）。文档写明测试所证明的内容：取消一个异步调用会传到被委托的调用（`design.md`），超时所在的层号，以及包住整个重试的超时（`policies/timeout.md`） | 各语言的页面都与测试一致 |
| R1-TEST-2 | **已在 1.4.0 完成**（#282）。一个测试在断路器位于重试之内和之外时运行同一个失败的操作 | 在内时记录三次失败，在外时记录一次 |
| R2-METRICS-1 | **已在 1.4.0 完成**（#282）。两个指标模块中的验收测试：一个操作失败两次，第三次尝试成功 | 能从指标中读出一次逻辑调用、三次尝试和一次成功 |
| R2-METRICS-2 | **已在 1.4.0 完成**（#298）。尝试次数成为单独的指标，作为新指标与现有指标并存：每次尝试的耗时及其序号，与逻辑调用分开，与 Polly 的报告方式相同（除 HTTP 的 `http.request.resend_count` 之外，OpenTelemetry 对此没有约定）。在此任务发布之前生成的同步重试不报告尝试次数。异步、Mono/Flux 和 Pipeline 会报告。已为重试的尝试完成；对冲的尝试留待 1.5（[设计](design.md#attempt-metrics)） | 验收测试无需公式即可读出三次尝试；现有指标不变 |
| R2-METRICS-3 | **已在 1.4.0 完成**（#283）。指标契约列出每一种状态转换，以及重试或对冲放弃的每一种原因 | `contract/metrics.txt` 包含它们 |
| R2-POLICY-1 | **已在 1.4.0 完成**（#294）。在同一个方法上同时设置每次尝试的超时和整个操作的上限：`@Timeout(value, total)`，建立在[截止时间](guides/deadlines.md)之上。在截止时间之内，超时等待其自身值与剩余时间中较小的那个；只要延迟过去之后还有剩余时间，重试就会开始新的尝试，即使剩余时间少于一次完整尝试所需：此时截止时间会切断这次尝试。只有能按时完成才开始尝试的规则不属于 1.4.0；它在 R3-ADAPT-1 中提出。`@Retry(maxDuration = …)` 仍然限定整个操作，但不切断已经开始的尝试（[超时](policies/timeout.md#total)）。不能用于 `Mono` 和 `Flux`（[R4C-ASY-005](errors.md#r4c-asy-005)） | 有使用 `ManualClock` 的测试，并且时间预算的最坏情况能识别它 |
| R2-POLICY-2 | **已在 1.4.0 完成**（#292）。`Pipeline` 可以接受一个顺序，就像 `@PolicyOrder` | 在任何顺序下 `Pipeline` 与生成的代码行为一致 |
| R2-COMPILER-1 | **已在 1.4.0 完成**（#285）。每个编译错误都说明如何修正，或链接到错误参考中对应的小节 | 有测试检查每一个错误码 |
| R2-COMPILER-2 | **提示。** 对于项目没有要求强制执行的发现，处理器以提示而不是错误的形式报告；目前它只报告错误。一个选项（名称在其 pull request 中确定）会把提示变成错误 | 有测试展示一条让构建通过的提示，以及该选项让构建失败 |
| R2-CONTRACT-1 | **契约。** `@ResilienceContract(maxLatency, maxAttempts, maxConcurrency, sideEffects)` 声明一个方法对其策略的期望，其单位和排除项见[契约计算什么](#contract-semantics)。它在编译时用处理器所知道的值（写出的值和内置的默认值）检查，并在创建实例时用实际生效的配置再检查一次，与时间预算相同（[R4C-REG-010](errors.md#r4c-reg-010)）：控制故障处理的设置往往直到某次故障执行它们时才被检查（PCheck）。`@TimeBudget` 保留为其 `maxLatency` 的简写。**`maxLatency`** 限定调用方的等待，而不是超时取消之后仍在进行的工作。**`maxAttempts`** 计算方法自身的重试或对冲可以开始的尝试；客户端库、代理或背后服务中的重试是看不到的，计算它们需要计划所没有的证据，例如团队的声明或 trace。**`maxConcurrency`** 计算一个实例中进行中的尝试，而不是整个集群中的：N 个副本最多可以接纳 N 倍的限值。无法证明的条款会失败，违反任一条款都会让构建或实例的创建失败：这是团队要求的 | [演算实例](#contract-cases)都是测试，其中包括：在 500 ms 的截止时间下，三次尝试通过一次早期失败违反 `maxAttempts = 2`，尽管时间够用；位于对冲之外的舱壁违反 `maxConcurrency`；提高尝试次数的具名 `config` 在创建实例时失败 |
| R2-CONTRACT-2 | **副作用。** `sideEffects` 取值为 `NONE`、`IDEMPOTENT`、`NON_IDEMPOTENT`，默认为 `UNKNOWN`，与 protobuf 的 `idempotency_level` 相同。在 `NON_IDEMPOTENT` 方法上使用重试或对冲会让构建失败；在契约中保持 `UNKNOWN` 的方法上使用重试会得到一条提示（R2-COMPILER-2）。对冲本身已经声明其方法是幂等的 | `NON_IDEMPOTENT` 方法上的对冲会失败；`UNKNOWN` 方法上的重试在给出提示后通过 |
| R2-CONTRACT-3 | **`Pipeline` 上的契约**，采用 R2-CONTRACT-1 的语义。`Pipeline` 在运行时构建，处理器从来看不到它，因此其条款只能在构建它时检查；这是一项单独的任务，在完成之前 `Pipeline` 没有契约 | 一个 `Pipeline` 与具有相同各层的生成代码，在每个[演算实例](#contract-cases)上给出相同的结果 |

## 2.0：计划即产品 :id=line-2

计划不再是一个需主动开启的 JSON 文件，而是成为代码、构建和遥测之间的契约。计划有两份：编译器写出的计划，包含注解所声明的内容；以及实例在其配置解析完成后所拥有的计划，它只存在于运行时。

| ID | 任务 | 发布 | 完成标准 |
|---|---|---|---|
| R2-PLAN-1 | **编译出的计划**，为每个受保护的类型写出：实际生效的顺序、写出的值、最坏情况、契约及每个条款的余量、每个策略的键（其类型和在注册表中的键），以及配置是否仍可改变每个策略（具名 `config`、配置键）。不包含默认值：默认值一旦改变，升级时就会重写所有计划（[设计](design.md#manifest)）；计划改为写明其规则集，因此其计算值可以重现（[三种值](#plan-values)）。其格式有文档，以便研究计划所不涉及内容的排队模型和模拟器能够读取它 | 1.x 主动开启，2.0 默认开启 | 计划的格式有文档，并由契约测试检查 |
| R2-PLAN-2 | 适用于任何构建的**计划检查**：`testkit` 的一个断言把项目的计划与提交到仓库的基线进行比较，并指出每一处变化（"`search`：最坏情况 3.6s → 7.2s"）。项目也可以在 CI 中，在某次部署的配置所得到的解析后计划（R2-PLAN-3）上运行它，因此对这些属性的修改会像对代码的修改一样被审查：配置变更会导致使用默认配置的测试发现不了的故障（ctest）。它只能看到 CI 提供给它的配置；其余的由创建实例时的检查覆盖。它从不列出 class path：它的输入是明确的，不完整的输入会失败（[计划检查证明什么](#plan-semantics)） | 1.x 主动开启，基于现有清单 | 策略的变化，无论在代码中还是在 CI 所检查的某个部署配置中，都会让检查失败，直到在同一个 pull request 中更新基线 |
| R2-PLAN-3 | **解析后的计划**：实例创建后所拥有的值，取自其快照，可通过注册表和端点读取，与编译出的计划并列 | 1.x 主动开启 | 有测试在两份计划中展示一个与注解不同的配置值 |
| R2-METRICS-4 | 每个指标的 `name` 标签都是计划中能找到的注册表键，按类型和键关联。这种关联是一对多的：按 `name` 共享的键会关联到使用它的每个方法（[三种标识](#telemetry-identity)） | 1.x | 有测试把运行中示例的指标与其计划关联起来，包括共享同一个重试的两个方法 |

2.0 打破的内容，也是与 1.x 唯一不兼容的变更：

- 清单成为编译出的计划：默认写出，仍然是 JSON，采用新的 `format`。`-Ar4c.manifest=false` 仍然可以关闭它，迁移指南会列出格式 1 与格式 2 之间的差异。

2.0 保持不变的内容（已决定）：

- 由 1.x 处理器生成的代码可以在 2.x 运行时上运行。这意味着在整个 2.x 系列中保留 `dev.resilience4cata.generated` 的成员以及生成的代码所调用的配置构建器。1.4.0 之前生成的类不报告调用次数，R2-METRICS-2 之前生成的同步重试不报告尝试次数（异步、Mono/Flux 和 Pipeline 会报告），没有计划的库不参与 2.x 的分析。
- 指标的名称和标签。新的指标（例如尝试次数）在 1.x 中添加；2.0 不移除任何指标，因此仪表盘和告警继续可用。
- [兼容性](reference/compatibility.md)列出的其他所有内容：注解、配置键、Java API、错误码、端点的 JSON、各集成的属性，以及最低 Java 21。

### 2.0 何时开始 :id=gate-2

所有者会在 1.4.0 之后大约六个月（2027 年年中）检查计划的状态。这是一次检查，而不是发布日期：2.0.0 在其条件满足时发布，从不因为某个日期到了而发布。三个步骤各有其前提条件：

| 步骤 | 它允许什么 | 前提条件 |
|---|---|---|
| 1.x 中的预览工作 | 清单的新字段、`@Experimental` API、主动开启的检查 | 本页中的语义，以及该任务的设计在其 pull request 中获得批准 |
| 在 2.0 分支上改变默认值 | 默认写出计划，格式 2 | 下面的每一项技术条件 |
| 发布 2.0.0 | 发布主版本 | 技术条件，以及计划检查的采用或所有者记录下来的决定（[见下文](#gate-2-decision)） |

**技术条件。** 必须全部通过：

- **格式迁移。** 计划检查能读取格式 1 和格式 2，有测试把在 1.x 中提交的基线与 2.0 的构建进行比较，迁移指南列出每一个改变的字段（[计划格式](#plan-format)）。
- **主动开启方式得到使用。** 计划的字段已在某个已发布的 1.x 次版本中发布，并已离开预览。
- **可重现的检查。** 计划检查的[演算实例](#plan-cases)通过：一次全新构建和一次增量构建写出相同的字节，在 javac 和 ECJ 上都是如此。
- **功能关闭时没有退化。** 在默认写出计划的情况下，生成的代码和分配门槛保持不变，各策略在一个和四个线程下的 JMH 数据在 ARM 和 x86 上于变更前后都经过测量（x86 的对比仍在 [plan-1.0](plan-1.0.md#after-10) 中待完成）。在两种机器上，开环负载下的故障和取消测试表现与之前相同。这些是质量的证据，而不是目标：任何相对于另一个库的倍数都不是条件。

**采用。** 一个信号是必需的，其他信号为检查提供参考：

- *必需：*至少三个本仓库之外的项目使用计划检查（R2-PLAN-2），可在公开代码中看到，或由其团队报告并允许将其计入。私有试点可以保持匿名（"一个支付团队"），但须经其同意。
- *参考：*在试点或生产环境中使用 resilience4cata 的组织；所有者以外发起 issue 或讨论的人，按作者而不是按 issue 统计，不计机器人和自动生成的 issue；第二位拥有合并或发布权限的人；一个报告过的 bug 或事故，是计划或其分析本可以发现的，并且属于下面的研究所统计的某一类（缺失或误用的超时、没有上限的重试、对不能安全重复的操作进行重试、相互矛盾的设置、与其所保护的对象一同失败的回退）。

#### 决定 :id=gate-2-decision

决定写在为这次检查开设的一个 GitHub issue 中，附上每项条件和信号所看到的证据。没有技术条件，2.0 不会开始。有了技术条件而没有必需的采用时，由所有者决定：发布，并在该 issue 中写明理由；或者推迟，计划在 1.x 中保持主动开启，并在那里定下下一次检查。在此期间 1.x 继续获得兼容的功能；其[支持](reference/support.md)不变。

### 按什么顺序 :id=delivery-order

每一步都需要它之前的各步。这条路径之外的工作，在其自身证据证明合理时，于兼容的次版本中发布。

| 步骤 | 任务 | 需要 |
|---|---|---|
| 1. 完成 1.4.0 | [1.x](#line-1) 中标记为已完成的任务 | — |
| 2. 语义与提示 | [契约](#contract-semantics)、[计划检查](#plan-semantics)和[遥测](#telemetry-semantics)，已写成文档；提示，R2-COMPILER-2 | 1 |
| 3. 主动开启的契约和编译出的计划 | R2-CONTRACT-1、R2-CONTRACT-2（其提示需要 R2-COMPILER-2）、R2-PLAN-1 | 2 |
| 4. CI 中的基线检查 | 基于编译出的计划的 R2-PLAN-2 | R2-PLAN-1 |
| 5. 部署检查 | R2-PLAN-3、基于解析后计划的 R2-PLAN-2、R2-METRICS-4 | 4 |
| 6. 观测到的一致性 | R3-ANALYSIS-4、R3-TRACE-2，及其[前提条件](#telemetry-conformance) | 5 |
| 7. 默认开启的计划 | 2.0，格式 2 | 各项[条件](#gate-2) |

适应与重放（R3-ADAPT-1 到 R3-ADAPT-4）、派生值（R3-DERIVE-1）和模拟（R3-SIM-1）在第 4 步之后于 2.x 的次版本中发布，每一项都在其自身证据证明合理时发布，并且从不拖住 2.0。`Pipeline` 上的契约（R2-CONTRACT-3）在第 3 步之后进行。

## 2.x：对整个系统进行推理 :id=line-3

编译器解释后果，而不只是报告错误。这些工作在 2.x 的次版本中演进，与 2.0 兼容；各 ID 保留其 `R3` 前缀，只有当其中某项任务需要破坏性变更时才会发布 3.0，该变更会在其工作开始之前列在这里。各项检查按其证据的顺序列出；每一项都会先在 1.x 或 2.x 中以主动开启的提示形式发布。当方法有契约时，检查以对应条款为准，违反即让构建失败；没有契约时，检查只是一条提示。

| ID | 任务 | 证据 | 完成标准 |
|---|---|---|---|
| R3-ANALYSIS-2 | **负载。** 计划说明，由方法自身的策略引起，一次逻辑调用最多会让方法背后的服务收到多少次调用：其重试或其对冲的尝试次数（同一方法上两者不会同时存在），按 `maxAttempts` 的方式计数。客户端库、代理或服务中的重试不计入 | 多层重试会相乘：SRE 一书和 AWS 给出了 64× 和 243× 的例子。在所研究的亚稳态事故中，重试策略是让故障持续下去的最常见因素；最多重试两次的策略最多把工作放大三倍，而没有上限的策略让系统没有任何稳定区域（Huang et al.） | 已知的情况在计划的测试中得出已知的数字，包括截止时间不会截断的早期失败 |
| R3-ANALYSIS-5 | **预算。** 没有负载预算的重试或对冲会被报告，优先于缺少抖动的情况：退避会分散重试，但不会限制其负载 | 重试 bug 大致平均地分布在是否重试、何时重试和如何重试三类之间；缺少上限和等待占其中三分之一，也是 WASABI 的检查器发现的大部分问题（Stoica et al.）。退避阻止了所复现的大多数恶性循环，但在达到其上限之后就不再起作用（Qian et al.），而且当客户端众多且彼此独立时并不能降低负载（Brooker）；gRPC 用令牌限制重试 | 没有预算的重试会得到提示；有预算的则不会 |
| R3-ANALYSIS-1 | **时间。** 每个远程调用都有超时；每次尝试的超时要放得进整个操作的上限；当外层上限截断了内层策略可能花费的时间时，构建会说明这一点，给出总和与截断点。必须彼此一致的设置组成一份目录，每一条都有 ID、测试和错误码：断路器的窗口至少是每次尝试超时的两倍，就像 .NET 的标准 HTTP 弹性处理器所检查的那样；对冲延迟短于每次尝试的超时；舱壁或限流器的等待时间短于包住它的超时；断路器的慢调用阈值不长于超时 | 在所研究的云系统超时 bug 中，78% 是缺少超时或超时使用不当（Dai et al.）。设置之间的依赖很常见，却很少有文档（cDep）；在所研究的部分故障中，48% 让某个功能卡住（Lou et al.） | 上面的示例报告可能为 700 ms，在 500 ms 处截断，并且目录中的每条规则都有一个失败的示例 |
| R3-ANALYSIS-3 | **语义。** 计划说明每个策略根据其位置观察到什么：断路器记录每次尝试还是整个操作，回退是否掩盖了拒绝。当回退的目标被声明时，调用与其所保护的方法相同依赖的回退会被报告，因为处理器无法读取方法体 | 大多数灾难性故障来自对非致命错误的错误处理（Yuan et al.）；回退到同一服务器以及嵌套调用上配置错误的超时，都属于服务级故障注入能够复现的 bug（Filibuster） | 这些值随 `@PolicyOrder` 变化 |
| R3-ANALYSIS-4 | **跨方法，在运行时。** 借助 1.4.0 的截止时间，在另一个受保护调用内部发起的受保护调用会在发生时被看到：进程内上下文携带外层调用，因此其嵌套深度和它所放大的尝试次数以指标形式报告，并且每次尝试都可以对照原始调用计数。其前提条件列在[按调用的一致性](#telemetry-conformance)中：上下文必须到达嵌套调用，无论是同步、异步还是 Reactor，并且计数是需要显式开启的功能，其开销经过测量。它看到的是一个进程之内的调用；仅凭计划文件得不到跨服务的拓扑，但计划可以导出为调用图，供能看到网络和服务网格的工具使用 | 跨服务的多层重试是上面代价最高的情况；处理器无法看到哪个方法调用了哪个 | 一个包含两个受保护类型的示例在运行时报告嵌套的重试，以及一次原始调用的尝试次数 |
| R3-DERIVE-1 | **推导出的值。** 有契约时，一个未写出、但能由契约通过算术得出的值会被推导出来，并像写出的值一样打印在计划中：在 `maxLatency = "300ms"` 下，两次尝试加一次 50 ms 的等待，会让一个没有值的 `@Timeout` 得到每次 (300 − 50) / 2 = 125 ms。推导出的超时会附带一条提示，说明它必须高于服务实测的尾部延迟：在同一个 `maxLatency` 下增加尝试次数会缩短它，而较短的超时会让放大更早开始（Huang et al.）。需要数据的值不会被推导，例如由延迟得出的对冲延迟，或由可用性目标得出的尝试次数 | 好的超时来自实测的百分位数，例如服务的 p99.9（Brooker），编译器看不到这些；算术它可以做 | 计划显示一个推导出的值及其提示，修改契约会改变它 |
| R3-ADAPT-1 | **契约内的自适应。** 在运行时，策略只在计划允许的范围内变化：跳过无法在截止时间之前完成的尝试（比 1.4.0 的截止时间更严格，后者只要还有剩余时间就开始尝试，R2-POLICY-1），在预算用尽时停止重试；自适应限流用它已有的算法（带指数平均的 Gradient2，以及 AIMD）在其 `minLimit` 与其上限之间变化，上限是契约的 `maxConcurrency`，没有契约时则是它自己的 `maxLimit`。每个决定都是一个事件和一项指标。一个限值只约束一个实例：许多实例同时处于其限值时，仍可能让背后的服务过载，只有该服务自身的准入控制才能限制这一点（Breakwater），而由延迟驱动的限值不保证在实例之间公平（Arun et al.） | gRPC 用调用的截止时间约束所有尝试；gRPC、Finagle 和 AWS SDK 用令牌限制重试。AWS 不建议把其自适应重试模式作为通用默认值，而断路器可能振荡（Brooker） | 使用 `ManualClock` 的测试：自适应限流从不超过其上限，被跳过的尝试不计为一次调用 |
| R3-ADAPT-2 | **影子模式。** 自适应限流计算其上限并报告它，但不执行：“本会把上限降到 60”是一个事件和一项指标，而调用继续使用当前生效的策略。影子限值永远看不到自己决定的效果，因此它显示的是控制器何时、朝哪个方向采取行动，而不是它最终会稳定在的限值 | 团队可以在控制器拒绝任何调用之前看到它会做什么；在没有反馈的情况下评估的决定，可能与实际部署的相同决定相差很大（Lécuyer et al.） | 有测试展示影子上限在负载下下降，而没有调用被拒绝 |
| R3-ADAPT-3 | **重放。** `testkit` 用 `ManualClock` 让一个限流算法在录制下来的按窗口观测序列（平均和最小延迟、吞吐量、进行中的调用、丢弃）上运行，并列出每个决定以及它是否停留在契约之内。重放录制时所用的算法可以检查它是否是确定性的。比较另一个算法只在其决定第一次与录制的决定不同的那个窗口之前有效，因为不同的决定本会改变之后的观测；重放会指出这个窗口。录制需要每个窗口一个事件，主动开启。一项改动会对延迟产生什么影响，以及那个窗口之后的决定，仍然需要受控的测试 | 基于轨迹的评估假设算法不会改变轨迹，当它改变轨迹时评估就有偏差（CausalSim）；在模拟中看起来更好的方案，在部署后并没有胜过一个简单的基线（Puffer） | 重放录制时所用的算法会逐一复现其决定；重放另一个算法会指出两者第一次出现分歧的窗口 |
| R3-ADAPT-4 | **团队自己的算法。** 一个公开的限流算法接口（`ResilienceAlgorithm`；名称在其 pull request 中确定），标记为 `@Experimental`，每个窗口调用一次，从不在调用中执行。库仍会把它的结果限制在 `minLimit` 与上限之间，并在算法抛出异常或错过其窗口时保留最后一个正常的限值，因此团队可以试用 PID 或其他控制器，而库不对其作出承诺 | Netflix 的 concurrency-limits 通过 `Limit` 接口提供其算法；学习得到的控制器无法完全离线审查，因此它们的限值在运行时强制执行（SOL） | 测试中编写的算法可以在影子模式和重放中运行，超过上限的结果会被限制，抛出异常的算法会保留最后一个正常的限值 |
| R3-SIM-1 | **重演最坏情况。** `testkit` 用 `ManualClock` 让一个类型的生成代码针对测试编写的、会失败的实现运行，并列出时间线：每次尝试、等待和截断。它根据结果和等待的[模型](#replay-model)，为每种最坏情况（最长的等待和最多的尝试次数）构建一个见证，就像服务级故障注入所做的那样（Filibuster），并且可以在写明的限制之内搜索这个有限模型，把一次运行报告为完整、截断或反例（[一次重放证明什么](#replay-semantics)）。见证显示某个值能被达到；只有算术上限覆盖每一次执行。它不模拟负载或宕机，因为那取决于计划所不具备的流量信息 | 亚稳态故障取决于负载、客户端数量以及服务之间的循环，并且在代码中没有任何 bug 时也会发生（Isaacs et al.） | 对上面的示例而言，有两个独立的见证：两次尝试的 500 ms，以及三次尝试；没有任何运行过的执行超出算术上限；达到其限制的搜索把自己报告为截断 |
| R3-TRACE-1 | **可追溯性。** 对 `examples` 中的一个操作：声明的策略、编译器检查的内容、计划、生成的代码、测试和指标，通过其注册表键关联起来 | — | 一个测试贯穿六个步骤 |
| R3-TRACE-2 | **一致性。** `testkit` 的一个断言，验证观察到的尝试次数和延迟没有超出计划允许的范围；在生产环境中，基于指标和 trace 的同样比较可以发现没有任何预算加以限制的放大。指标给出的是总数，无法证明最大值或百分位数；按原始调用的上限需要把其尝试关联起来，如 R3-ANALYSIS-4 所述，并且只有测试或完整的 trace 才能显示它（[按调用的一致性](#telemetry-conformance)） | 调用方观察到的情况可能与健康检查报告的不同（灰色故障） | 超出上限会让测试失败，并给出计划中的数字和离开计划的第一步；只看到部分调用的测试会说明看到了多少 |

3.0 会打破的内容：没有计划。上面的工作在 2.x 的次版本中发布，只有当其中某一项需要破坏性变更时才会发布 3.0。

## 范围之外 :id=out-of-scope

- 仪表盘和告警。
- 在运行时更改配置（[不在计划中](roadmap.md#not-planned)）。
- 代理、agent、字节码织入或反射。
- 在编译时读取方法体或构建调用图。
- 模拟负载或故障：混沌工具和负载测试工具用真实流量来做这件事。
- 根据目标（例如可用性目标）合成的策略：当故障相互关联时，重试只会增加负载而不会增加可用性，而好的取值需要背后服务的延迟、错误率和容量。团队自己的数字放在[组合注解](guides/bundles.md)中。
- 会增加工作量，或朝某个目标（例如一次尝试成功的估计概率）自行调整的自适应。
- 在运行时选择一组策略：各层是编译出来的，配置只改变它们的值。
- 内置的 PID 或模型预测控制器。对并发限值的反馈控制已有公开研究（Diao et al.、Hellerstein et al.），但每种设计都依赖为某一个系统辨识出的模型，其保证只在该模型附近成立；本库没有这样的模型，这也是 SEDA 等过载控制器选择 AIMD 的原因（Welsh 和 Culler）。团队可以接入自己的控制器（R3-ADAPT-4）。
- 约束求解器：契约的条款用算术检查。
- 排队模型、蒙特卡洛方法和对系统的模拟。它们是研究亚稳态故障的工具（Isaacs et al.），但其结果取决于本库所没有的速率和分布。计划的文档化格式是它们的输入（R2-PLAN-1）；R3-SIM-1 枚举一次调用的最坏情况。

## 来源 :id=sources

业界：

- Google, *Site Reliability Engineering*, "Addressing Cascading Failures":
  https://sre.google/sre-book/addressing-cascading-failures/
- M. Brooker, "Timeouts, retries and backoff with jitter", Amazon Builders' Library:
  https://builder.aws.com/content/3EumjoZascWd1oZiEgL8ORlv3qE/timeouts-retries-and-backoff-with-jitter
- M. Brooker, "Fixing retries with token buckets and circuit breakers" 和 "What is backoff for?":
  https://brooker.co.za/blog/2022/02/28/retries.html 和 https://brooker.co.za/blog/2022/08/11/backoff.html
- gRPC A6，客户端重试及重试限流：https://github.com/grpc/proposal/blob/master/A6-client-retries.md
- Polly 的遥测，以及 .NET 的 HTTP 弹性处理器：https://www.pollydocs.org/advanced/telemetry.html
  和 https://learn.microsoft.com/en-us/dotnet/core/resilience/http-resilience
- .NET 标准 HTTP 弹性处理器在其源码中的检查：
  https://source.dot.net/Microsoft.Extensions.Http.Resilience/Resilience/Internal/Validators/HttpStandardResilienceOptionsCustomValidator.cs.html
- protobuf，`MethodOptions.idempotency_level`：
  https://protobuf.dev/reference/java/api-docs/com/google/protobuf/DescriptorProtos.MethodOptions.IdempotencyLevel.html
- AWS SDK 的重试模式，以及何时不建议使用自适应模式：
  https://docs.aws.amazon.com/sdkref/latest/guide/feature-retry-behavior.html 和
  https://docs.aws.amazon.com/general/latest/gr/api-retries.html
- Netflix concurrency-limits、Gradient2、AIMD 和 `Limit` 接口：https://github.com/Netflix/concurrency-limits
- Finagle，重试预算和超时：https://twitter.github.io/finagle/guide/Clients.html
- OpenTelemetry HTTP 语义约定（`http.request.resend_count`）：
  https://opentelemetry.io/docs/specs/semconv/http/http-spans/

研究：

- L. Huang et al., "Metastable Failures in the Wild", OSDI 2022:
  https://www.usenix.org/conference/osdi22/presentation/huang-lexiang
- R. Isaacs, P. Alvaro et al., "Analyzing Metastable Failures", HotOS 2025:
  https://doi.org/10.1145/3713082.3730380
- B. Stoica et al., "If At First You Don't Succeed, Try, Try, Again…?" (WASABI), SOSP 2024: https://doi.org/10.1145/3694715.3695971 和
  https://github.com/bastoica/wasabi
- Y. Qian, W. Fan, L. Tan, Y. Zhang, "Vicious Cycles in Distributed Software Systems", ASE 2023:
  https://www.cs.purdue.edu/homes/lintan/publications/vc-ase23.pdf
- T. Dai, J. He, X. Gu, S. Lu, "Understanding Real-World Timeout Problems in Cloud Server Systems", IC2E 2018:
  https://tingdai.github.io/files/understanding_IC2E18.pdf
- J. He, T. Dai, X. Gu, TFix+，通过逐层深入分析修复的超时缺陷：https://arxiv.org/abs/2110.04101
- C. Lou, P. Huang, S. Smith, "Understanding, Detecting and Localizing Partial Failures in Large System Software",
  NSDI 2020: https://www.usenix.org/conference/nsdi20/presentation/lou
- P. Huang et al., "Gray Failure: The Achilles' Heel of Cloud-Scale Systems", HotOS 2017:
  https://doi.org/10.1145/3102980.3103005
- D. Yuan et al., "Simple Testing Can Prevent Most Critical Failures", OSDI 2014:
  https://www.usenix.org/conference/osdi14/technical-sessions/presentation/yuan
- T. Xu et al., "Early Detection of Configuration Errors to Reduce Failure Damage" (PCheck), OSDI 2016:
  https://www.usenix.org/conference/osdi16/technical-sessions/presentation/xu
- X. Sun et al., "Testing Configuration Changes in Context to Prevent Production Failures" (ctest), OSDI 2020:
  https://www.usenix.org/conference/osdi20/presentation/sun
- Q. Chen et al., "Understanding and Discovering Software Configuration Dependencies in Cloud and Datacenter Systems"
  (cDep), ESEC/FSE 2020: https://tianyin.github.io/pub/cdep.pdf
- C. S. Meiklejohn et al., "Service-Level Fault Injection Testing" (Filibuster), SoCC 2021:
  https://doi.org/10.1145/3472883.3487005
- I. Cho et al., "Overload Control for µs-scale RPCs with Breakwater", OSDI 2020:
  https://www.usenix.org/conference/osdi20/presentation/cho
- V. Arun, M. Alizadeh, H. Balakrishnan, "Starvation in End-to-End Congestion Control", SIGCOMM 2022:
  https://people.csail.mit.edu/venkatar/cc-starvation.pdf
- M. Welsh, D. Culler, "Adaptive Overload Control for Busy Internet Servers", USITS 2003:
  https://www.usenix.org/legacy/event/usits03/tech/full_papers/welsh/welsh_html/usits.html
- Y. Diao et al., "Using MIMO Feedback Control to Enforce Policies for Interrelated Metrics With Application to the
  Apache Web Server", NOMS 2002: https://cs.uwaterloo.ca/~brecht/servers/readings-new/noms2002_MIMO.pdf
- J. L. Hellerstein, Y. Diao, S. Parekh, D. M. Tilbury, *Feedback Control of Computing Systems*, Wiley-IEEE Press, 2004.
- M. Lécuyer et al., "Harvesting Randomness to Optimize Distributed Systems", HotNets 2017:
  https://sidsen.azurewebsites.net/papers/harvest-hotnets17.pdf
- A. Alomar et al., "CausalSim: A Causal Framework for Unbiased Trace-Driven Simulation", NSDI 2023:
  https://www.usenix.org/conference/nsdi23/presentation/alomar
- F. Y. Yan et al., "Learning in situ: a randomized experiment in video streaming" (Puffer), NSDI 2020:
  https://www.usenix.org/conference/nsdi20/presentation/yan
- Y. Wang et al., "SOL: Safe On-Node Learning in Cloud Platforms", ASPLOS 2022: https://arxiv.org/abs/2201.10477
