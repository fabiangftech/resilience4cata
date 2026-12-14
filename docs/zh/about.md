# 关于 :id=about

resilience4cata 只需一个注解，就能为普通 Java 方法加上重试（retry）、熔断器（circuit breaker）、限流器（rate limiter）、超时（timeout）、舱壁隔离（bulkhead）、对冲请求（hedge）、自适应限流和降级（fallback），并且所有工作都在编译期完成：注解处理器会写出一位细心的开发者手写的那种代码，因此运行时无需任何发现过程，没有代理，也没有反射。它是一个基于 [Apache License 2.0](https://github.com/fabiangftech/resilience4cata/blob/main/LICENSE) 的开源项目。

## 名字的由来 :id=name

resilience4cata 中的 *cata* 是为了我刚出生的女儿。

## 为什么会有它 :id=why

几乎每个调用其他服务的服务都需要弹性，而在 Java 中，这长期以来意味着要在两种妥协之间做选择。注解是表达"重试这次调用，如果一直失败就停止调用"最易读的方式，但它只能在运行时拦截调用的框架中工作：Spring AOP、AspectJ、CDI 容器。另一种做法是用编程式 API 手动包装每一次调用。

resilience4cata 改为让编译器来读取注解。这样，策略可以在任何 Java 程序中工作，无论是否使用框架，而且生成的代码可以被度量，并在每次成功调用都会经过的路径上保持零内存分配。每个决策背后的理由都记录在[设计决策](design.md)中，与其他库的对比则在[调研文档](research/01-landscape.md)中。

## 如何构建 :id=principles

每一次改动都遵循几条规则：

- **用测量说话，而非空口声称。** 本站的每一个性能数据都来自仓库中的基准测试，并在[基准测试](benchmarks.md)中给出其配置、机器和误差范围。如果某个 pull request 让成功路径产生内存分配，CI 会判定它失败。
- **竞态要靠测试，而不是靠运气。** 并发代码通过测试接缝进行确定性检查，在 ARM 和 x86 上使用 [jcstress](https://github.com/openjdk/jcstress)，并进行模型检查；变异测试确认测试能够发现被破坏的代码行（[如何测试](verification.md)）。
- **兼容性是由测试守护的承诺。** 在 1.x 内，API、生成的代码和配置都保持兼容：旧版处理器生成的代码可以在新版本上运行，并且每个指标名、端点路径、配置键和错误码都列在构建时会比对的契约文件中（[兼容性](reference/compatibility.md)）。
- **错误能自我解释。** 每个错误都有一个稳定的 `R4C-…` 错误码，并有一个页面说明它由什么触发以及如何修复（[错误](errors.md)）。
- **文档是代码的一部分。** 本站的示例会作为测试被编译和运行，并且每个页面都有英文、西班牙文、葡萄牙文和中文版本。

## 现状 :id=status

第一个版本 0.1.0 于 2026 年 10 月 25 日发布，第一个稳定版本 1.0.0 于 2026 年 11 月 21 日发布。[更新日志](changelog.md)列出了此后的每一个版本，[路线图](roadmap.md)则列出接下来的计划。该库可以在纯 Java 21+ 中独立使用，并提供对 Spring Boot、Micronaut 和 Quarkus 的集成，包括 GraalVM 原生镜像。

## 作者 :id=author

我是 Fabián G，resilience4cata 的作者和维护者。你可以在 [LinkedIn](https://www.linkedin.com/in/fabian-gf) 上找到我。

## 参与进来 :id=contact

- **问题和想法：** [GitHub Discussions](https://github.com/fabiangftech/resilience4cata/discussions)。
- **Bug：** 提交一个 [issue](https://github.com/fabiangftech/resilience4cata/issues)，如果有 `R4C-…` 错误码请附上，同时说明涉及的注解或配置，以及 Java 和 resilience4cata 的版本。
- **安全问题：** 请提交[私密漏洞报告](https://github.com/fabiangftech/resilience4cata/security/advisories/new)，而不是公开的 issue。
- **支持范围：** 哪些版本会得到修复、支持哪些 Java 和框架版本，以及可以对维护者有什么期待：[支持](reference/support.md)。
- **代码和文档：** 欢迎提交 pull request；[贡献指南](https://github.com/fabiangftech/resilience4cata/blob/main/CONTRIBUTING.md)说明了如何构建、测试和度量一项改动。

如果 resilience4cata 对你有用，在 [GitHub](https://github.com/fabiangftech/resilience4cata) 上点个 star 可以帮助更多人发现它。
