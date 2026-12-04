# resilience4cata 1.3.0：Spring Boot 3 与 Micronaut 4

到目前为止，Spring Boot 和 Micronaut 的集成都需要各框架的最新版本线。1.3.0 为上一条版本线增加了两个模块：面向 Spring Boot 3.5 的 `resilience4cata-spring-boot3`，以及面向 Java 21 上 Micronaut 4.10 的 `resilience4cata-micronaut4`。

*2026 年 12 月 3 日 · 作者 [fabiangftech](https://github.com/fabiangftech)，resilience4cata 的作者*

## 为什么 :id=why

`resilience4cata-spring` 需要 Spring Boot 4.1，`resilience4cata-micronaut` 需要运行在 Java 25 上的 Micronaut 5.2。很多应用还没有升级到这些版本，而迁移到新的框架版本线本身就是一个项目。没有这两个模块，它们只能在没有集成的情况下使用 resilience4cata：不能从 `application.yml` 读取属性，没有健康指示器，没有端点，bean 也要手动装配。

一位评审者在 1.0 之前要求支持 Spring Boot 3。它没有阻塞 1.0 的发布，因此被放进了 [1.0 之后的工作列表](../plan-1.0.md)，现在由 1.3.0 完成。

## 新模块 :id=the-new-modules

| 模块 | 框架 | Java | 替代 |
|---|---|---|---|
| `resilience4cata-spring-boot3` | Spring Boot 3.5.0 或更新的 3.5 | 21 | `resilience4cata-spring`（Spring Boot 4.1） |
| `resilience4cata-micronaut4` | Micronaut platform 4.10.0 或更新的 4.10 | 21 | `resilience4cata-micronaut`（Micronaut 5.2，Java 25） |

和被替代的模块一样，每个模块都会引入 `core` 和 `config`，BOM 管理全部四个模块。每一对中只用一个，不要同时使用两个：它们包含相同的包。

## 一套源码，而不是分叉 :id=one-source-tree-not-a-fork

这两个模块都没有自己的源码。构建会针对较旧的框架，重新编译 `resilience4cata-spring` 和 `resilience4cata-micronaut` 的源码：

- **Spring Boot 3.5：** Spring Boot 4 把健康贡献者和 Micrometer 的自动配置移到了新模块中。构建会把涉及的少数几个 import 改回 Spring Boot 3 中的位置，其余代码无需改动即可编译。
- **Micronaut 4.10：** 只有一个类不同。在 Micronaut 5 上，集成通过上下文构建器的 bean 过滤器，让生成的子类代替你标注的类成为 bean。Micronaut 4 的构建器没有这个过滤器，因此改由一个永不启用的 bean configuration 把这些定义排除在上下文之外。

这样，一个修复或一个新功能会同时进入两条版本线。属性、bean、指标、健康指示器、端点和错误码都相同，[Spring Boot](../guides/spring.md) 和 [Micronaut](../guides/micronaut.md) 指南可以原样适用。

## 有哪些不同 :id=what-differs

在 **Spring Boot 3** 上，健康指示器使用 Spring Boot 3 的实现（来自 `spring-boot-actuator`），而 Spring 的 HTTP 服务客户端只留在拥有它们的 Spring Boot 4 上。

在 **Micronaut 4** 上，由于框架缺少的功能，有两处不同：

- Micronaut 4 的编译器不会采用 `@ResilientBean` 设置的 bean 类型，所以要在它旁边写上。没有它应用无法启动，[`R4C-MN-001`](../errors.md#r4c-mn-001) 会告诉你要添加什么。

<!-- not-compiled: Micronaut 4 only; resilience4cata-micronaut4's tests compile their fixtures this way -->
```java
@Singleton
@Bean(typed = Payments.class)        // Micronaut 4: next to @ResilientBean
@ResilientBean(Payments.class)
final class HttpPayments implements Payments { ... }
```

- 当一个被标注的类和它被标注的子类都是 bean 时，不带限定符查找基类会产生歧义。Micronaut 5 能解决这个问题，Micronaut 4 则需要在基类上加 `@Primary`，或者使用带限定符的注入。

## 如何测试 :id=how-it-is-tested

每个模块都会运行其来源模块的完整测试套件，运行两次：一次在支持的最旧版本上（Spring Boot 3.5.0、Micronaut platform 4.10.0），一次在其版本线的最新版本上。对这些测试的唯一改动，就是应用自己也会做的改动：Spring Boot 3 上改名的 import，以及 Micronaut 4 上的 `@Bean(typed)` 和 `@Primary`。

两条版本线也会在 CI 中构建为 GraalVM 原生镜像：一个 Spring Boot 3 应用和一个 Micronaut 4 应用，提供与 Spring Boot 4、Micronaut 5、Quarkus 和纯 Java 应用相同的场景。和 Micronaut 5 的镜像一样，Micronaut 4 的镜像还会测试 `@ResilientBean` 接口、来自 YAML 的配置，以及 `Mono` 和 `Flux` 方法。

## 会维护多久 :id=how-long-they-stay

这两个模块跟随各自的框架版本线。只要框架项目仍在为该版本线发布修复，每个 resilience4cata 版本都会发布它们，功能与当前版本线的模块相同。一旦框架停止发布修复，之后的某个次版本可能会停止发布它们，并且会在 changelog 中至少提前一个次版本公布。已经在 Maven Central 上的版本会一直保留。详情见[兼容性页面](../reference/compatibility.md#framework-versions)。

## 试一试 :id=try-it

对于 Spring Boot 3.5，注解和注解处理器的配置与[安装页面](../start/installation.md)相同：

<!-- tabs:start -->

#### **Gradle**

<!-- not-compiled: build configuration -->
```groovy
dependencies {
    implementation platform('dev.resilience4cata:resilience4cata-bom:1.3.0')
    annotationProcessor platform('dev.resilience4cata:resilience4cata-bom:1.3.0')

    implementation 'dev.resilience4cata:resilience4cata-spring-boot3'    // or resilience4cata-micronaut4
    compileOnly 'dev.resilience4cata:resilience4cata-annotations'
    annotationProcessor 'dev.resilience4cata:resilience4cata-processor'
}
```

#### **Gradle (Kotlin)**

<!-- not-compiled: build configuration -->
```kotlin
dependencies {
    val r4cBom = platform("dev.resilience4cata:resilience4cata-bom:1.3.0")
    implementation(r4cBom)
    annotationProcessor(r4cBom)

    implementation("dev.resilience4cata:resilience4cata-spring-boot3")    // or resilience4cata-micronaut4
    compileOnly("dev.resilience4cata:resilience4cata-annotations")
    annotationProcessor("dev.resilience4cata:resilience4cata-processor")
}
```

#### **Maven**

<!-- not-compiled: build configuration -->
```xml
<!-- with resilience4cata-bom 1.3.0 imported in <dependencyManagement> -->
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-spring-boot3</artifactId>   <!-- or resilience4cata-micronaut4 -->
</dependency>
<dependency>
  <groupId>dev.resilience4cata</groupId>
  <artifactId>resilience4cata-annotations</artifactId>
  <scope>provided</scope>
</dependency>
<!-- and resilience4cata-processor 1.3.0 in annotationProcessorPaths -->
```

<!-- tabs:end -->

在 Micronaut 4 上，把 Micronaut 自己的注解处理器和 resilience4cata 的放在一起，并加上编译器选项 `-Ar4c.inject=micronaut`，与[安装页面](../start/installation.md)中 Micronaut 5 的做法相同。

## 1.3.0 中的其他内容 :id=also-in-130

- **Quarkus 4。** `resilience4cata-quarkus` 既能在 Quarkus 4 上运行，也能在 Quarkus 3.40 或更新版本上运行，扩展本身没有改动。它的测试在 Quarkus 4.0 和 3.40.1 上运行。
- **Quarkus 默认 bean 不再使用 `@DefaultBean`。** 应用仍然可以用自己的 bean 替换扩展的 `ResilienceConfig` 和 `ResilienceRegistry`。现在它们在构建期被标记，因为 `@DefaultBean` 在 Quarkus 4 中已被弃用并计划移除。

其余内容见 [changelog](../changelog.md)。和每个 1.x 版本一样，1.3.0 保持 1.2.0 的 API、生成代码和配置不变：由更早的 1.x 注解处理器生成的代码可以继续在它上面运行。

## 接下来 :id=what-comes-next

如果你的应用在 Spring Boot 3 或 Micronaut 4 上，并且指南中有内容与你看到的不一致，请在 GitHub 上提一个 [issue](https://github.com/fabiangftech/resilience4cata/issues) 或发起一个 [discussion](https://github.com/fabiangftech/resilience4cata/discussions)。正是这些反馈，让这两个模块得到与当前版本线模块同样的维护。
