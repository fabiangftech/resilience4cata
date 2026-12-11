# Quarkus: 注解 Bean

Quarkus 用生成的代码保护哪些 Bean，以及如何保护：注解类、注解接口与客户端，以及响应式 Bean。

## 带注解的类 :id=classes

给 bean 类本身加注解：

<!-- snippet: quarkus-class -->
```java
@ApplicationScoped
public class OrderService {

    @Inject
    OrderRepository orders;

    @Retry(maxAttempts = 3, delay = "100ms")
    @CircuitBreaker(name = "orders")
    public Order find(String id) {
        return orders.load(id);
    }

    public Order findAgain(String id) {
        return find(id); // a call on this: still retried
    }
}
```

注解处理器生成 `OrderService$Resilient extends OrderService`。扩展会否决（veto）`OrderService`，并让 `OrderService$Resilient` 取而代之成为 bean，带有该类的作用域、限定符和构造型（stereotype）。因此：

- `@Inject OrderService` 得到的是生成的类（与任何 `@ApplicationScoped` bean 一样位于 ArC 的客户端代理之后）；限定符、`@Named`、`@Alternative`/`@Priority` 和 `@Startup` 继续有效；
- 对 `this` 的调用（`findAgain` 调用 `find`）会经过策略，这与 SmallRye Fault Tolerance 之类的 CDI 拦截器不同；
- 字段注入、初始化方法、`@PostConstruct` 和观察者方法会被继承；构造函数注入同样可以工作：生成的构造函数接收 `ResilienceRegistry`，后面是原来的参数，并保留它们的注解（[带注解的类](annotated-classes.md#constructor-injection)）。

**normal-scoped 的类需要一个无参构造函数。** `@ApplicationScoped`、`@RequestScoped` 和 `@SessionScoped` bean 通过客户端代理访问，而客户端代理需要一个非 private 的无参构造函数。Quarkus 会给没有这种构造函数的类添加一个，但不会给这种类生成的子类添加，因此构建会以 [`R4C-QK-005`](../errors.md#r4c-qk-005) 失败。请像上面那样使用字段注入，添加一个包级私有的无参构造函数（只有代理使用它），或者把 bean 改为 `@Singleton`。

带有 `@Produces` 方法或字段的类无法被替换（producer 不会被继承）：[`R4C-QK-004`](../errors.md#r4c-qk-004)。

**类之上的拦截器。** CDI 拦截器（`@Transactional`、`@Logged`……）由生成类的一个 ArC 子类应用，因此它们在策略之外运行。对于事务来说，这意味着所有尝试共用一个事务，并且在一次失败的尝试将其标记为 rollback-only 之后，后续成功的尝试无法提交。因此，一个同时被重试或对冲且带 `@Transactional`（其类型会加入或开启事务）的方法会以 [`R4C-QK-002`](../errors.md#r4c-qk-002) **使构建失败**。请改为在接口上声明策略（每次尝试一个事务，见下文），把 `@Transactional` 移到该方法调用的另一个 bean 上，或者如果你想要的就是一个共享的事务，设置 `quarkus.resilience4cata.allow-retry-inside-transaction=true`。

## 带注解的接口 :id=interfaces

<!-- snippet: quarkus-interface -->
```java
@Retry(maxAttempts = 3)
@Timeout("2s")
public interface PaymentsGateway {

    String charge(String order, long cents);
}
```

<!-- snippet: quarkus-interface-bean -->
```java
@ApplicationScoped
public class CardPayments implements PaymentsGateway {

    @Override
    public String charge(String order, long cents) {
        return "receipt-" + order; // a call to the payment provider in a real application
    }
}
```

对于每个实现了带注解接口的 bean，扩展会注册一个具有该接口类型和该 bean 限定符的合成 bean，由 `Resilient.of(PaymentsGateway.class, bean, registry)` 创建。它是一个高优先级的已启用 alternative，因此在注入该接口的任何地方它都会胜出：

<!-- snippet: quarkus-inject-interface -->
```java
@ApplicationScoped
public class Checkout {

    @Inject
    PaymentsGateway payments; // the interface: the wrapper PaymentsGateway$Resilient around CardPayments

    public String pay(String order) {
        return payments.charge(order, 1999);
    }
}
```

- `@Inject CardPayments`（类）仍然得到 bean 本身，没有保护。
- `@ApplicationScoped` bean 的包装器也是 `@ApplicationScoped`，位于它自己的客户端代理之后，因此该接口仍是一个 normal-scoped bean（测试中在接口上使用 `@InjectMock` 可以工作，并会替换包装器，连同策略一起）。request 或 session 作用域 bean 的包装器是一个持有该 bean 客户端代理的 `@Singleton`（这些作用域继续有效）。两者都在启动时创建；`@Dependent` bean 的包装器也是 `@Dependent`。
- bean 的 CDI 拦截器在策略**之内**运行：被重试的 `@Transactional` 方法每次尝试获得一个事务。
- `CardPayments` 内部对 `this` 的调用不受保护（包装器位于对象之外）。
- 实现了两个互不继承的带注解接口的 bean 会以 [`R4C-QK-003`](../errors.md#r4c-qk-003) 使构建失败。producer 方法不会被包装：请自己在其中返回 `Resilient.of(...)`。

## REST 客户端 :id=rest-client

像其他接口一样给 REST 客户端接口加注解：

<!-- snippet: quarkus-rest-client -->
```java
@RegisterRestClient(configKey = "stock")
@Path("/stock")
@Retry(maxAttempts = 3, delay = "50ms")
public interface StockClient {

    @GET
    @Path("/{sku}")
    Integer available(@PathParam("sku") String sku);
}
```

> [!NOTE]
> 在 Quarkus 4 原生镜像中，如果 REST 客户端方法把 `text/plain` 响应读取为基本类型（`int`、`long` 等），无论是否使用 resilience4cata，都会因 `int has no String constructor` 而失败。请返回包装类型（`Integer`）或 `String`：两者在 JVM 和原生镜像中都可以正常工作。

REST 客户端 bean 带有 `@RestClient` 限定符。扩展会在它外面添加一个 `@Default` bean，因此不带限定符注入该接口得到的是受保护的客户端，而 `@RestClient` 仍然得到原始的客户端：

<!-- snippet: quarkus-inject-rest-client -->
```java
@ApplicationScoped
public class StockReport {

    @Inject
    StockClient stock; // no @RestClient: the protected client

    public String line(String sku) {
        return sku + ": " + stock.available(sku);
    }
}
```

## 响应式 bean :id=reactive

返回 Reactor 的 `Mono` 或 `Flux` 的 bean 方法以同样的方式受到保护，前提是类路径上有 `resilience4cata-reactor`（它不属于 `resilience4cata-all`：[安装](../start/installation.md)）。每次订阅都是经过策略的一次调用；对于 `Flux`，重试和降级只在第一个元素之前起作用，`@Timeout` 是没有元素的时间（[Project Reactor](reactor.md)）。不支持 Mutiny 的 `Uni` 和 `Multi`（[R4C-ASY-002](../errors.md#r4c-asy-002)）：请在实现中进行转换（`uni.subscribeAsCompletionStage()`）。

<!-- snippet: quarkus-reactive -->
```java
@ApplicationScoped
public class PriceService {

    @Inject
    PriceBackend backend;

    @Retry(maxAttempts = 3, delay = "10ms")
    @Timeout("2s")
    public Mono<Integer> price(String sku) {
        return backend.price(sku);
    }

    @Retry(maxAttempts = 3, delay = "10ms")
    @Timeout("2s")                                  // to the first element, and between two
    @Fallback(method = "noTicks")
    public Flux<Integer> ticks(String sku) {
        return backend.ticks(sku);
    }

    protected Flux<Integer> noTicks(String sku) {
        return Flux.empty();
    }
}
```

Quarkus REST 不会订阅 Reactor 的类型：返回 `Mono` 的端点会把该对象作为实体写出，调用永远不会运行。请在资源中转换为 Mutiny；Mutiny 接受 JDK 的 `Flow.Publisher`，由 Reactor 的 `JdkFlowAdapter` 提供：

<!-- snippet: quarkus-reactive-endpoint -->
```java
@GET
@Path("/quotes/{sku}")
@Produces(MediaType.TEXT_PLAIN)
public Uni<String> quote(@PathParam("sku") String sku) {
    return Uni.createFrom().publisher(JdkFlowAdapter.publisherToFlowPublisher(quotes.quote(sku)));
}

@GET
@Path("/ticks/{sku}")
@Produces(MediaType.SERVER_SENT_EVENTS)
public Multi<String> ticks(@PathParam("sku") String sku) {
    return Multi.createFrom().publisher(JdkFlowAdapter.publisherToFlowPublisher(quotes.ticks(sku)));
}
```

- **`Uni` 的失败**与其他失败一样经过你的 `@ServerExceptionMapper`（例如把 `CallTimeoutException` 映射为 504）。server-sent events 流在第一个元素之前就已发送了它的头部，因此失败（即使发生在第一个事件之前）会通过关闭连接来结束该流。
- **断开连接的客户端**会经由每个策略取消调用，在流的第一个事件之前也一样：委托的 `Mono` 或 `Flux` 被取消，舱壁隔离释放它的槽位。

带注解类中被重试或对冲的 `Mono` 或 `Flux` 方法外面的 `jakarta.transaction.Transactional` 会使构建失败，与其他方法相同（[R4C-QK-002](../errors.md#r4c-qk-002)）。
