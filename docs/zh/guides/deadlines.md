# 截止时间

一个受保护的方法调用另一个时，会把自己的全部预算都交给它：调用方已没有剩余时间时重试仍会开始一次尝试，超时会等满自己的值，而调用方早已放弃。`Deadline` 是一个时间点，在它之内发起的每个受保护调用都遵守它，所以嵌套调用只得到剩下的时间。

*从 1.4.0 起。*

## 截止时间内的调用 :id=a-call-inside-a-deadline

这个例子的客户端每次尝试有一个超时，共三次尝试：

<!-- snippet: deadline-client -->
```java
public interface PricingClient {

    @Retry(maxAttempts = 3, delay = "150ms", backoff = Backoff.FIXED, jitter = Jitter.NONE)
    @Timeout("200ms")                     // per attempt
    String quotePrice(String sku);
}
```

在 500 ms 的截止时间内调用：

<!-- snippet: deadline-run -->
```java
String price = Deadline.after(Duration.ofMillis(500)).call(() -> pricing.quotePrice("sku-1"));
```

如果价格服务一直不响应：

```text
  0 ms  尝试 1，超时 = min(200, 500) = 200   -> 在 200 失败
200 ms  等待 150
350 ms  尝试 2，超时 = min(200, 150) = 150   -> 截止时间在 500 切断它
500 ms  剩余 0 ms：尝试 3 不会开始
        重试放弃（Reason.DEADLINE），抛出尝试 2 的 CallTimeoutException
```

调用方最多等 500 ms；没有截止时间则是 200 + 150 + 200 + 150 + 200 = 900 ms。如果服务很快失败，比如 10 ms，三次尝试分别在 0、160 和 320 ms 开始：截止时间给它们留了时间，什么都不切断。

`run(Runnable)` 对不返回值的工作做同样的事。`call` 原样放行受检异常。工作抛出两种受检异常时，例如 servlet 过滤器的 `chain.doFilter(request, response)` 抛出 `IOException` 和 `ServletException`，`call` 声明的是它们的共同父类型 `Exception`（[Spring Boot](spring-policies.md#feature-deadlines) 给出了这个过滤器）。

## 嵌套调用得到剩下的时间 :id=nested-calls-get-what-is-left

<!-- snippet: deadline-nested-clients -->
```java
public interface InventoryClient {
    @Timeout("1s")
    String reserve(String sku);
}

public interface PaymentsClient {
    @Retry(maxAttempts = 3, delay = "100ms", backoff = Backoff.FIXED, jitter = Jitter.NONE)
    @Timeout("500ms")
    String charge(String card);
}
```

两次调用外面有 1 s 的截止时间，`reserve` 用了 600 ms：

```text
   0 ms  reserve(...) 用时 600 ms
 600 ms  charge：尝试 1，超时 = min(500, 400) = 400   -> 在 1000 失败
1000 ms  剩余 0 ms：charge 不再重试，放弃
```

没有截止时间的话，单是 `charge` 就可能用掉 500 + 100 + 500 + 100 + 500 = 1700 ms，调用方早已离开。

## 每个策略做什么 :id=what-each-policy-does

| 策略 | 在截止时间内 |
|---|---|
| 超时 | 等待自身值与剩余时间中较小的那个。开始时已无剩余时间的调用立即以 `DeadlineExceededException` 失败，不调用方法。截止时间缩短了时间时，`CallTimeoutException.cutByDeadline()` 为 `true`，`timeout()` 是当时剩下的时间 |
| 重试 | 如果等待结束后已没有剩余时间，就不再开始新的尝试：以最后一次失败放弃，`RetryEvent.GaveUp` 带 `Reason.DEADLINE` |
| 对冲 | 截止时间一过就不再开始新的尝试：`HedgeEvent.Skipped` 带 `SkipReason.DEADLINE` |
| 限流器、舱壁 | 最多等待剩余时间，然后像超过 `maxWait` 一样拒绝调用 |
| 熔断器、自适应限制 | 没有自己的行为。熔断器从不记录 `DeadlineExceededException`：是调用方的时间用完了，不是依赖失败了 |
| 降级 | 带着调用方的截止时间运行（见[细节说明](#small-print)） |

截止时间本身不会停止任何东西：没有超时的方法会越过它继续运行，只有重试、对冲和等待能看到它。在需要被它缩短时间的调用上加 `@Timeout`。

`DeadlineExceededException` 是一个 `CallRejectedException`，和打开的熔断器或已满的舱壁的拒绝一样，所以统一处理所有拒绝的代码也会处理它。

## 方法上的截止时间 :id=on-the-method

`@Timeout(total = "500ms")` 会在方法的每次调用外打开一个 500 ms 的截止时间，位于其降级之内、重试之外，因此方法无需调用方做任何事就能限制整个调用：见[整个调用](../policies/timeout.md#total)。在调用方的截止时间之内，先到期的那个生效。调用方的截止时间已经过去后才到达的调用会在任何尝试之前被拒绝，方法的降级会带着这个 `DeadlineExceededException` 运行。

## 来自请求头的截止时间 :id=header

截止时间通常来自调用方：例如 `X-Request-Timeout` 这样的请求头，或 gRPC 的 `grpc-timeout`。在请求到达的地方打开它，处理该请求的每个受保护调用都会遵守它。使用 JDK 的 HTTP 服务器：

<!-- snippet: deadline-header -->
```java
server.createContext("/price", exchange -> {
    String header = exchange.getRequestHeaders().getFirst("X-Request-Timeout"); // milliseconds
    Duration allowed = header != null ? Duration.ofMillis(Long.parseLong(header)) : Duration.ofSeconds(2);
    int status;
    String body;
    try {
        body = Deadline.after(allowed).call(() -> pricing.quotePrice("sku-1"));
        status = 200;
    } catch (CallTimeoutException | DeadlineExceededException outOfTime) {
        body = "out of time";
        status = 504;
    }
    byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
    exchange.sendResponseHeaders(status, bytes.length);
    try (OutputStream out = exchange.getResponseBody()) {
        out.write(bytes);
    }
});
```

到达时已无剩余时间的请求（`X-Request-Timeout: 0`）直接得到 504，不会到达价格服务。在框架中，同样的 `Deadline.after(...).call(...)` 要放在能包住运行端点的那个线程的地方：[Spring Boot](spring-policies.md#feature-deadlines) 中是 servlet 过滤器，[Micronaut](micronaut-policies.md#feature-deadlines) 中是控制器上的 around advice，[Quarkus](quarkus-policies.md#feature-deadlines) 中是资源上的 CDI 拦截器。

## 异步方法 :id=asynchronous-methods

截止时间随调用进入库在其他线程上开始的工作：异步重试、对冲、限流器的延迟启动和舱壁中排队的调用都能看到它，无论是否有[上下文传播器](async.md#context)。在返回 future 的调用外面打开截止时间；future 可能在 `call` 返回很久之后才完成，它之后的尝试仍然带着截止时间。

方法交给自己的 executor 的工作得不到它。改为把剩余时间传下去，作为发起请求的客户端的超时：

<!-- snippet: deadline-remaining -->
```java
Deadline deadline = Deadline.current();
Duration timeout = deadline != null ? deadline.remaining() : Duration.ofSeconds(2);
```

`Mono` 和 `Flux` 方法暂时看不到截止时间：Reactor 的上下文才是它们的位置，另行规划。

## 用 `ManualClock` 测试 :id=testing-with-a-manualclock

截止时间读取自己的时钟，默认是 `System.nanoTime()`。在测试中把注册表的时钟交给它，让截止时间和策略一起前进：

<!-- not-compiled: the same call as above, with the clock of the testing guide -->
```java
Deadline.after(Duration.ofMillis(500), clock).call(() -> pricing.quotePrice("sku-1"));
```

[测试指南](testing.md)展示了如何在 `ManualClock` 上构建注册表。

## 细节说明 :id=small-print

- **截止时间可以嵌套。** 在另一个截止时间之内，先到期的那个生效：在只剩 200 ms 的截止时间内调用 `Deadline.after(5s)`，仍然是 200 ms。
- **降级带着调用方的截止时间运行。** 截止时间过后在降级中发起的受保护调用会立即以 `DeadlineExceededException` 失败。无论如何都必须访问另一个服务的降级，不应依赖受保护调用。
- **被截止时间缩短的超时对外层策略来说仍是超时**：熔断器会像记录其 `recordOn` 中任何 `CallTimeoutException` 一样记录它，自适应限制会把它算作丢弃。因此，发送很短截止时间的调用方可能会打开熔断器；如果你的调用方的截止时间差别很大，就把 `CallTimeoutException` 排除在 `recordOn` 之外。
- **延迟。** 被截止时间缩短的超时触发得和超时本身一样晚：同步调用最多晚大约两个 watchdog tick，每个 tick 是最短超时的十六分之一。
- **`Pipeline`** 和生成的代码一样遵守截止时间：它使用相同的策略。
- **暂不支持：** `Mono` 和 `Flux` 方法。

## 开销 :id=cost

> [!MEASURED]
> 在 AWS Graviton3（`c7g.xlarge`，JDK 21）上，以包着超时的重试为例：从不创建截止时间的应用几乎没有开销（包着超时的异步降级 0.8 ns，异步超时 0.2 ns）。一旦使用了截止时间，没有截止时间的同步调用开销不变（23.3 ns 对 22.8 ns）；异步调用多出约 7 ns 和 16 B（31.9 ns，64 B），原因见基准说明。在截止时间内，策略会读取时钟：同步 68 ns，异步 67 ns，`Deadline.call` 本身 7.7 ns。[基准：截止时间](../benchmarks.md#deadlines)
