# resilience4cata 1.4.0 发布

resilience4cata 1.4.0 已经发布到 Maven Central。[12 月 10 日的预告](coming-in-1-4.md)介绍了它的七项功能。这篇文章说明如何升级、Micronaut 和 Quarkus 中有哪些行为会自动改变，以及此后三周新增了什么。

*2027 年 1 月 1 日 · 作者 [fabiangftech](https://github.com/fabiangftech)，resilience4cata 的作者*

## 升级 :id=upgrading

修改版本号：

<!-- not-compiled: build configuration -->
```groovy
dependencies {
    implementation 'dev.resilience4cata:resilience4cata-all:1.4.0'
    annotationProcessor 'dev.resilience4cata:resilience4cata-processor:1.4.0'
}
```

使用 BOM 时，改为 `resilience4cata-bom:1.4.0`（[安装](../start/installation.md)）。1.3.0 的 API、生成的代码和配置都保持不变，任何 1.x 处理器生成的代码都能继续在 1.4.0 上运行。构建中有一处变化：处理器现在依赖 `resilience4cata-core`，用于时间预算的计算。Gradle 和 Maven 会自动把它放到处理器路径上，应用的类路径不变。

## 无需开启就会改变的：Micronaut 和 Quarkus 中的上下文 :id=what-changes-without-asking-context-in-micronaut-and-quarkus

1.4.0 的每项新功能默认都是关闭的，只有一个例外：两个框架中的上下文传播。异步重试、hedge 或等待会在另一个线程上开始工作，而在此之前，调用方的追踪和 MDC 都会留在原线程上。

- **Micronaut** 会把它的 `PropagatedContext` 带入这些工作，就像 Micronaut 自己的执行器那样：尝试能看到调用方的追踪、MDC 和请求。`resilience4cata.micronaut.context-propagation.enabled=false` 保持之前的行为。使用 `micronaut.propagation=scoped-value` 时不生效。
- **Quarkus** 在有 `quarkus-opentelemetry` 和 `resilience4cata-opentelemetry` 时会带上当前的 span，并且 Quarkus 会把 trace 和 span 的 id 放进尝试的 MDC。在此之前，这些尝试会开始新的追踪。`quarkus.resilience4cata.context-propagation.enabled=false`（构建时）保持之前的行为。
- **Spring Boot** 只在你开启时才这样做，即 `resilience4cata.spring.context-propagation.enabled=true`。它会注册一个 `MicrometerContextPropagator`，捕获 Micrometer 上下文传播库知道的每个值。这个快照在每次异步调用时都会构建，即使调用立即成功也一样，所以默认关闭。

Micronaut 和 OpenTelemetry 的传播器只需几纳秒，且不分配内存，所以默认开启。Micrometer 的传播器每次都要构建快照：

| 传播器 | 第一次尝试就成功的异步重试，1 个线程 |
|---|---:|
| 无 | 13.1 ns，24 B |
| Micronaut `PropagatedContext` | 19.0 ns，24 B |
| `OpenTelemetryContextPropagator` | 22.2 ns，24 B |
| `MicrometerContextPropagator` | 82.9 ns，232 B |

> [!MEASURED]
> AWS `c7g.xlarge`（Graviton3），JDK 21，每次调用的纳秒数和字节数。来自[各集成的上下文传播器](../benchmarks.md#context-defaults)。

不使用框架时，`resilience4cata-opentelemetry` 中的 `OpenTelemetryContextPropagator` 能为任何使用 OpenTelemetry 的应用做同样的事，无论它使用哪种上下文存储，包括 Java agent 的（[OpenTelemetry](../guides/opentelemetry.md#context)）。参见[异步方法](../guides/async.md#context-frameworks)。

## 预告之后新增的内容 :id=since-the-preview

- **编译错误会链接到修复方法。** 处理器报告的每个错误末尾都带有指向[错误参考](../errors.md)中对应一节的链接，那里有一个错误示例以及修复方法：

  <!-- not-compiled: compiler output -->
  ```text
  error: [R4C-FB-002] @Fallback(method = "findFallbak") on find: no method named findFallbak in UserClient. Did you mean findFallback? … See https://resilience4cata.dev/en/errors?id=r4c-fb-002
  ```

  错误码不变。请按错误码匹配，而不是按文本。
- **组合策略指南。** [组合策略](../guides/combining.md)一步步构建一个方法，从一个重试开始，直到重试、超时、断路器和回退，说明每一层解决什么问题，最后列出需要避免的错误。现在每个策略页面都有同样由简到全的阶梯，Spring Boot、Micronaut 和 Quarkus 的页面也一样。在方法组合了多个策略的示例上方，网站会显示它们的嵌套顺序。
- **支持策略。** [支持](../reference/support.md)说明哪些版本会得到修复（1.x 的最新 minor 版本）、CI 测试什么，以及 2.0.0 发布后 1.x 还会得到多久的安全修复（12 个月）。
- **负载下的框架。** 现在每周都会让一个 Spring Boot、一个 Micronaut 和一个 Quarkus 应用在负载下运行一小时，寻找任何持续增长的东西；每周的 canary 还会在项目采用每个框架的最新版本之前，在其上运行各集成的检查（[如何测试](../verification.md#soak)）。

## 数据 :id=the-numbers

在相同的机器上与 Resilience4j 2.4.0 对比，1.4.0 在 152 组可比较的结果中有 147 组更快。输掉的五组是四线程下的限流器，这是从 1.1.0 开始的性能退化，1.4.0 已修复：修复后重新测量，一个空闲许可耗时 184 ns，而 Resilience4j 为 268 ns。

> [!MEASURED]
> AWS `c7g.xlarge`（Graviton3），JDK 21。来自[1.4.0 对比 1.3.0 和 Resilience4j 2.4.0](../benchmarks.md#release-1-4)和[竞争下的限流器](../benchmarks.md#rate-limiter-clock-first)。

## 下一步 :id=next

1.5.0 关注[跨调用的截止时间](../roadmap.md#deadlines)：一个受保护的方法调用另一个方法时，只把剩余的时间交给它，这样重试就不会开始一次无法按时完成的尝试。设计仍未确定；如果你有相关的用例，请发起一个[讨论](https://github.com/fabiangftech/resilience4cata/discussions)。

完整的变更列表见[更新日志](../changelog.md#v1-4-0)。
