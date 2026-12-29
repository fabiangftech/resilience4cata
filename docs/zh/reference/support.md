# 支持

哪些版本会得到修复、resilience4cata 运行在什么环境上，以及寻求帮助时可以期待什么。一个版本从上一个版本保留了哪些内容，见[兼容性](compatibility.md)；如何报告漏洞，见[安全策略](https://github.com/fabiangftech/resilience4cata/blob/main/SECURITY.md)。

## 得到修复的版本 :id=versions

| 版本 | 缺陷修复 | 安全修复 |
|---|---|---|
| 1.x 的最新 minor 版本 | 是，作为该 minor 版本的补丁发布 | 是，作为该 minor 版本的补丁发布 |
| 更早的 1.x minor 版本 | 否：请升级到最新 minor 版本 | 否：请升级到最新 minor 版本 |
| 2.0.0 发布之后的 1.x | 否 | 是，在 1.x 的最新 minor 版本上，持续到 2.0.0 发布后 12 个月 |
| 0.x | 否：请升级到 1.x | 否：请升级到 1.x |

在 1.x 内升级不需要你做任何改动：API、生成的代码、配置键、指标和错误码都保持兼容，CI 会把每次改动与上一个发布版本对比（[如何检查](compatibility.md#how-it-is-checked)）。所以修复只发布到最新 minor 版本。

2.0.0 还没有日期。确定之后，[更新日志](../changelog.md)和本页会写明这 12 个月何时结束。

## Java 与平台 :id=platforms

- **Java 21 或更高版本**，编译和运行都需要。所有模块都用 `--release 21` 构建，只有 `resilience4cata-micronaut` 例外，它和 Micronaut 5 一样需要 Java 25。
- **每次改动都会测试：** Linux 上的 Java 21 和 25，以及纯 Java、Spring Boot 和 Micronaut 应用的 GraalVM 原生镜像。
- **每周测试：** 最新的 Java 版本、下一个版本的抢先体验（early-access）构建，以及 Windows。抢先体验构建上的失败会被报告，但不会仓促修复：该构建仍可能变化。
- **macOS 不做定期测试**，发布前也不测试：本库面向生产环境中的 Linux。手动启动每周运行时可以包含 macOS。
- 只在更新的 Java 版本上出现的缺陷，和其他缺陷一样，会在最新 minor 版本中修复。

## 框架 :id=frameworks

| 集成 | 支持的最早版本 |
|---|---|
| `resilience4cata-spring` | Spring Boot 4.1 |
| `resilience4cata-spring-boot3` | Spring Boot 3.5 |
| `resilience4cata-micronaut` | Micronaut 5.2，运行于 Java 25 |
| `resilience4cata-micronaut4` | Micronaut 4.10，运行于 Java 21 |
| `resilience4cata-quarkus` | Quarkus 3.40，包括 Quarkus 4 |

每个集成都会在其支持的最早版本和所在产品线的最新版本上测试。面向某个框架旧产品线的模块，只要该框架仍在修复这条产品线，就会随每个版本发布；一旦框架停止修复，该模块可能停止发布，并提前一个 minor 版本公告（[框架版本](compatibility.md#framework-versions)）。

## 寻求帮助 :id=help

resilience4cata 只有一位维护者。问题和缺陷会尽力回复，没有固定期限；漏洞会在七天内得到回复。

- **问题和想法：** [GitHub Discussions](https://github.com/fabiangftech/resilience4cata/discussions)。
- **缺陷：** 提一个 [issue](https://github.com/fabiangftech/resilience4cata/issues)，写明 `R4C-…` 错误码（如果有）、相关的注解或配置，以及 Java、resilience4cata 和框架的版本。一个失败的测试，或几行能复现问题的代码，能让修复最快完成。
- **漏洞：** 提交[私密漏洞报告](https://github.com/fabiangftech/resilience4cata/security/advisories/new)，不要提公开 issue（[安全策略](https://github.com/fabiangftech/resilience4cata/blob/main/SECURITY.md)）。

如果你的公司依赖 resilience4cata，可以通过 [GitHub Sponsors](https://github.com/sponsors/fabiangftech) 支付这些工作所需的时间。
