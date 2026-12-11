# Micronaut: 注解 Bean

Micronaut 用生成的代码保护哪些 Bean，以及如何保护：注解类、注解接口与客户端，以及响应式 Bean。

## 注解类 :id=classes

直接为类本身添加注解；这是推荐的风格，因为对 `this` 的调用也会受到保护：

<!-- snippet: micronaut-class -->
```java
@Singleton
public class OrderService {

    private final OrderRepository orders;

    public OrderService(OrderRepository orders) {
        this.orders = orders;
    }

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

处理器生成 `OrderService$Resilient extends OrderService`。使用 `-Ar4c.inject=micronaut` 时，它还会在生成的类上重复该类自身的注解（`@Singleton`、`@Named` 等限定符、`@Requires`、`@Primary`、`@Order` 等）。随后 Micronaut 的处理器为生成的类写出一个 bean 定义，集成会排除 Micronaut 为 `OrderService` 本身编译的那个定义，于是在本来会创建 `OrderService` 的地方，Micronaut 都会创建 `OrderService$Resilient`：

- 该 bean 仍然是一个 `OrderService`，具有其作用域、限定符和条件要求（使用 `@RequestScope` 或 `@Refreshable` 时，每个请求或每次刷新都会得到生成类的一个独立实例，它们共享命名的策略）；
- 对 `this` 的调用（`findAgain` 调用 `find`）会经过策略，这与 Micronaut 自己的 `@Retryable` 不同；
- 构造函数注入与以前一样工作：生成的构造函数先接收 `ResilienceRegistry`（按类型注入），后面是原来的参数，保留其名称和注解（多个构造函数之一上的 `@Inject`、`@Named`、`@Value`；参见[注解类](annotated-classes.md#constructor-injection)）。字段注入、方法注入以及 `@PostConstruct` 会被继承。

没有该选项时，Micronaut 会创建未受保护的 `OrderService`。模块会在创建 bean 时发现这一点，并以 [`R4C-MN-004`](../errors.md#r4c-mn-004) 失败。（构造函数带有 `@Inject` 的类是一个特例：生成的构造函数会重复 `@Inject`，因此没有该选项时 Micronaut 会看到两个 bean，即该类及其子类，`R4C-MN-004` 会报告第一个。）

**不使用该选项，改用工厂。** 让类不带作用域注解（也不带 `@Inject`），这样 Micronaut 就不会创建它，然后从 `@Factory` 方法返回生成的子类：

<!-- snippet: micronaut-factory-class -->
```java
public class InvoiceClient { // no scope annotation: Micronaut does not create it itself

    private final String baseUrl;

    public InvoiceClient(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    @Retry(maxAttempts = 2)
    public String fetch(String number) {
        return baseUrl + "/invoices/" + number; // an HTTP call in a real application
    }
}
```

<!-- snippet: micronaut-factory -->
```java
@Factory
public class InvoiceFactory {

    @Singleton
    InvoiceClient invoiceClient(ResilienceRegistry registry, @Value("${invoices.url}") String url) {
        return new InvoiceClient$Resilient(registry, url); // typed InvoiceClient, the generated subclass inside
    }
}
```

把方法的返回类型声明为该类，而不是 `InvoiceClient$Resilient`：Micronaut 的处理器第一次读取工厂时，生成的类还不存在。由工厂创建的 bean 不会获得自己的注入，也没有 Micronaut AOP；使用该选项时，类会保留 Micronaut 的全部特性。

**类上的 Micronaut AOP。** 生成的覆写方法会重复被覆写方法的注解，因此环绕通知（`@Transactional`、`@Cacheable`、你自己的 `@Around` 绑定）仍然生效，而 Micronaut 的代理（`OrderService$Resilient` 的一个 `$Intercepted` 子类）位于策略的**外层**：通知对所有尝试只运行一次。对于事务，这意味着所有尝试共用一个事务，而在某次失败的尝试将其标记为仅回滚之后，后续成功的尝试也无法提交。因此，同时被重试或对冲、又带有 `@Transactional`（Micronaut 的，或映射到它上面的 Jakarta 的，且传播行为会加入或开启事务）的方法，会在创建 bean 时以 [`R4C-MN-005`](../errors.md#r4c-mn-005) 失败。修复方法：在 bean 所实现的接口上声明策略（包装器位于事务代理之外：每次尝试一个事务），或者把 `@Transactional` 移到被重试方法所调用的另一个 bean 上。如果你想要的正是一个共享事务，请设置 `resilience4cata.micronaut.allow-retry-inside-transaction=true`。`@CircuitBreaker`、`@Timeout`、`@RateLimiter` 和 `@Bulkhead` 只执行一次调用，不会被检查。

## 注解接口 :id=interfaces

<!-- snippet: micronaut-interface -->
```java
@Retry(maxAttempts = 3)
@Timeout("2s")
public interface StockClient {

    int available(String sku);
}
```

用 `@ResilientBean` 标记实现，并指明接口：

<!-- snippet: micronaut-interface-bean -->
```java
@Singleton
@ResilientBean(StockClient.class) // the bean is replaced by StockClient$Resilient
public class HttpStockClient implements StockClient {

    @Override
    public int available(String sku) {
        return 42; // an HTTP call in a real application
    }
}
```

当 Micronaut 创建该 bean 时，一个 `BeanCreatedEventListener` 会将其替换为 `Resilient.of(StockClient.class, bean, registry)`。注入接口：

<!-- snippet: micronaut-inject-interface -->
```java
@Singleton
public class StockReport {

    private final StockClient stock; // the interface: the bean is StockClient$Resilient

    public StockReport(StockClient stock) {
        this.stock = stock;
    }

    public String line(String sku) {
        return sku + ": " + stock.available(sku);
    }
}
```

- `@ResilientBean(StockClient.class)` 还会把 bean 的类型限制为 `StockClient`（它设置了 `@Bean(typed = StockClient.class)`），因为包装器只实现该接口：注入 `HttpStockClient` 找不到任何 bean。把它暴露为其他类型会使启动以 [`R4C-MN-001`](../errors.md#r4c-mn-001) 失败，指定 bean 未实现的接口则以 [`R4C-MN-002`](../errors.md#r4c-mn-002) 失败。
- 包装器替换的是 Micronaut 构建好的 bean（包括 AOP 代理），因此 `HttpStockClient` 上的 Micronaut 通知在策略的**内层**运行：被重试的 `@Transactional` 方法每次尝试都会得到一个新事务。
- `HttpStockClient` 内部对 `this` 的调用不受保护（包装器位于对象之外）。
- 使用 `@Singleton`、`@Prototype` 或 `@Context`。Micronaut 会代理的作用域（`@Refreshable`、`@RequestScope`、`@ThreadLocal`）会使启动以 [`R4C-MN-003`](../errors.md#r4c-mn-003) 失败。
- 每个 `@ResilientBean` 定义都会在上下文启动时检查，因此即使是稍后才创建的 bean，这些错误也会阻止启动。为什么使用标记而不是自动包装：它是显式的，而且不需要为每个 bean 查找类。

### 声明式 HTTP 客户端 :id=declarative-clients

声明式 `@Client` 接口的实现由 Micronaut 生成，因此策略直接放在接口上，`@ResilientBean` 指定的就是该接口自身的类型：

<!-- snippet: micronaut-declarative-client -->
```java
@Client("/")
@ResilientBean(GreetingClient.class)
public interface GreetingClient {

    @Get("/usability/greeting")
    @Retry(maxAttempts = 3)
    String greeting();
}
```

照常注入 `GreetingClient`：该 bean 是 `GreetingClient$Resilient`，包在 Micronaut 生成的客户端外面。在 Micronaut 4 上，与所有 `@ResilientBean` 一样，需要在 `@ResilientBean` 旁边加上 `@Bean(typed = GreetingClient.class)`（[Micronaut 4](micronaut.md#micronaut-4)）。

## 响应式 bean :id=reactive

返回 Reactor 的 `Mono` 或 `Flux` 的 bean 方法以同样的方式受到保护，只需类路径上有 `resilience4cata-reactor`（它不属于 `resilience4cata-all`：[安装](../start/installation.md)）。每次订阅都是一次经过策略的调用；对于 `Flux`，重试和降级只在第一个元素之前起作用，`@Timeout` 是没有元素的时间（[Project Reactor](reactor.md)）。

<!-- snippet: micronaut-reactive -->
```java
@Singleton
public class PriceService {

    private final PriceBackend backend;

    public PriceService(PriceBackend backend) {
        this.backend = backend;
    }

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

在控制器中，原样返回 bean 的 `Mono`。Micronaut 根据 `Event<T>` 写出服务器发送事件（server-sent events），因此要把 `Flux` 的元素映射为事件：

<!-- snippet: micronaut-reactive-endpoint -->
```java
@Get(uri = "/ticks/{sku}", produces = MediaType.TEXT_EVENT_STREAM)
Flux<Event<String>> ticks(String sku) {
    return quotes.ticks(sku).map(Event::of);   // Micronaut frames server-sent events from Event<T>
}
```

- **`Mono` 的失败** 与其他失败一样经过控制器的 `@Error` 处理器（例如把 `CallTimeoutException` 映射为 504）。在第一个事件之前就失败的服务器发送事件流，无论处理器如何，Micronaut 都以 500 回应；第一个事件之后响应已经开始，因此失败会结束该流。
- **断开连接的客户端** 会经过每个策略取消 `Mono` 调用，或已发送过事件的流：委托对象的 `Mono` 或 `Flux` 被取消，舱壁释放其槽位。在流的第一个事件之前，Micronaut 不会察觉断开连接，因此调用会一直持续到它的 `@Timeout`：请为流式方法设置一个超时。

注解类中被重试的 `Mono` 或 `Flux` 方法外层如果有 Micronaut 的 `@Transactional`，会使启动失败，与其他方法一样（[R4C-MN-005](../errors.md#r4c-mn-005)）。
