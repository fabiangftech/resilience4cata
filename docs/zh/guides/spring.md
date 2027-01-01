# Spring Boot

在 Spring Boot 4 应用中使用 resilience4cata：带注解的 bean 由生成的代码保护，注册表从 `application.yml` 配置，Actuator 获得一个健康指示器、一个端点和指标。

模块 `resilience4cata-spring`（自 0.4.0 起提供）是一个 Spring Boot 自动配置。它不会在调用路径上添加任何东西：没有代理、切面或拦截器。受保护的 bean *就是*注解处理器生成的那个类，因此一次调用的开销与不使用 Spring 时相同。

**要求：** Spring Boot 4.1 或更新版本（在最旧的受支持版本 4.1.0 以及最新的 4.1 版本上测试）和 Java 21。Spring Boot 3.5 请见 [Spring Boot 3](#spring-boot-3)。

## 本指南包含 :id=pages

- [注解 Bean](spring-beans.md): 注解类、接口、客户端和响应式 Bean。
- [逐个策略](spring-policies.md): 每个策略放在真实的 Bean 上，由配置调整。
- [配置](spring-configuration.md): 设置从哪里来、定制器、监听器和开关。
- [指标与健康检查](spring-observability.md): 指标、健康检查和管理端点。
- [测试与原生镜像](spring-testing.md): 测试受保护的 Bean，以及原生镜像。

## 安装 :id=install

添加该模块，并且与任何使用注解的场景一样，添加注解处理器（[安装](../start/installation.md)）。该模块会带入 `resilience4cata-core` 和 `resilience4cata-config`。

<!-- tabs:start -->

#### **Gradle**

```groovy
dependencies {
    implementation platform('dev.resilience4cata:resilience4cata-bom:1.4.0')
    annotationProcessor platform('dev.resilience4cata:resilience4cata-bom:1.4.0')

    implementation 'dev.resilience4cata:resilience4cata-spring'
    compileOnly 'dev.resilience4cata:resilience4cata-annotations'
    annotationProcessor 'dev.resilience4cata:resilience4cata-processor'

    implementation 'dev.resilience4cata:resilience4cata-micrometer'   // optional: metrics
    testImplementation 'dev.resilience4cata:resilience4cata-testkit'  // optional: ManualClock
}
```

#### **Gradle (Kotlin)**

```kotlin
dependencies {
    val r4cBom = platform("dev.resilience4cata:resilience4cata-bom:1.4.0")
    implementation(r4cBom)
    annotationProcessor(r4cBom)

    implementation("dev.resilience4cata:resilience4cata-spring")
    compileOnly("dev.resilience4cata:resilience4cata-annotations")
    annotationProcessor("dev.resilience4cata:resilience4cata-processor")

    implementation("dev.resilience4cata:resilience4cata-micrometer")   // optional: metrics
    testImplementation("dev.resilience4cata:resilience4cata-testkit")  // optional: ManualClock
}
```

#### **Maven**

```xml
<!-- with resilience4cata-bom imported in <dependencyManagement> -->
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-spring</artifactId>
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
    <version>1.4.0</version>
  </path>
  <!-- annotationProcessorPaths replaces discovery: list the other processors you use too,
       for example Spring Boot's configuration processor if you have @ConfigurationProperties.
       Its version comes from Spring Boot's dependency management (maven-compiler-plugin 3.12+;
       older versions of the plugin need a <version>). -->
  <path>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-configuration-processor</artifactId>
  </path>
</annotationProcessorPaths>
```

<!-- tabs:end -->

指标、健康检查和端点各自需要什么，见[需要添加什么](spring-observability.md#dependencies)。

> 没有注解处理器就不会生成任何东西，因此启动会以 [`R4C-SPR-006`](../errors.md#r4c-spr-006) 失败：一个类或接口带有 resilience4cata 注解但没有生成类的 bean 将在没有保护的情况下运行。该检查读取 bean 类型的类文件（注解的保留策略是 `CLASS`），对于原生镜像，它在构建时的 Spring AOT 处理阶段运行，并以同样的方式让构建失败（自 1.2.0 起）；镜像本身无法读取类文件。`resilience4cata.spring.allow-missing-processor=true` 可以关闭它。

### Spring Boot 3 :id=spring-boot-3

对于 Spring Boot 3.5 应用，用 `resilience4cata-spring-boot3`（从 1.3.0 起）代替 `resilience4cata-spring` 作为依赖；BOM 管理这两者的版本。它是同一个自动配置，由同一份源码针对 Spring Boot 3.5 和 Java 21 编译，因此本指南的全部内容都同样适用：相同的包、属性、bean、错误码和端点。健康指示器使用 Spring Boot 3 的（`spring-boot-actuator`），Spring Boot 3 没有 HTTP 服务分组：请自行创建 `@HttpExchange` 客户端（[HTTP 服务客户端](spring-beans.md#http-service-clients)）。classpath 上只放这两个模块中的一个。

```groovy
implementation 'dev.resilience4cata:resilience4cata-spring-boot3'   // in place of resilience4cata-spring
```

它在最旧的受支持版本 Spring Boot 3.5.0 以及最新的 3.5 版本上测试，使用的就是 Spring Boot 4 模块自己的测试；项目的 CI 还在一个 Spring Boot 3 应用上运行共享的原生镜像场景。

## 每次调用的开销 :id=cost

受保护的 bean 就是生成的子类或包装器，因此通过 Spring 的调用与不经过 Spring 时策略本身的开销相同：调用中不会运行任何切面或代理。

> [!MEASURED]
> AWS `c7g.xlarge`（Graviton3），Spring Boot 4.1.2，resilience4cata 0.13.0 与配置等价的 resilience4j-spring-boot4 2.4.0 切面对比，1 / 4 个线程下每次调用的纳秒数。resilience4cata 在每一行都分配 0 B。来自[框架 bean 与全面对比（2026-11-01）](../benchmarks.md#frameworks)。

| 调用 | resilience4cata | Resilience4j 的切面 |
|---|---:|---:|
| 重试，第一次尝试即成功 | 1.1 / 1.1 | 1346.0 / 1530.9 |
| 熔断器 | 1.5 / 1.4 | 1737.0 / 2142.5 |
| 舱壁 | 20.4 / 280.4 | 1687.7 / 4411.2 |
| 重试、熔断器、限流器和舱壁 | 62.1 / 289.6 | 6104.4 / 8317.4 |

Resilience4j 的切面每次调用还会分配 1.6 到 6.3 KB：它们的切点是动态的，每次调用匹配切点时都会按名称加载一个类。

当受保护的调用访问一个在 2 ms 内响应的下游时，一个完整 HTTP 请求的开销如下：

> [!MEASURED]
> AWS `c7g.xlarge`（Graviton3，仅 ARM），JDK 21，Spring Boot 4.2.0，Resilience4j 2.4.0，调用经过重试、熔断器、超时和舱壁隔离，每秒 2 000 个请求，共两次运行（A / B）。数据来自 [HTTP 负载测试](../benchmarks.md#http-load-test)。

| 服务 | 每个请求的 CPU，运行 A / B |
|---|---:|
| 不带韧性 | 0.274 / 0.315 ms |
| resilience4cata | 0.263 / 0.275 ms |
| Resilience4j 的注解 | 0.438 / 0.374 ms |

resilience4cata 每个请求的 CPU 比 Resilience4j 少 26% 到 40%，与不带韧性的服务相差在两次运行之间的噪声范围内。最可能的原因是 `@TimeLimiter`（该测试没有单独验证）：它只适用于返回 future 的方法，因此阻塞调用必须在单独的 future 上运行。`@Timeout` 则让调用留在原来的线程上。没有测量不带超时的服务。

## 限制 :id=limits

- 带注解的接口会把 bean 类型变成包装器：请注入接口。实现内部对 `this` 的调用不受保护。每个 bean 一个带注解的接口。
- `@Bean` 方法必须自己返回生成的类；带有 `@Bean` 方法的完整 `@Configuration` 类不能加注解（[`R4C-SPR-002`](../errors.md#r4c-spr-002)）。
- 使用带注解的类时，`@Transactional` 这样的基于类的代理在策略之外运行；被重试或对冲的事务方法会使启动失败（[`R4C-SPR-004`](../errors.md#r4c-spr-004)），除非显式允许。该检查读取类文件，因此原生镜像会跳过它：它在 JVM 构建和测试中运行。
- 构造函数对 `this` 调用的方法在策略设置好之前运行（[带注解的类](annotated-classes.md)）。
- 没有按调用的 observation，配置没有热重载。[事件历史](spring-observability.md#events)默认关闭。
- Spring Boot DevTools 的重启可以工作：每次重启都使用新的重启类加载器中的生成类，库之后运行的工作（重试的下一次尝试、异步超时）也使用那个加载器运行。重启会构建一个新的注册表，因此策略从头开始（熔断器关闭、窗口为空）。对注解的修改会在 DevTools 监视的构建再次运行注解处理器之后生效（Gradle 或 Maven 构建会运行它）。
