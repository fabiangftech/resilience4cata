# Quarkus

在 Quarkus 应用中使用 resilience4cata：带注解的 bean 由生成的代码保护，注册表从 `application.properties` 配置，SmallRye Health 和 Micrometer 能够看到它。

扩展 `resilience4cata-quarkus`（自 0.5.0 起提供）是一个常规的 Quarkus 扩展，包含一个 runtime 模块和一个 deployment 模块。它不会在调用路径上添加任何东西：没有 CDI 拦截器。它的构建步骤让注解处理器生成的类成为你的应用得到的 bean，因此一次调用的开销与不使用 Quarkus 时相同，当 bean 是 normal-scoped 时再加上 ArC 的客户端代理。

**要求：** Quarkus 3.40 或更新版本，包括 Quarkus 4（该扩展针对当前 LTS 线 3.40.1 编译，测试在 3.40.1 和 Quarkus 4.0 上运行）和 Java 21。

## 本指南包含 :id=pages

- [注解 Bean](quarkus-beans.md): 注解类、接口、客户端和响应式 Bean。
- [逐个策略](quarkus-policies.md): 每个策略放在真实的 Bean 上，由配置调整。
- [配置](quarkus-configuration.md): 设置从哪里来、定制器、监听器和开关。
- [指标与健康检查](quarkus-observability.md): 指标、健康检查和 Dev UI。
- [测试与原生镜像](quarkus-testing.md): 测试受保护的 Bean，以及原生镜像。

## 安装 :id=install

添加该扩展，并且与任何使用注解的场景一样，添加注解处理器（[安装](../start/installation.md)）。该扩展会带入 `resilience4cata-core` 和 `resilience4cata-config`；Quarkus 会自行找到它的 deployment 模块。

<!-- tabs:start -->

#### **Gradle**

```groovy
dependencies {
    implementation enforcedPlatform("io.quarkus.platform:quarkus-bom:${quarkusPlatformVersion}")
    implementation platform('dev.resilience4cata:resilience4cata-bom:1.3.0')
    annotationProcessor platform('dev.resilience4cata:resilience4cata-bom:1.3.0')

    implementation 'dev.resilience4cata:resilience4cata-quarkus'
    compileOnly 'dev.resilience4cata:resilience4cata-annotations'
    annotationProcessor 'dev.resilience4cata:resilience4cata-processor'

    implementation 'dev.resilience4cata:resilience4cata-micrometer'   // optional: metrics, with quarkus-micrometer
    testImplementation 'dev.resilience4cata:resilience4cata-testkit'  // optional: ManualClock
}
```

#### **Gradle (Kotlin)**

```kotlin
dependencies {
    implementation(enforcedPlatform("io.quarkus.platform:quarkus-bom:${quarkusPlatformVersion}"))
    val r4cBom = platform("dev.resilience4cata:resilience4cata-bom:1.3.0")
    implementation(r4cBom)
    annotationProcessor(r4cBom)

    implementation("dev.resilience4cata:resilience4cata-quarkus")
    compileOnly("dev.resilience4cata:resilience4cata-annotations")
    annotationProcessor("dev.resilience4cata:resilience4cata-processor")

    implementation("dev.resilience4cata:resilience4cata-micrometer")   // optional: metrics, with quarkus-micrometer
    testImplementation("dev.resilience4cata:resilience4cata-testkit")  // optional: ManualClock
}
```

#### **Maven**

```xml
<!-- with resilience4cata-bom imported in <dependencyManagement>, next to the Quarkus BOM -->
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-quarkus</artifactId>
</dependency>
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-annotations</artifactId>
  <scope>provided</scope>
</dependency>

<!-- in the maven-compiler-plugin configuration -->
<annotationProcessorPaths>
  <path>
    <groupId>dev.resilience4cata</groupId>
    <artifactId>resilience4cata-processor</artifactId>
    <version>1.3.0</version>
  </path>
  <!-- annotationProcessorPaths replaces discovery: list the other processors you use too -->
</annotationProcessorPaths>
```

<!-- tabs:end -->

指标、健康检查和端点各自需要什么，见[需要添加什么](quarkus-observability.md#dependencies)。

> 没有注解处理器就不会生成任何东西，因此对于每一个类或接口带有 resilience4cata 注解但没有生成类的 bean，构建都会以 [`R4C-QK-008`](../errors.md#r4c-qk-008) 失败，而不是让它在没有保护的情况下运行。`quarkus.resilience4cata.allow-missing-processor=true` 可以关闭它。开启扩展的调试日志（`quarkus.log.category."dev.resilience4cata".level=DEBUG`）后，构建会列出它装配的每个 bean。

生成的类与 bean 一样在应用的索引中查找：包含带注解类的库 jar 需要一个 Jandex 索引（或 `quarkus.index-dependency`），与它的 bean 一样。

## SmallRye Fault Tolerance 与 resilience4cata :id=smallrye

Quarkus 自带容错方案 [SmallRye Fault Tolerance](https://quarkus.io/guides/smallrye-fault-tolerance)（`quarkus-smallrye-fault-tolerance`，MicroProfile Fault Tolerance）。两者可以在同一个应用中工作，但不能用于同一个方法。

当你想要内置的标准选项时，**选择 SmallRye Fault Tolerance**：MicroProfile 可移植性、`@Asynchronous` 和 Mutiny 返回类型、可以在运行时修改的配置，以及无需向构建中添加任何东西。

当你希望同一份代码在 CDI 之外也能工作（纯 Java、无容器的测试、Spring Boot），希望注解和配置在编译时和启动时以带代码的错误进行检查，需要命名配置、组合注解、按实例覆盖、分类器和对冲请求、在带注解的类中保护对 `this` 的调用，或者看重它的[开销](../performance.md)时，**选择 resilience4cata**。

**机制。** SmallRye Fault Tolerance 是一个 CDI 拦截器；resilience4cata 是由扩展变成 bean 的生成代码。两者都不保护非 CDI 创建的 `new CardPayments()`。

**导入。** 两个库都把它们的注解命名为 `@Retry`、`@CircuitBreaker`、`@Timeout`、`@Bulkhead` 和 `@Fallback`，而 IDE 会导入第一个匹配项。同时带有两者注解的方法（或类）在安装了 SmallRye Fault Tolerance 时会以 [`R4C-QK-001`](../errors.md#r4c-qk-001) 使构建失败（否则为警告）。每个模块最好只用一个库，或者使用 `@ExternalCall` 这样的[组合注解](bundles.md)，让这些简单名称根本不出现。

**对应关系。** 默认值也不同：请查看[配置参考](../reference/configuration.md)。

| SmallRye / MicroProfile Fault Tolerance | resilience4cata |
|---|---|
| `@Retry(maxRetries = 3)`（第一次调用之后的重试次数） | `@Retry(maxAttempts = 4)`（尝试次数，包括第一次） |
| `@Retry(delay = 200, delayUnit = ChronoUnit.MILLIS)` | `@Retry(delay = "200ms", backoff = Backoff.FIXED)`（默认退避是指数的） |
| `@Retry(jitter = 200)`（± 一个时长） | `@Retry(jitter = Jitter.FULL)`（`NONE`、`FULL` 或 `EQUAL`，每个延迟的一部分） |
| `@Retry(maxDuration = 180000)` | `@Retry(maxDuration = "3m")` |
| `@Retry(retryOn = …, abortOn = …)` | `@Retry(retryOn = …, abortOn = …)` |
| `@ExponentialBackoff` | `@Retry(backoff = Backoff.EXPONENTIAL, multiplier = 2, maxDelay = "10s")` |
| `@CircuitBreaker(requestVolumeThreshold = 20, failureRatio = 0.5)` | `@CircuitBreaker(windowSize = 20, minimumCalls = 20, failureRateThreshold = 50)`（百分比） |
| `@CircuitBreaker(delay = 5000)` | `@CircuitBreaker(waitInOpen = "5s")` |
| `@CircuitBreaker(successThreshold = 1)` | `@CircuitBreaker(halfOpenCalls = 1)` |
| `@CircuitBreaker(failOn = …, skipOn = …)` | `@CircuitBreaker(recordOn = …, ignoreOn = …)` |
| `@Timeout(value = 2, unit = ChronoUnit.SECONDS)` | `@Timeout("2s")` |
| `@Bulkhead(10)` | `@Bulkhead(maxConcurrent = 10)` |
| 与 `@Asynchronous` 一起使用的 `@Bulkhead(value = 10, waitingTaskQueue = 10)` | `@Bulkhead(maxConcurrent = 10, maxWait = "…")`（等待一段时间，同步或异步） |
| `@RateLimit(value = 100, window = 1, windowUnit = ChronoUnit.SECONDS)` | `@RateLimiter(permits = 100, period = "1s")` |
| `@Fallback(fallbackMethod = "cached")` | `@Fallback(method = "cached")` |
| `@Fallback(MyHandler.class)` | `@Fallback(MyHandler.class)`（一个 `FallbackHandler`） |
| 与 `CompletionStage` 一起使用的 `@Asynchronous` | 返回类型为 `CompletionStage`/`CompletableFuture` 就足够了 |
| `quarkus.fault-tolerance."<id>".retry.max-retries=5` | `resilience4cata.instances.<id>.retry.maxAttempts=6` |
| `quarkus.fault-tolerance.global.retry.max-retries=5` | `resilience4cata.defaults.retry.maxAttempts=6` |

SmallRye 允许在运行时修改值，这一点没有对应物：resilience4cata 在设计上只解析一次配置。

## 每次调用的开销 :id=cost

bean 就是生成的子类，或带注解接口的生成包装器：调用中不会运行任何 CDI 拦截器。

> [!MEASURED]
> AWS `c7g.xlarge`（Graviton3），Quarkus 3.40.1，resilience4cata 0.13.0 与配置等价的最快对手对比，1 / 4 个线程下每次调用的纳秒数。除同步超时外，每一行的最快对手都是在 bean 中手动调用、不经过任何拦截器的 Resilience4j 2.4.0 装饰器；同步超时的最快对手是 SmallRye Fault Tolerance（Resilience4j 没有同步超时）。resilience4cata 在每一行都分配 0 B。来自[框架 bean 与全面对比（2026-11-01）](../benchmarks.md#frameworks)。

| 调用 | resilience4cata | 最快对手 |
|---|---:|---:|
| 重试，第一次尝试即成功 | 1.1 / 1.1 | 22.9 / 51.5 |
| 熔断器 | 1.5 / 1.5 | 101.6 / 897.6 |
| 舱壁 | 20.4 / 270.2 | 20.3 / 460.8 |
| 超时，同步调用 | 24.2 / 23.2 | 1510.2 / 2246.9 |
| 重试、熔断器、限流器和舱壁 | 62.0 / 329.3 | 217.2 / 1067.9 |

SmallRye Fault Tolerance 的拦截器每次调用耗时 0.3 到 1.9 µs，分配 0.6 到 2.2 KB。单线程下两者的舱壁持平：都用两次原子操作获取槽位。

## 限制 :id=limits

- dev 模式：实时重载是否会重新运行注解处理器尚未检查。如果对注解的修改似乎被忽略了，请重启 dev 模式。
- normal-scoped 的带注解类需要一个无参构造函数（或使用字段注入）；带注解的类不能声明 producer。
- 接口包装器：实现内部对 `this` 的调用不受保护；每个 bean 一个带注解的接口；producer 方法不会被包装。
- 使用带注解的类时，`@Transactional` 这样的 CDI 拦截器在策略之外运行；被重试或对冲的事务方法会使构建失败（[`R4C-QK-002`](../errors.md#r4c-qk-002)），除非显式允许。
- 没有 HTTP 端点（只有 dev 模式下的 [Dev UI 卡片](quarkus-observability.md#dev-ui)），配置没有热重载，没有按调用的指标。
