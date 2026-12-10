# 迈向 2.0 和 3.0：弹性策略的编译器 :id=vision

resilience4cata 起初是一个不用代理的弹性库：注解处理器写出框架原本要在运行时构建的代码。因为处理器在代码运行之前就能看到一个方法的全部策略，它可以做到比一个库更多的事：检查这些策略，解释它们加起来意味着什么，并把每一个策略与生产环境中观察到的情况联系起来。本页规划了接下来两个主版本的这一方向。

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

团队声明两件事：它应用什么，即策略；以及它对这些策略有什么期望，即一份**契约**：操作最多可以花多长时间，最多可以向背后的服务发出多少次调用，最多可以有多少个同时运行，以及重复执行它是否安全。`@TimeBudget` 就是这份契约的第一个条款，编译器已经在用策略来检查它。契约是架构师的工具：一个在 pull request 中审查、由每次构建守住的上限。

## 规则 :id=rules

- **真正的主版本，由条件而不是日期启动。** 2.0 和 3.0 是[兼容性](reference/compatibility.md)意义上的主版本：每一个都可以打破上一个系列所保持的内容。任何破坏性变更都会在其工作开始之前列在下面对应版本的小节中，并附带迁移指南。只有满足[其条件](#gate-2)时主版本才会开始，而且没有需要它的破坏性变更就不会发布主版本。
- **先主动开启，主版本中默认开启。** 主版本默认开启的功能，会先在上一个系列的某个次版本中以主动开启的方式发布（在稳定之前标记为 `@Experimental`），以便在成为默认值之前就得到使用。
- **证据优先。** 各项检查按照其能防止事故的证据顺序来实现。分析得出的发现以提示的形式报告：只有项目明确要求时，构建才会因其失败，契约就是这样一种要求。无效的声明仍然是错误，就像如今每一个 `R4C-*` 错误码一样。
- **热路径保持不变。** 成功时不分配内存，没有锁，不读取功能不需要的时钟；任何对策略的修改都要附上前后的 JMH 数据。分析发生在编译时和创建实例时，从不发生在调用中。
- **检查，而不是合成。** 团队选择策略及其数值；编译器用契约来检查它们，只推导出能由契约通过算术得出的值，并像写出的值一样打印在计划中。它从不选择需要它所没有的数据的数值：背后服务的延迟、错误率或容量。
- **自适应停留在计划之内。** 在运行时，策略可以降低一个限值并把它恢复到其上限，或者放弃计划允许的工作，例如一次无法在截止时间之前完成的尝试，但从不超出计划的最坏情况。每一个这样的决定都是一个事件和一项指标，并且可以在生效之前先观察；观察显示的是控制器何时会采取行动，而不是它最终会稳定在哪里。
- **按调用，而不是按系统。** 计划限定的是一次调用和一个实例能做什么。亚稳态故障取决于速率、队列和实例数量，因此通过计划的每一项检查并不能证明一个系统不会出现这类故障。
- **以测量为准，不做承诺。** 在测量之前不声称任何开销或速度（[基准测试](benchmarks.md)）。
- **库止于遥测。** 它发出指标；仪表盘和告警属于 Grafana 之类的工具。
- **注解处理器能看到什么。** 一个在 javac 和 ecj 上运行的处理器（本处理器在两者上都经过测试）只能看到签名，看不到方法体，也无法列出其依赖中的资源。因此，哪个受保护的方法调用了哪个，只能在运行时发现，而不是在编译时。

## 1.x：执行引擎 :id=line-1

已完成：八种策略，同步、异步和 Reactor（[策略](policies/README.md)）；由测试固定的语义（什么是一次尝试、什么会被重试、每次尝试的超时或包住整个重试的超时、什么会被取消、断路器记录什么）；组合注解和 `@PolicyOrder`（1.3.0）；时间预算和清单（1.4.0）。

1.x 剩下的工作，与其兼容。2.0 和 3.0 的任务也会先在这里以主动开启的方式发布：2.0 的*发布*一列和 3.0 的引言说明了何时发布。

| ID | 任务 | 完成标准 |
|---|---|---|
| R1-TEST-1 | 文档写明测试所证明的内容：取消一个异步调用会传到被委托的调用（`design.md`），超时所在的层号，以及包住整个重试的超时（`policies/timeout.md`） | 各语言的页面都与测试一致 |
| R1-TEST-2 | 一个测试在断路器位于重试之内和之外时运行同一个失败的操作 | 在内时记录三次失败，在外时记录一次 |
| R2-METRICS-1 | 两个指标模块中的验收测试：一个操作失败两次，第三次尝试成功 | 能从指标中读出一次逻辑调用、三次尝试和一次成功 |
| R2-METRICS-2 | 尝试次数成为单独的指标，作为新指标与现有指标并存：每次尝试的耗时及其序号，与逻辑调用分开，与 Polly 的报告方式相同（除 HTTP 的 `http.request.resend_count` 之外，OpenTelemetry 对此没有约定）。在此任务发布之前生成的代码不报告尝试次数 | 验收测试无需公式即可读出三次尝试；现有指标不变 |
| R2-METRICS-3 | 指标契约列出每一种状态转换，以及重试或对冲放弃的每一种原因 | `contract/metrics.txt` 包含它们 |
| R2-POLICY-1 | 在同一个方法上同时设置每次尝试的超时和整个操作的上限，通过计划在 1.5.0 中实现的[截止时间](roadmap.md#deadlines)；无法在截止时间之前完成的尝试不会开始。`@Retry(maxDuration = …)` 如今已经可以限定整个操作，但它在每次等待之前做决定，从不停止已经开始的尝试；两者的关系在其 pull request 中说明 | 有使用 `ManualClock` 的测试，并且时间预算的最坏情况能识别它 |
| R2-POLICY-2 | `Pipeline` 可以接受一个顺序，就像 `@PolicyOrder` | 在任何顺序下 `Pipeline` 与生成的代码行为一致 |
| R2-COMPILER-1 | 每个编译错误都说明如何修正，或链接到错误参考中对应的小节 | 有测试检查每一个错误码 |
| R2-COMPILER-2 | **提示。** 对于项目没有要求强制执行的发现，处理器以提示而不是错误的形式报告；目前它只报告错误。一个选项（名称在其 pull request 中确定）会把提示变成错误 | 有测试展示一条让构建通过的提示，以及该选项让构建失败 |
| R2-CONTRACT-1 | **契约。** `@ResilienceContract(maxLatency, maxAttempts, maxConcurrency, sideEffects)` 声明一个方法对其策略的期望。它在编译时用写出的值和默认值对照策略检查，并在创建实例时用解析后的配置再检查一次，与时间预算相同（[R4C-REG-010](errors.md#r4c-reg-010)）：控制故障处理的设置往往直到某次故障执行它们时才被检查（PCheck）。`@TimeBudget` 保留为其 `maxLatency` 的简写。`maxAttempts` 计算可以开始的尝试：方法的重试或对冲的尝试，被截止时间截断时更少（R2-POLICY-1）；只有不大于它的舱壁或自适应限流才能满足 `maxConcurrency`，它限定的是一个实例，而不是整个集群。违反任一条款都会让构建失败：这是团队要求的 | 测试：即使时间够用，三次尝试也违反 `maxAttempts = 2`；提高尝试次数的具名 `config` 在创建实例时失败 |
| R2-CONTRACT-2 | **副作用。** `sideEffects` 取值为 `NONE`、`IDEMPOTENT`、`NON_IDEMPOTENT`，默认为 `UNKNOWN`，与 protobuf 的 `idempotency_level` 相同。在 `NON_IDEMPOTENT` 方法上使用重试或对冲会让构建失败；在契约中保持 `UNKNOWN` 的方法上使用重试会得到一条提示（R2-COMPILER-2）。对冲本身已经声明其方法是幂等的 | `NON_IDEMPOTENT` 方法上的对冲会失败；`UNKNOWN` 方法上的重试在给出提示后通过 |

## 2.0：计划即产品 :id=line-2

计划不再是一个需主动开启的 JSON 文件，而是成为代码、构建和遥测之间的契约。计划有两份：编译器写出的计划，包含注解所声明的内容；以及实例在其配置解析完成后所拥有的计划，它只存在于运行时。

| ID | 任务 | 发布 | 完成标准 |
|---|---|---|---|
| R2-PLAN-1 | **编译出的计划**，为每个受保护的类型写出：实际生效的顺序、写出的值、最坏情况、契约及每个条款的余量、每个策略的键（其类型和在注册表中的键），以及配置是否仍可改变每个策略（具名 `config`、配置键）。不包含默认值：默认值一旦改变，升级时就会重写所有计划（[设计](design.md#manifest)）。其格式有文档，以便研究计划所不涉及内容的排队模型和模拟器能够读取它 | 1.x 主动开启，2.0 默认开启 | 计划的格式有文档，并由契约测试检查 |
| R2-PLAN-2 | 适用于任何构建的**计划检查**：`testkit` 的一个断言把项目的计划与提交到仓库的基线进行比较，并指出每一处变化（"`search`：最坏情况 3.6s → 7.2s"）。它也会在某次部署的配置所得到的解析后计划（R2-PLAN-3）上运行，因此对属性的修改会像对代码的修改一样被审查：配置变更会导致使用默认配置的测试发现不了的故障（ctest）。如何找到这些计划在其 pull request 中决定，因为在 class path 上列出资源的做法不可移植 | 1.x 主动开启，基于现有清单 | 策略的变化，无论在代码中还是在某次部署的配置中，都不可能不出现在其 pull request 中就进入发布版本 |
| R2-PLAN-3 | **解析后的计划**：实例创建后所拥有的值，取自其快照，可通过注册表和端点读取，与编译出的计划并列 | 1.x 主动开启 | 有测试在两份计划中展示一个与注解不同的配置值 |
| R2-METRICS-4 | 每个指标的 `name` 标签都是计划中能找到的注册表键，按类型和键关联 | 1.x | 有测试把运行中示例的指标与其计划关联起来 |

2.0 打破的内容，也是与 1.x 唯一不兼容的变更：

- 清单成为编译出的计划：默认写出，仍然是 JSON，采用新的 `format`。`-Ar4c.manifest=false` 仍然可以关闭它，迁移指南会列出格式 1 与格式 2 之间的差异。

2.0 保持不变的内容（已决定）：

- 由 1.x 处理器生成的代码可以在 2.x 运行时上运行。这意味着在整个 2.x 系列中保留 `dev.resilience4cata.generated` 的成员以及生成的代码所调用的配置构建器。1.4.0 之前生成的类不报告调用次数，R2-METRICS-2 之前生成的类不报告尝试次数，没有计划的库不参与 3.0 的分析。
- 指标的名称和标签。新的指标（例如尝试次数）在 1.x 中添加；2.0 不移除任何指标，因此仪表盘和告警继续可用。
- [兼容性](reference/compatibility.md)列出的其他所有内容：注解、配置键、Java API、错误码、端点的 JSON、各集成的属性，以及最低 Java 21。

### 2.0 何时开始 :id=gate-2

当编译出的计划的主动开启方式得到使用之后，2.0 才会把它变为默认。所有者会在 1.4.0 之后大约六个月（2027 年年中）检查以下信号；在大多数信号满足之前，计划在 1.x 中保持主动开启：

- 三个或更多项目外部的组织在试点或生产环境中使用 resilience4cata。
- 十个或更多由所有者以外的人发起的 issue 或讨论，其中一些涉及计划或分析。
- 第二位拥有合并或发布权限的维护者。
- 使用计划检查（R2-PLAN-2）的项目，通过 issue 或代码搜索统计。
- 至少一个报告过的 bug 或事故，是计划或其分析本可以发现的，并且属于下面的研究所统计的某一类：缺失或误用的超时、没有上限的重试、对不能安全重复的操作进行重试、相互矛盾的设置，或者与其所保护的对象一同失败的回退。

## 3.0：对整个系统进行推理 :id=line-3

编译器解释后果，而不只是报告错误。各项检查按其证据的顺序列出；每一项都会先在 1.x 或 2.x 中以主动开启的提示形式发布。当方法有契约时，检查以对应条款为准，违反即让构建失败；没有契约时，检查只是一条提示。

| ID | 任务 | 证据 | 完成标准 |
|---|---|---|---|
| R3-ANALYSIS-2 | **负载。** 计划说明一次逻辑调用最多会让方法背后的服务收到多少次调用：其重试或其对冲的尝试次数（同一方法上两者不会同时存在），当外层上限截断它们时则更少 | 多层重试会相乘：SRE 一书和 AWS 给出了 64× 和 243× 的例子。在所研究的亚稳态事故中，重试策略是让故障持续下去的最常见因素；最多重试两次的策略最多把工作放大三倍，而没有上限的策略让系统没有任何稳定区域（Huang et al.） | 已知的情况在计划的测试中得出已知的数字 |
| R3-ANALYSIS-5 | **预算。** 没有负载预算的重试或对冲会被报告，优先于缺少抖动的情况：退避会分散重试，但不会限制其负载 | 重试 bug 大致平均地分布在是否重试、何时重试和如何重试三类之间；缺少上限和等待占其中三分之一，也是 WASABI 的检查器发现的大部分问题（Stoica et al.）。退避阻止了所复现的大多数恶性循环，但在达到其上限之后就不再起作用（Qian et al.），而且当客户端众多且彼此独立时并不能降低负载（Brooker）；gRPC 用令牌限制重试 | 没有预算的重试会得到提示；有预算的则不会 |
| R3-ANALYSIS-1 | **时间。** 每个远程调用都有超时；每次尝试的超时要放得进整个操作的上限；当外层上限截断了内层策略可能花费的时间时，构建会说明这一点，给出总和与截断点。必须彼此一致的设置组成一份目录，每一条都有 ID、测试和错误码：断路器的窗口至少是每次尝试超时的两倍，就像 .NET 的标准 HTTP 弹性处理器所检查的那样；对冲延迟短于每次尝试的超时；舱壁或限流器的等待时间短于包住它的超时；断路器的慢调用阈值不长于超时 | 在所研究的云系统超时 bug 中，78% 是缺少超时或超时使用不当（Dai et al.）。设置之间的依赖很常见，却很少有文档（cDep）；在所研究的部分故障中，48% 让某个功能卡住（Lou et al.） | 下面的示例报告可能为 700 ms，在 500 ms 处截断，并且目录中的每条规则都有一个失败的示例 |
| R3-ANALYSIS-3 | **语义。** 计划说明每个策略根据其位置观察到什么：断路器记录每次尝试还是整个操作，回退是否掩盖了拒绝。当回退的目标被声明时，调用与其所保护的方法相同依赖的回退会被报告，因为处理器无法读取方法体 | 大多数灾难性故障来自对非致命错误的错误处理（Yuan et al.）；回退到同一服务器以及嵌套调用上配置错误的超时，都属于服务级故障注入能够复现的 bug（Filibuster） | 这些值随 `@PolicyOrder` 变化 |
| R3-ANALYSIS-4 | **跨方法，在运行时。** 借助 1.5.0 的截止时间，在另一个受保护调用内部发起的受保护调用会在发生时被看到：其嵌套深度和它所放大的调用次数以指标形式报告。计划还可以导出为调用图，供能看到网络和服务网格的工具使用，而这些是计划看不到的 | 跨服务的多层重试是上面代价最高的情况；处理器无法看到哪个方法调用了哪个 | 一个包含两个受保护类型的示例在运行时报告嵌套的重试 |
| R3-DERIVE-1 | **推导出的值。** 有契约时，一个未写出、但能由契约通过算术得出的值会被推导出来，并像写出的值一样打印在计划中：在 `maxLatency = "300ms"` 下，两次尝试加一次 50 ms 的等待，会让一个没有值的 `@Timeout` 得到每次 (300 − 50) / 2 = 125 ms。推导出的超时会附带一条提示，说明它必须高于服务实测的尾部延迟：在同一个 `maxLatency` 下增加尝试次数会缩短它，而较短的超时会让放大更早开始（Huang et al.）。需要数据的值不会被推导，例如由延迟得出的对冲延迟，或由可用性目标得出的尝试次数 | 好的超时来自实测的百分位数，例如服务的 p99.9（Brooker），编译器看不到这些；算术它可以做 | 计划显示一个推导出的值及其提示，修改契约会改变它 |
| R3-ADAPT-1 | **契约内的自适应。** 在运行时，策略只在计划允许的范围内变化：跳过无法在截止时间之前完成的尝试，在预算用尽时停止重试；自适应限流用它已有的算法（带指数平均的 Gradient2，以及 AIMD）在其 `minLimit` 与其上限之间变化，上限是契约的 `maxConcurrency`，没有契约时则是它自己的 `maxLimit`。每个决定都是一个事件和一项指标。一个限值只约束一个实例：许多实例同时处于其限值时，仍可能让背后的服务过载，只有该服务自身的准入控制才能限制这一点（Breakwater），而由延迟驱动的限值不保证在实例之间公平（Arun et al.） | gRPC 用调用的截止时间约束所有尝试；gRPC、Finagle 和 AWS SDK 用令牌限制重试。AWS 不建议把其自适应重试模式作为通用默认值，而断路器可能振荡（Brooker） | 使用 `ManualClock` 的测试：自适应限流从不超过其上限，被跳过的尝试不计为一次调用 |
| R3-ADAPT-2 | **影子模式。** 自适应限流计算其上限并报告它，但不执行：“本会把上限降到 60”是一个事件和一项指标，而调用继续使用当前生效的策略。影子限值永远看不到自己决定的效果，因此它显示的是控制器何时、朝哪个方向采取行动，而不是它最终会稳定在的限值 | 团队可以在控制器拒绝任何调用之前看到它会做什么；在没有反馈的情况下评估的决定，可能与实际部署的相同决定相差很大（Lécuyer et al.） | 有测试展示影子上限在负载下下降，而没有调用被拒绝 |
| R3-ADAPT-3 | **重放。** `testkit` 用 `ManualClock` 让一个限流算法在录制下来的按窗口观测序列（平均和最小延迟、吞吐量、进行中的调用、丢弃）上运行，并列出每个决定以及它是否停留在契约之内。重放录制时所用的算法可以检查它是否是确定性的；重放另一个算法只在其限值第一次与录制的限值不同的那个窗口之前有效，因为那个限值本会改变它所观察到的内容，重放会指出这个窗口。录制需要每个窗口一个事件，主动开启。一项改动会对延迟产生什么影响，以及那个窗口之后的决定，仍然需要受控的测试 | 基于轨迹的评估假设算法不会改变轨迹，当它改变轨迹时评估就有偏差（CausalSim）；在模拟中看起来更好的方案，在部署后并没有胜过一个简单的基线（Puffer） | 重放录制时所用的算法会逐一复现其决定；重放另一个算法会指出两者第一次出现分歧的窗口 |
| R3-ADAPT-4 | **团队自己的算法。** 一个公开的限流算法接口（`ResilienceAlgorithm`；名称在其 pull request 中确定），标记为 `@Experimental`，每个窗口调用一次，从不在调用中执行。库仍会把它的结果限制在 `minLimit` 与上限之间，并在算法抛出异常或错过其窗口时保留最后一个正常的限值，因此团队可以试用 PID 或其他控制器，而库不对其作出承诺 | Netflix 的 concurrency-limits 通过 `Limit` 接口提供其算法；学习得到的控制器无法完全离线审查，因此它们的限值在运行时强制执行（SOL） | 测试中编写的算法可以在影子模式和重放中运行，超过上限的结果会被限制，抛出异常的算法会保留最后一个正常的限值 |
| R3-SIM-1 | **重演最坏情况。** `testkit` 用 `ManualClock` 让一个类型的生成代码针对测试编写的、会失败的实现运行，并列出时间线：每次尝试、等待和截断。它枚举每次尝试的结果（被重试的失败、不被重试的失败、超时、拒绝）及其组合，就像服务级故障注入所做的那样（Filibuster），以及其中的最坏情况；它不模拟负载或宕机，因为那取决于计划所不具备的流量信息 | 亚稳态故障取决于负载、客户端数量以及服务之间的循环，并且在代码中没有任何 bug 时也会发生（Isaacs et al.） | 时间线与计划的最坏情况一致，由测试保证 |
| R3-TRACE-1 | **可追溯性。** 对 `examples` 中的一个操作：声明的策略、编译器检查的内容、计划、生成的代码、测试和指标，通过其注册表键关联起来 | — | 一个测试贯穿六个步骤 |
| R3-TRACE-2 | **一致性。** `testkit` 的一个断言，验证观察到的尝试次数和延迟没有超出计划允许的范围；在生产环境中，同样的比较可以发现没有任何预算加以限制的放大 | 调用方观察到的情况可能与健康检查报告的不同（灰色故障） | 超出上限会让测试失败，并给出计划中的数字 |

3.0 打破的内容：目前没有计划。它的工作会在 2.x 的次版本中发布，只有当其中某一项需要破坏性变更时才会发布 3.0。

## 一个操作贯穿三个系列 :id=example

`quotePrice()` 进行三次尝试，每次给 200 ms，两次之间固定等待 50 ms（`backoff = FIXED`），并且整个操作必须在 500 ms 内结束。

- **现在（1.4.0）。** `@Retry(maxDuration = "500ms")` 可以限定整个操作，但它在每次等待之前做决定，从不停止已经开始的尝试：第三次尝试在 450 + 50 = 500 ms 时开始，最坏情况是 700 ms。使用 `@TimeBudget("500ms")` 时，构建会以 [R4C-BUD-001](errors.md#r4c-bud-001) 失败并给出总和：3 × 200 ms + 50 ms + 50 ms = 700 ms。使用 `@PolicyOrder({TIMEOUT, RETRY})` 时，最坏情况就是外层超时，700 ms 不会显示出来。
- **之后的 1.x 次版本，主动开启。** 截止时间让这一策略可以按本意声明。一条提示会说明这些尝试可能花费 700 ms，截止时间在 500 ms 处截断它们，第三次尝试永远不会开始（200 + 50 + 200 + 50 = 500 ms）：背后的服务每次报价最多收到两次调用。如果重试没有预算，另一条提示会指出这一点。使用 `@ResilienceContract(maxLatency = "500ms", maxAttempts = 2)` 时构建通过；之后某个把每次尝试的时间降到 100 ms 的 pull request 会让构建失败：100 + 50 + 100 + 50 + 100 = 400 ms，第三次尝试放得下，服务可能收到三次调用，尽管时间仍然够用。
- **2.0。** 计划默认写出，其中包含契约和每个条款的余量，因此审查者能在 pull request 中看到一项改动让操作离其上限近了多少。
- **3.0。** 当一个自带三次重试的调用方调用 `quotePrice()` 时，运行时检查会报告这种嵌套：调用方的一次调用最多让服务收到六次调用，是该方法的契约单独允许的三倍。指标会在生产环境中证实它。

## 不在范围内 :id=out-of-scope

- 仪表盘和告警。
- 在运行时修改配置（[不在计划内](roadmap.md#not-planned)）。
- 代理、agent、字节码织入或反射。
- 在编译时读取方法体或构建调用图。
- 模拟负载或宕机：混沌工程和负载测试工具会用真实流量来做这件事。
- 根据目标合成策略，例如可用性目标：当故障相互关联时，重试只增加负载而不增加可用性，而且好的数值需要背后服务的延迟、错误率和容量。团队自己的数值放在[组合注解](guides/bundles.md)中。
- 会增加工作、或朝某个目标自行调整的自适应，例如根据一次尝试成功的估计概率。
- 在运行时选择一组策略：各层是编译进去的，配置只能改变它们的值。
- 内置 PID 或模型预测控制器。并发限值的反馈控制已有公开研究（Diao et al.、Hellerstein et al.），但每种设计都依赖为某一个系统辨识出的模型，其保证只在该模型附近成立；库没有这样的模型，这也是为什么像 SEDA 这样的过载控制器选择了 AIMD（Welsh and Culler）。团队可以接入自己的控制器（R3-ADAPT-4）。
- 约束求解器：契约的条款用算术就能检查。
- 排队模型、蒙特卡洛和对整个系统的模拟。它们是研究亚稳态故障的工具（Isaacs et al.），但其结果取决于库所没有的速率和分布。计划有文档的格式就是它们的输入（R2-PLAN-1）；R3-SIM-1 枚举的是一次调用的最坏情况。

## 来源 :id=sources

业界：

- Google，《Site Reliability Engineering》，"Addressing Cascading Failures"：
  https://sre.google/sre-book/addressing-cascading-failures/
- M. Brooker，"Timeouts, retries and backoff with jitter"，Amazon Builders' Library：
  https://builder.aws.com/content/3EumjoZascWd1oZiEgL8ORlv3qE/timeouts-retries-and-backoff-with-jitter
- M. Brooker，"Fixing retries with token buckets and circuit breakers" 和 "What is backoff for?"：
  https://brooker.co.za/blog/2022/02/28/retries.html 和 https://brooker.co.za/blog/2022/08/11/backoff.html
- gRPC A6，客户端重试及其限流：https://github.com/grpc/proposal/blob/master/A6-client-retries.md
- Polly 的遥测，以及 .NET 的 HTTP 弹性处理器：https://www.pollydocs.org/advanced/telemetry.html 和
  https://learn.microsoft.com/en-us/dotnet/core/resilience/http-resilience
- .NET 标准 HTTP 弹性处理器的检查，见其源码：
  https://source.dot.net/Microsoft.Extensions.Http.Resilience/Resilience/Internal/Validators/HttpStandardResilienceOptionsCustomValidator.cs.html
- protobuf，`MethodOptions.idempotency_level`：
  https://protobuf.dev/reference/java/api-docs/com/google/protobuf/DescriptorProtos.MethodOptions.IdempotencyLevel.html
- AWS SDK 的重试模式，以及何时不建议使用自适应模式：
  https://docs.aws.amazon.com/sdkref/latest/guide/feature-retry-behavior.html 和
  https://docs.aws.amazon.com/general/latest/gr/api-retries.html
- Netflix concurrency-limits、Gradient2、AIMD 与 `Limit` 接口：https://github.com/Netflix/concurrency-limits
- Finagle，重试预算与超时：https://twitter.github.io/finagle/guide/Clients.html
- OpenTelemetry HTTP 语义约定（`http.request.resend_count`）：
  https://opentelemetry.io/docs/specs/semconv/http/http-spans/

研究：

- L. Huang et al., "Metastable Failures in the Wild", OSDI 2022:
  https://www.usenix.org/conference/osdi22/presentation/huang-lexiang
- R. Isaacs, P. Alvaro et al., "Analyzing Metastable Failures", HotOS 2025:
  https://doi.org/10.1145/3713082.3730380
- B. Stoica et al., "If At First You Don't Succeed, Try, Try, Again…?" (WASABI), SOSP 2024: https://doi.org/10.1145/3694715.3695971 and
  https://github.com/bastoica/wasabi
- Y. Qian, W. Fan, L. Tan, Y. Zhang, "Vicious Cycles in Distributed Software Systems", ASE 2023:
  https://www.cs.purdue.edu/homes/lintan/publications/vc-ase23.pdf
- T. Dai, J. He, X. Gu, S. Lu, "Understanding Real-World Timeout Problems in Cloud Server Systems", IC2E 2018:
  https://tingdai.github.io/files/understanding_IC2E18.pdf
- J. He, T. Dai, X. Gu, TFix+, timeout bugs fixed by drill-down analysis: https://arxiv.org/abs/2110.04101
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
