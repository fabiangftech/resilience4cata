# 如何测试

一项改动进入 `main` 之前和之后会做哪些检查，每项检查验证什么，以及流水线报告了什么结果。本页的每个数字都来自 GitHub Actions 的运行、SonarCloud 对 `main` 的分析，或在 AWS 上运行的基准测试，没有一个来自开发者的本机。数据截至 2026-12-01。

每项检查都是一条 Gradle 命令，也可以在本地运行。`.github/workflows/` 中的 workflow 文件在开头给出了这条命令。

## 概览 :id=summary

| 检查 | 验证什么 | 何时运行 |
|---|---|---|
| [build](#build) | 每个模块在 JDK 21 和 25 上的测试、javadoc，以及上一个版本的处理器生成的代码在新运行时上运行 | 每个 PR 和合并 |
| [alloc-gate](#alloc-gate) | 每次调用分配的字节数不超出预算（同步的成功和拒绝路径为 0 B/op） | 每个 PR 和合并 |
| [sonar](#sonar) | 覆盖率和静态分析 | 每个 PR 和合并 |
| [consumer](#consumer) | 已发布的构件，像用户那样用 Gradle 和 Maven 安装 | 改动了发布内容的 PR 和合并 |
| [native](#native) | 四个编译成 GraalVM 原生镜像的应用，并在镜像内运行它们的测试 | 涉及运行时的 PR、每次合并、每晚 |
| [stress](#stress) | 在 x86 和 ARM 上用 jcstress 测试无锁策略 | 每次合并、每晚；每周运行更长的版本 |
| [fuzz](#fuzz) | 用新的种子运行带种子的模型测试和模糊测试 | 每晚 |
| [platforms](#platforms) | 在 Windows（以及手动触发时的 macOS）、最新 JDK 和下一个 early-access JDK 上运行完整构建 | 每周 |
| [canary](#canary) | 在项目采用之前，用 Spring Boot、Micronaut 和 Quarkus 的最新发布运行框架模块的检查 | 每周 |
| [mutation](#mutation) | core、注解处理器、config 和 reactor 的测试能否发现 PIT 对其代码所做的改动 | 每周 |
| [soak](#soak) | 对策略施加两小时负载，并对一个 Spring Boot、一个 Micronaut 和一个 Quarkus 应用各施加一小时负载，寻找任何会增长的东西 | 每周 |
| [AWS 基准测试](#aws) | 与 Resilience4j 对比的每次调用时间和内存分配、竞争下的长尾、CPU 受限的服务 | 发布之前，或改动涉及热路径时 |

## 每个 pull request 和合并 :id=per-change

### build :id=build

`./gradlew build -PtestJdk=<21|25>` 用 `-Xlint:all -Werror` 编译每个模块（包括生成的代码），运行测试并生成 javadoc，在 JDK 21 和 JDK 25 上各运行一次。第三个 job `generated code (last release)` 用上一个版本的注解处理器编译示例测试，并在新运行时上运行。这就是[兼容性](reference/compatibility.md)规则：`1.a` 生成的代码可以在 `1.b` 上运行。

流水线只在 job 失败时才上传 JUnit 报告。最近的一份完整报告来自 2026-12-01 `platforms` 的 JDK 28 early-access job（提交 `bd2ee17`），它运行了所有测试任务（`--continue`）。各模块的测试数：

| 模块 | 测试数 | 覆盖内容 |
|---|---:|---|
| `examples` | 2 150 | 通过真实生成的代码进行端到端测试：每种策略、`Mono` 和 `Flux`、文档中的代码片段、针对生成的 publisher 的 Reactive Streams TCK、BlockHound |
| `reactor` | 905 | `Mono` 和 `Flux` 支持、`Pipeline` 操作符、单元素 `Flux` 与 `Mono` 的差分测试 |
| `core` | 484 | 每种策略，包括将每种策略与一个小型参考模型逐个种子对比的模型测试 |
| `processor` | 222 | 代码生成、编译期错误、处理器模糊测试 |
| `spring` | 155 | Spring Boot 集成 |
| `config` | 146 | 属性、环境变量和系统属性，配置模糊测试 |
| `quarkus/it` | 116 | Quarkus 扩展和应用 |
| `micronaut` | 105 | Micronaut 集成 |
| `testkit`、`junit`、`micrometer`、`opentelemetry`、`site`、`stress`、`native/*` | 146 | 测试辅助工具、指标、文档站点、Lincheck，以及在 JVM 上运行的原生应用 |
| **合计** | **4 429** | |

`reactor`、`spring`、`micronaut`、`junit` 和 `opentelemetry` 会针对其框架支持的最旧版本再运行一次测试，因此这次运行共执行了 5 630 次测试。`examples` 中有 132 个测试是 Reactive Streams TCK 声明无法验证的规则，所以被跳过。这些数字早于 [#164](https://github.com/fabiangftech/resilience4cata/pull/164) 和 [#165](https://github.com/fabiangftech/resilience4cata/pull/165)，它们分别新增了 4 个和 41 个测试。

### alloc-gate :id=alloc-gate

`./gradlew :benchmark:allocationCheck` 用 JMH 的 GC profiler 运行 `benchmark/allocation-budgets.properties` 中列出的每个基准测试，分三个 fork（有一个 fork 结果会分化的基准测试用五个），如果某个基准测试每次调用分配的字节数达到或超过预算就失败。共享 runner 上的耗时是噪声，每次调用的字节数却不是，所以只有字节数作为门禁。共有 64 个预算，其中 33 个为 0 B/op：所有同步的成功和拒绝路径。异步路径会分配它们的 future，预算是实测值。门禁如何工作以及为什么用三个 fork：[内存分配门禁](benchmarks.md#allocation-gate)。

### sonar :id=sonar

`./gradlew classes :examples:testCodeCoverageReport sonar -Pcoverage` 测量单元测试和端到端测试的覆盖率，并发送到 [SonarCloud](https://sonarcloud.io/project/overview?id=fabiangftech_resilience4cata)。对 `main` 在 `51bf47a`（2026-12-01）的分析：

| 指标 | 数值 |
|---|---:|
| 覆盖率 | 90.8 % |
| 行覆盖率 | 94.5 % |
| 分支覆盖率 | 84.7 % |
| 漏洞 | 0 |
| 安全热点 | 0 |
| 质量门禁 | 通过 |
| 代码行数 | 21 757 |

### consumer :id=consumer

`consumer/check.sh` 把每个模块发布到本地的暂存目录，检查 BOM 列出的正好是发布的内容。然后用 Gradle（class path 和 module path）和 Maven 构建并运行一个依赖这些构件的小应用，开启 `-Xlint:all -Werror`。构建自身的测试使用项目依赖，因此这是唯一会读取 POM、Gradle 模块元数据和 BOM 的检查。`release.yml` 在上传之前会对发布包运行同一个脚本。

### native :id=native

四个应用的 GraalVM 原生镜像，测试在镜像内运行：

- Quarkus 指南中的应用（`quarkus:it`）；
- 一个 Spring Boot 应用和一个 Micronaut 应用（`native:spring`、`native:micronaut`）：一个带注解的类、一个被包装的接口、YAML 配置、health、指标、端点，以及 `Mono` 和 `Flux` 方法；
- 一个不使用框架的纯 Java 应用（`native:java`），只靠库自带的元数据就能运行。

第五个 job `native (footprint)` 测量库给镜像增加了多少。它把每个镜像与不带 resilience4cata 构建的同一应用交替启动，各 10 次。2026-11-30 夜间运行的结果（中位数）：

| 应用 | 镜像 | 启动时间 | 启动后 RSS | 2 000 个请求后 RSS |
|---|---:|---:|---:|---:|
| Spring Boot，有库减去无库 | +1.9 MB | +16 ms | +9.2 MB | +7.0 MB |
| Micronaut，有库减去无库 | +1.9 MB | +10 ms | +4.7 MB | +2.6 MB |

资源占用是一份报告，不是门禁。测量包含哪些内容：[原生镜像的资源占用](benchmarks.md#native-footprint)。

### 其他检查 :id=other-checks

- **actionlint** 在任一 workflow 文件改动时检查所有 workflow 文件。
- **site** 生成文档，检查每种语言的每个页面都能渲染，且每个生成的链接都指向存在的页面。
- 在 `build` 中，`DocsTest` 检查用户页面中的每个 Java 代码块都来自示例测试中带标记的区域并能编译，以及每种译文都有英文版的页面和标题 id。

## 每次合并后和每晚 :id=nightly

### stress :id=stress

无锁策略有 jcstress 测试：68 个测试在多个线程上同时执行相同的操作，并检查内存模型允许的每一种结果。它们在 x86 和 ARM 上运行。x86 是 TSO，被削弱的内存顺序在上面不会失败；ARM 的重排序更多，而库正是针对它调优的。每次合并到 `main` 后和每晚以 quick 模式运行：

| 运行 | 机器 | 结果数 | 失败 |
|---|---|---:|---:|
| `main` 在 `8a88a39`，2026-12-01 | x64 | 2 406 | 0 |
| | arm64 | 1 092 | 0 |

`stress-default` 每周以 default 模式运行，每种机器分三片：x64 每片约 170 分钟，ARM 每片约 60 分钟。2026-11-28 的运行在 x64 上有 5 994 个结果，在 ARM 上有 2 700 个，没有失败。`stress-mutants` 在改动无锁策略后手动运行，每次削弱 core 中的一处保护，并检查有一组 jcstress 测试能发现它。

`./gradlew :stress:test` 还会运行 Lincheck 模型检查，它是 `build` 的一部分。

### fuzz :id=fuzz

带种子的测试在 `build` 中用固定的种子运行。每晚它们从一个新的种子（运行时间的毫秒数）开始重新运行，用例多得多：

| 测试套件 | 每个种子做什么 | 每晚 | 耗时（2026-11-29） |
|---|---|---|---:|
| models | 让一个策略和一个小型参考模型执行相同的随机操作，每一步后对比两者 | build 种子数的 100 倍 | 10.5 分钟 |
| processor fuzz | 编译随机的带注解源码并检查结果 | 30 000 份源码 | 15.5 分钟 |
| config fuzz | 从随机来源读取随机配置，与模型对比，并故意破坏它们 | 1 000 000 个种子 | 5.0 分钟 |
| flux fuzz | 让 300 个重叠的调用方通过一个随机的 `Flux` 管道，其中的限流器和舱壁可能等待；调用方请求很少并会取消 | 10 000 个种子 | 自 2026-12-02 起 |

失败时会给出它的种子和重放命令。发现 bug 的种子会变成固定的测试，让 build 保留它。

## 每周 :id=weekly

### platforms :id=platforms

在 Windows、最新的 JDK（27）以及下一个 early-access 构建（28-ea）上运行完整构建；手动触发并勾选 *Include macOS* 时也在 macOS 上运行。这些环境中的路径、行尾、环境变量、时钟和线程调度都不同。macOS 不在每周运行中：GitHub 会把定时运行推迟数小时，此时其 macOS runner 经常一直不接这个 job（2026-11-23 和 2026-12-07 都在 15 分钟后被取消）。维护者在 Apple silicon 的 macOS 上构建，与 `macos-15` runner 相同，并在每次发布前手动运行一次。JDK 28-ea 的 job 会显示结果，但不会让 workflow 失败。它的失败来自尚不支持它的测试工具（BlockHound、Spring 的 CGLIB 代理、Quarkus 的 dev mode），而库自己的测试都通过。

### canary :id=canary

用每条框架版本线的最新发布运行 `spring`、`spring-boot3`、`micronaut`、`micronaut4` 和 `quarkus/it` 的检查：Spring Boot 4 和 3.5、Micronaut 5 和 4.10 平台，以及 Quarkus。项目通过 Dependabot 只采用发布满两周的版本，而 Spring Boot 3.5 和 Micronaut 4.10 版本线是手动升级的，因此这次运行能在项目升级之前发现会破坏某个模块的发布。版本取自 Maven Central，只在本次运行中替换固定的版本：在本地，`./gradlew :micronaut:check -Pr4c.canary.micronautPlatform=<version>` 做的是同样的事。失败时会开一个 issue，或在已打开的 issue 上评论；所有发布都通过的运行会关闭它。最新版本线若有更新的 milestone 或 release candidate，也会运行并显示结果，但不会让 workflow 失败，也不会开 issue：预发布版本可能因为自身原因出错。每个 `check` 中针对最低支持版本的测试套件保持其固定版本。

### mutation :id=mutation

PIT 每次对 core 编译后的代码做一处小改动（反转一个条件、替换一个返回值、删除一次调用），并针对每处改动运行 core 的测试。没有被任何测试发现的改动都会列在 job 摘要中。2026-11-29 的每周运行耗时 10 分钟：

| 指标 | 数值 |
|---|---:|
| 变异体 | 2 053 |
| 被测试发现 | 1 664（81.1 %） |
| 未被发现 | 297 |
| 没有任何测试触及 | 92 |
| 在测试触及的变异体中被发现的比例（test strength） | 84.9 % |
| 被变异类的行覆盖率 | 92 %（4 038 行中的 3 719 行） |
| 运行的测试数 | 12 017 |

第二个 job 对注解处理器做同样的事，使用它的测试，但不包括 fuzz、Eclipse 编译器和 Lombok 的测试：它们编译的代码太多，无法对每处改动都运行一次（`-Pmutation.module=processor`）。另外两个 job 对 `config`（不含其升级测试，它需要 Maven Central 上的最新版本）和 `reactor` 做同样的事。reactor 中只在线程竞争时才运行的代码由 jcstress 检查，PIT 看不到它。

这是一份报告，不是门禁。按照项目规则，新的竞态测试还会针对其所保护代码的变异体手动检查。

### soak :id=soak

`./gradlew :examples:soakTest` 在真实时钟上运行所有策略两个小时，在 JDK 21 和 25 上各一次：同步、异步、`Mono`、`Flux` 和一个 `Pipeline`。后端会正常应答、失败、迟到应答或永不应答，每四秒中有一秒是失败风暴，部分调用方会取消。运行期间约采样 60 次：完整 GC 后的堆、库的线程、定时任务、meter 和 registry 实例。它检查什么：[浸泡测试](benchmarks.md#soak-test)。2026-11-29 的运行：

| | JDK 21 | JDK 25 |
|---|---:|---:|
| 调用次数 | 44 030 992 | 44 012 184 |
| 事件数 | 55 419 386 | 55 021 950 |
| GC 后的堆，开始 → 结束 | 9.6 → 9.6 MB | 9.9 → 10.0 MB |
| 通过的检查 | 全部 | 全部 |

检查包括：每个异步调用都已结束；没有遗留的定时任务、舱壁槽位或自适应限流许可；超时 watchdog 忘记了每个已死亡的线程；没有出现新的库线程或新的 registry 实例；每个 meter 和每个 OpenTelemetry 序列都属于某个 registry 实例；Reactor 没有丢弃任何错误。

同一个任务还在 HTTP 负载下把一个 Spring Boot、一个 Micronaut 和一个 Quarkus 应用各运行一小时（`:spring:soakTest`、`:micronaut:soakTest`、`:quarkus:it:soakTest`）。它寻找框架带来的东西：带策略的请求作用域 bean、框架的指标注册表、被带入重试的上下文，以及每秒读取一次的端点。它检查什么，以及第一次运行：[在框架应用中](benchmarks.md#soak-frameworks)。

## 在 AWS 上测量 :id=aws

每次调用的耗时在 AWS 上用 JMH 测量，而不是在共享的 CI runner 上，因为那里的耗时是噪声。`infra/bench.sh` 在临时的 `c7g.xlarge` 机器（4 个固定频率的 Graviton3 核心）上运行每个基准测试，并在同一台机器上对比两个版本。一次完整运行约 20 分钟，结束后销毁所有资源。工作原理：[在 AWS 上并行运行](benchmarks.md#parallel-runs-on-aws-infra)。HTTP 服务实际看到的开销由 `infra/loadtest.sh` 单独测量：用 k6 对 14 个服务施加负载，每个服务运行在自己的机器上（[HTTP 负载测试](benchmarks.md#http-load-test)）。

> [!MEASURED]
> AWS `c7g.xlarge`（Graviton3），JDK 21，与配置等价的 Resilience4j 2.4.0 对比，四个线程下每次调用的耗时。来自[真实失败率下的熔断器（2026-11-02）](benchmarks.md#failure-rates)和[竞争下的百分位数（2026-11-12）](benchmarks.md#percentiles)。

| 场景，四个线程 | resilience4cata | Resilience4j 2.4.0 |
|---|---:|---:|
| 熔断器，每次调用都成功 | 1.9 ns | 807.8 ns |
| 熔断器，每 1 000 次调用失败一次 | 11.2 ns | 1 024.8 ns |
| 限流器，许可充足，p99.9 | 110 µs | 910 µs |
| 舱壁，槽位空闲，p99.9 | 555 ns | 1.8 µs |

[CPU 限制下的服务](benchmarks.md#cpu-limit)在 1.0.0-RC4 上运行 Spring Boot、Micronaut 和 Quarkus 服务，以每秒 1 500 个订单的负载持续 10 分钟，其中后端宕机一分钟、变慢一分钟。它们分别在不限制、限制为 1 核和 0.5 核的条件下运行。所有运行中都没有超时提前触发，各策略都守住了自己的限制。每个结果及其设置：[性能](performance.md)和[基准测试详解](benchmarks.md)。

## 流水线记录 :id=record

2026-11-01 至 2026-12-01 的运行，数据来自 GitHub Actions API。被取消的运行是被更新的运行取代了，并没有失败。耗时是成功运行的中位数；在 Gradle 构建缓存中找到任务的运行耗时更短。

| Workflow | 运行次数 | 成功 | 失败 | 取消 | 耗时中位数 |
|---|---:|---:|---:|---:|---:|
| build | 271 | 254 | 5 | 11 | 7.5 分钟 |
| alloc-gate | 271 | 259 | 2 | 9 | 5.7 分钟 |
| sonar | 272 | 258 | 4 | 9 | 4.4 分钟 |
| native | 245 | 227 | 9 | 8 | 3.9 分钟 |
| stress | 158 | 88 | 1 | 68 | 61 分钟 |
| consumer | 95 | 92 | 2 | 1 | 1.4 分钟 |
| site | 76 | 75 | 1 | 0 | 1.1 分钟 |
| actionlint | 56 | 56 | 0 | 0 | 0.2 分钟 |
| fuzz | 21 | 18 | 3 | 0 | 13.5 分钟 |
| platforms | 14 | 6 | 8 | 0 | 20 分钟 |
| release | 9 | 9 | 0 | 0 | 21.4 分钟 |
| mutation | 6 | 6 | 0 | 0 | 6.5 分钟 |
| soak | 6 | 6 | 0 | 0 | 121 分钟 |
| stress-default | 5 | 4 | 0 | 1 | 171 分钟 |
| stress-mutants | 4 | 3 | 1 | 0 | 36 分钟 |

- **stress** 每当有更新的推送到 `main` 重新启动它时就会被取消，这是它 68 次取消中的大部分。
- **platforms**：在 8 次失败的运行中，JDK 28 early-access 的 job 都失败了，原因见[上文](#platforms)。自 2026-12-01 起，这个 job 不再让 workflow 失败。其中 macOS 失败了 5 次，Windows 失败了 3 次。macOS 最近一次失败（2026-11-30）是一个测试的超时把等待舱壁槽位的时间也算了进去，[#162](https://github.com/fabiangftech/resilience4cata/pull/162) 修复了它。
- **fuzz**：3 次失败都是 Gradle 在运行任何测试之前无法下载一个只有原生测试项目使用的插件。自 [#162](https://github.com/fabiangftech/resilience4cata/pull/162) 起，这个 workflow 不再依赖它。
- **native**：9 次失败中有 6 次出现在资源占用报告的 job 中。

所有运行都公开在仓库的 [Actions](https://github.com/fabiangftech/resilience4cata/actions) 标签页中。
