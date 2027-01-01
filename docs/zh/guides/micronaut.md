# Micronaut

在 Micronaut 5 应用中使用 resilience4cata：带注解的 bean 由生成的代码保护，注册表从 `application.yml` 配置，Micronaut 的 management 模块获得健康指示器、端点和指标。

`resilience4cata-micronaut` 模块（自 0.5.0 起可用）不会在调用路径上增加任何东西：没有 `@Around` 通知，也没有拦截器。受保护的 bean *就是*注解处理器生成的类，因此一次调用的开销与不使用 Micronaut 时相同。

**要求：**Micronaut 5.2 或更高版本（该模块针对 Micronaut core 5.2.0 编译，其测试同时在 core 5.2.0 和 platform 5.2.2 上运行），以及 Micronaut 5 本身所要求的 **Java 25**。该模块是 resilience4cata 的 Java 21 基线的唯一例外：它使用 `--release 25` 编译；其他所有模块仍保持在 Java 21。Micronaut 4 和 Java 21 请见 [Micronaut 4](#micronaut-4)。

## 本指南包含 :id=pages

- [注解 Bean](micronaut-beans.md): 注解类、接口、客户端和响应式 Bean。
- [逐个策略](micronaut-policies.md): 每个策略放在真实的 Bean 上，由配置调整。
- [配置](micronaut-configuration.md): 设置从哪里来、定制器、监听器和开关。
- [指标与健康检查](micronaut-observability.md): 指标、健康检查和管理端点。
- [测试与原生镜像](micronaut-testing.md): 测试受保护的 Bean，以及原生镜像。

## 安装 :id=install

添加该模块，并且与任何使用注解的场景一样，添加注解处理器（[安装](../start/installation.md)）。该模块会引入 `resilience4cata-core` 和 `resilience4cata-config`。编译器选项 `-Ar4c.inject=micronaut` 使注解类生成的子类成为 Micronaut bean（[注解类](micronaut-beans.md#classes)）；如果你只为接口添加注解，则不需要它。

<!-- tabs:start -->

#### **Gradle**

```groovy
plugins {
    id 'io.micronaut.application' version '5.0.2' // adds micronaut-inject-java to the processor path
}

dependencies {
    implementation platform('dev.resilience4cata:resilience4cata-bom:1.4.0')
    annotationProcessor platform('dev.resilience4cata:resilience4cata-bom:1.4.0')

    implementation 'dev.resilience4cata:resilience4cata-micronaut'
    compileOnly 'dev.resilience4cata:resilience4cata-annotations'
    annotationProcessor 'dev.resilience4cata:resilience4cata-processor'

    implementation 'dev.resilience4cata:resilience4cata-micrometer'   // optional: metrics
    implementation 'io.micronaut:micronaut-management'                // optional: health and endpoint
    testImplementation 'dev.resilience4cata:resilience4cata-testkit'  // optional: ManualClock
}

tasks.withType(JavaCompile).configureEach {
    options.compilerArgs.add('-Ar4c.inject=micronaut') // annotated classes become Micronaut beans
}
```

#### **Gradle (Kotlin)**

```kotlin
plugins {
    id("io.micronaut.application") version "5.0.2" // adds micronaut-inject-java to the processor path
}

dependencies {
    val r4cBom = platform("dev.resilience4cata:resilience4cata-bom:1.4.0")
    implementation(r4cBom)
    annotationProcessor(r4cBom)

    implementation("dev.resilience4cata:resilience4cata-micronaut")
    compileOnly("dev.resilience4cata:resilience4cata-annotations")
    annotationProcessor("dev.resilience4cata:resilience4cata-processor")

    implementation("dev.resilience4cata:resilience4cata-micrometer")   // optional: metrics
    implementation("io.micronaut:micronaut-management")                // optional: health and endpoint
    testImplementation("dev.resilience4cata:resilience4cata-testkit")  // optional: ManualClock
}

tasks.withType<JavaCompile>().configureEach {
    options.compilerArgs.add("-Ar4c.inject=micronaut") // annotated classes become Micronaut beans
}
```

#### **Maven**

```xml
<!-- with micronaut-parent as the parent, and resilience4cata-bom imported in <dependencyManagement> -->
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-micronaut</artifactId>
</dependency>
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-annotations</artifactId>
  <scope>provided</scope>
</dependency>

<!-- in the maven-compiler-plugin configuration -->
<annotationProcessorPaths combine.children="append">
  <!-- micronaut-parent already lists micronaut-inject-java: append ours -->
  <path>
    <groupId>dev.resilience4cata</groupId>
    <artifactId>resilience4cata-processor</artifactId>
    <version>1.4.0</version>
  </path>
</annotationProcessorPaths>
<compilerArgs combine.children="append">
  <arg>-Ar4c.inject=micronaut</arg>
</compilerArgs>
```

<!-- tabs:end -->

指标、健康检查和端点各自需要什么，见[需要添加什么](micronaut-observability.md#dependencies)。

不使用 Micronaut 的 Gradle 插件时，请自行把 `io.micronaut:micronaut-inject-java` 连同 Micronaut platform BOM 放到 `annotationProcessor` 上。**两个处理器的顺序无关紧要**：Micronaut 的处理器从不声明（claim）注解，而我们的只声明自己的注解，因此每个处理器都能看到所有内容（该模块的构建会以两种顺序编译相同的源代码并比较输出）。如果你使用 Lombok，它要放在最前面，正如 Micronaut 自己的文档所述（[与 Lombok 一起使用](annotated-classes.md#with-lombok)）。

> 没有注解处理器就不会生成任何内容，因此创建注解类的 bean 会以 [`R4C-MN-007`](../errors.md#r4c-mn-007) 失败，`@ResilientBean` 则以 [`R4C-RT-003`](../errors.md#r4c-rt-003) 失败，而不是在没有保护的情况下运行它们。该检查读取 class 文件（注解的保留策略为 `CLASS`），因此不会在原生镜像中运行。`resilience4cata.micronaut.allow-missing-processor=true` 可以关闭它。

### Micronaut 4 :id=micronaut-4

对于运行在 Java 21 上的 Micronaut 4.10 应用，用 `resilience4cata-micronaut4`（从 1.3.0 起）代替 `resilience4cata-micronaut` 作为依赖；BOM 管理这两者的版本。它是同一个集成，由同一份源码针对 Micronaut 4.10 和 Java 21 编译，因此本指南同样适用：相同的包、属性、bean、错误码、健康指示器和端点。classpath 上只放这两个模块中的一个。

```groovy
implementation 'dev.resilience4cata:resilience4cata-micronaut4'   // in place of resilience4cata-micronaut
```

有两点不同，都源于 Micronaut 4 所缺少的功能：

- Micronaut 4 的编译器不会采用 `@ResilientBean` 设定的 bean 类型，因此需要在它旁边用 `@Bean(typed = ...)` 写出；缺少它时启动会以 [`R4C-MN-001`](../errors.md#r4c-mn-001) 失败，并给出这一提示。

<!-- not-compiled: 仅限 Micronaut 4；resilience4cata-micronaut4 的测试以这种方式编译其 fixture -->
```java
@Singleton
@Bean(typed = Payments.class)        // Micronaut 4: next to @ResilientBean
@ResilientBean(Payments.class)
final class HttpPayments implements Payments { ... }
```

- 当一个带注解的类及其带注解的子类都是 bean 时，不带限定符查找基类会产生歧义（Micronaut 5 会解析为基类生成的子类）。把基类标记为 `@Primary`（其生成的子类也会带上它），或者带限定符注入。

它在最旧的受支持版本 Micronaut platform 4.10.0 以及最新的 4.10 上测试，使用的就是 Micronaut 5 模块自己的测试；项目的 CI 还把一个 Micronaut 4 应用构建成原生镜像，并在其中测试共享场景、`@ResilientBean` 接口、来自 YAML 的配置，以及 `Mono` 和 `Flux` 方法。

## 每次调用的开销 :id=cost

带注解类的 bean 就是它生成的子类，带注解的接口则通过生成的包装器调用：调用中不会运行任何拦截器。

> [!MEASURED]
> AWS `c7g.xlarge`（Graviton3），JDK 25，Micronaut 5.2.2，resilience4cata 0.13.0 与配置等价的 resilience4j-micronaut 2.4.0 拦截器对比，1 / 4 个线程下每次调用的纳秒数。resilience4cata 在每一行都分配 0 B。来自[框架 bean 与全面对比（2026-11-01）](../benchmarks.md#frameworks)。

| 调用 | resilience4cata | resilience4j-micronaut |
|---|---:|---:|
| 重试，第一次尝试即成功 | 1.1 / 1.0 | 104.8 / 100.4 |
| 熔断器 | 1.5 / 1.5 | 304.5 / 1500.7 |
| 舱壁 | 20.7 / 279.9 | 490.2 / 2797.8 |
| 重试、熔断器、限流器和舱壁 | 62.1 / 268.2 | 1117.9 / 3474.8 |

在同一次运行中测得，Micronaut 自己的 `@Retryable` 和 `@CircuitBreaker` 每次调用耗时 1.0 到 1.8 µs，分配 2.3 到 3.6 KB。

## 限制 :id=limits

- Micronaut 在 `io.micronaut.retry.annotation` 中有自己的 `@Retryable`、`@CircuitBreaker` 和 `@Fallback`：请检查导入，IDE 可能会选错。不要在同一个方法上把它们与 resilience4cata 的注解组合使用。
- 注解接口：注入接口；实现内部对 `this` 的调用不受保护；每个 `@ResilientBean` 一个注解接口。
- 注解类需要 `-Ar4c.inject=micronaut` 才能由 Micronaut 创建，或者使用工厂。只有该类自身的 bean 定义会被排除：子类 bean、`@Factory` 方法创建的该类 bean 以及测试的 `@MockBean` 都会保留。`@Factory` 类不能添加注解。
- 不要在配置类（`@ConfigurationProperties`、`@EachProperty`）上使用策略。Micronaut 的处理器每轮编译写出一次配置元数据，而它在下一轮才看到生成的子类，因此会警告 `Error occurred writing configuration metadata`，这会使 `-Werror` 构建失败。把配置放在单独的类中，把策略放在接收该配置的 bean 上：`@EachBean(BackendConfig.class)` 为每个 `@EachProperty` 条目提供一个受保护的 bean。
- 使用注解类时，Micronaut 的 AOP 在策略之外运行；被重试或对冲的事务方法会失败（[`R4C-MN-005`](../errors.md#r4c-mn-005)），除非明确允许。
- 构造函数在 `this` 上调用的方法会在策略设置好之前运行（[注解类](annotated-classes.md)）。
- 端点唯一的写操作是熔断器的（`force-open`、`reset`）；配置不能刷新。[事件历史](micronaut-observability.md#events)默认关闭。Micronaut 4 和 Java 21：见 [Micronaut 4](#micronaut-4)。

**与 `micronaut-retry` 和 resilience4j-micronaut 的比较。** 两者都通过 Micronaut 的 `@Around` AOP 工作：每个被通知的调用在运行时都要经过一条方法拦截器链，并且按方法查找配置。resilience4cata 的策略是生成的代码，Micronaut 只负责实例化它们。[每次调用的开销](#cost)将它们与 resilience4j-micronaut 以及 Micronaut 自己的注解进行了对比。
