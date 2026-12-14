# 组合策略

一个策略很少能单独解决问题。本指南让一个方法一次增加一个策略，从简单的重试，到带超时、熔断器和 fallback 的完整组合，并在每一步说明新策略解决什么问题、对其他策略有什么影响。之后是针对其他问题的组合（慢依赖、合作方的配额、无人知道的容量），最后介绍如何把整套组合写一次并复用。

示例都是用 `Resilient.of` 包装的普通 Java 接口。同样的注解也适用于 [Spring](spring-policies.md)、[Micronaut](micronaut-policies.md) 和 [Quarkus](quarkus-policies.md) 的 bean。每个示例都能编译，文中关于它的说法都在测试中运行。

## 一览 :id=at-a-glance

| 步骤 | 增加 | 原因 |
|---|---|---|
| [1](#retry) | `@Retry` | 有些失败再试一次就好了 |
| [2](#timeout) | `@Timeout` | 卡住的尝试永远不会失败，所以永远不会被重试 |
| [3](#circuit-breaker) | `@CircuitBreaker` | 依赖宕机时，重试只会增加负载 |
| [4](#fallback) | `@Fallback` | 对调用方来说，降级的结果比异常更有用 |

无论按什么顺序书写，它们都按 `Fallback → Retry → CircuitBreaker → Timeout → 方法` 嵌套，即[默认顺序](../policies/README.md#default-order)。

## 1. 重试：再试一次 :id=retry

库存查询偶尔因连接断开而失败，下一次尝试通常就能成功。只重试 I/O 错误：未知 SKU 引发的 `IllegalArgumentException` 试三次也会以同样的方式失败。

<!-- snippet: combining-retry -->
```java
@Retry(maxAttempts = 3, delay = "200ms", retryOn = IOException.class)
String availability(String sku) throws IOException;
```

两次 `IOException` 之后得到结果：调用方在三次调用后拿到结果。`IllegalArgumentException` 在一次调用后就到达调用方。等待时间逐次增长（200 ms，然后 400 ms），并且是随机的（默认 `jitter = FULL`），这样一起失败的调用方不会一起重试。

只重试可以安全重复的操作：读取，或带幂等键的写入（[HTTP 调用](http-calls.md#idempotency)）。

## 2. 每次尝试都有超时 :id=timeout

重试处理失败，但卡住的尝试永远不会失败：依赖等多久，调用方就等多久。超时把卡住变成失败。

<!-- snippet: combining-timeout -->
```java
@Retry(maxAttempts = 3, delay = "200ms", retryOn = {IOException.class, CallTimeoutException.class})
@Timeout("1s")
String availability(String sku) throws IOException;
```

- **按每次尝试计算。** 超时位于重试之内，所以每次尝试都有自己的一秒。卡住的尝试在一秒后被中断，以 `CallTimeoutException` 失败，然后开始下一次尝试。
- **把它加到 `retryOn`。** `CallTimeoutException` 不是 `IOException`。只写 `retryOn = IOException.class` 时，第一次超时就会结束调用。默认的 `retryOn`（`Exception`）包含它。
- **整个调用** 最多可能花 3 × 1 s 再加上等待。要限制它，可以用 [`@TimeBudget`](../policies/README.md#time-budget)，它在编译时检查总和；或者用 [`@PolicyOrder({TIMEOUT, RETRY})`](../policies/README.md#changing-the-order) 给所有尝试一个共同的截止时间。

## 3. 熔断器：别再硬撑 :id=circuit-breaker

当库存服务宕机几分钟时，每次调用仍然尝试三次并在其间等待。这让一个正在恢复的服务承受三倍负载，调用方也得到缓慢的失败。熔断器会察觉失败率，在打开期间让调用立即失败。

<!-- snippet: combining-breaker -->
```java
@Retry(maxAttempts = 3, delay = "200ms", retryOn = {IOException.class, CallTimeoutException.class})
@CircuitBreaker(name = "inventory", windowSize = 20, minimumCalls = 4)
@Timeout("1s")
String availability(String sku) throws IOException;
```

熔断器位于重试之内，所以记录每一次尝试。服务宕机时：

1. 第一次调用尝试三次。记录三次失败，调用方收到 `IOException`。
2. 第二次调用的第一次尝试是第四次失败：达到 `minimumCalls = 4` 且失败率为 100%，熔断器打开。下一次尝试被 `CallNotPermittedException` 拒绝，重试从不重试这个异常，所以调用就此结束，不再等待退避。
3. 之后的调用立即以 `CallNotPermittedException` 失败，不会到达服务，直到 `waitInOpen`（默认 60 s）过去，几个试探调用检查它是否已经恢复。

`minimumCalls = 4` 只是为了让示例简短。在生产环境中，要让熔断器看到足够多的调用再作判断：默认是 100 次调用的窗口，全部都需要。对每分钟只调用几次的方法，请使用[时间窗口](../policies/circuit-breaker.md#attributes)。使用 `@PolicyOrder({CIRCUIT_BREAKER, RETRY})` 时，熔断器对每次调用只记录一次，而不是每次尝试都记录（[改变顺序](../policies/README.md#changing-the-order)）。

## 4. Fallback：照样给出结果 :id=fallback

现在调用方会收到 `IOException`、`CallTimeoutException` 或 `CallNotPermittedException`。如果页面可以显示“未知”而不是错误，就用 fallback 表达这一点。

<!-- snippet: combining-fallback -->
```java
@Fallback(method = "availabilityUnknown")
@Retry(maxAttempts = 3, delay = "200ms", retryOn = {IOException.class, CallTimeoutException.class})
@CircuitBreaker(name = "inventory", windowSize = 20, minimumCalls = 4)
@Timeout("1s")
String availability(String sku) throws IOException;

default String availabilityUnknown(String sku, Exception failure) {
    return "unknown, check again later";
}
```

Fallback 始终是最外层，所以它看到最终结果：重试放弃后的最后一次失败，以及打开的熔断器的拒绝。服务宕机时，第一次调用在三次尝试后返回 "unknown"；熔断器打开后，调用立即返回 "unknown"，不会到达服务。

- **它接收 `Exception`**，所以 `Error`（`OutOfMemoryError`、`StackOverflowError`）仍会到达调用方。
- **要在熔断器打开时给出不同的结果**，添加一个接收 `CallNotPermittedException` 的重载（[搭配 fallback](../policies/circuit-breaker.md#with-a-fallback)）。最具体的重载优先。
- **只处理部分失败**，可以收窄参数类型，或设置 `applyOn` 和 `skipOn`（[Fallback](../policies/fallback.md#sibling-methods)）。

## 其他问题，其他组合 :id=other-stacks

### 慢依赖：舱壁和超时 :id=bulkhead

变慢的报表服务不会失败：它让你的线程一直等待，直到没有线程可以做别的事。舱壁限制同时运行的调用数，超时限制每个调用占用名额的时间。

<!-- snippet: combining-bulkhead -->
```java
@Bulkhead(name = "reports", maxConcurrent = 10)
@Timeout("5s")
@Fallback(method = "reportLater")
String report(String id);

default String reportLater(String id, BulkheadFullException full) {
    return "report " + id + " is queued";
}
```

- **同时十个。** 第十一个并发调用立即被 `BulkheadFullException` 拒绝（默认 `maxWait` 为 0），由 fallback 给出结果。
- **超时位于舱壁之外**，所以名额只在方法运行时占用，最多五秒。如果舱壁在超时之外，它会一直占着名额直到超时触发。
- **Fallback 只接收 `BulkheadFullException`。** 超时仍以 `CallTimeoutException` 到达调用方。
- **熔断器从不把舱壁已满计为失败**：那是你自己的负载，不是依赖出了问题。

### 合作方的配额：限流器 :id=rate-limiter

某短信服务商每秒接受 10 条消息，超过就返回 429。在你这一侧保持在配额之内。

<!-- snippet: combining-rate-limiter -->
```java
@RateLimiter(name = "sms", permits = 10, period = "1s", maxWait = "500ms")
@Fallback(method = "sendLater")
String send(String phone, String text);

default String sendLater(String phone, String text, RateLimitExceededException limited) {
    return "queued for " + phone;
}
```

- **一次突发 10 个，之后每 100 ms 一个许可。** 同一时刻的第十一条消息等待 100 ms 拿到许可后发送。
- **`maxWait` 限制等待。** 许可在 500 ms 以后才到的调用被 `RateLimitExceededException` 拒绝，fallback 把消息放入队列。
- **用 `name` 共享配额。** 所有 `name = "sms"` 的方法都从同一个限流器取许可。
- **别无意中重试拒绝。** 外层的 `@Retry` 会在等待后重试 `RateLimitExceededException`。原因是配额时，把它列入重试的 `abortOn`。

### 未知容量：自适应限流 :id=adaptive-limit

某搜索后端在平静的日子能承受 30 个并发查询，重建索引时只有 8 个，而没人能告诉你现在是哪种情况。自适应限流测量延迟，自己调整上限。

<!-- snippet: combining-adaptive-limit -->
```java
@AdaptiveLimit(name = "search", maxLimit = 100)
@Timeout("500ms")
@Fallback(method = "noResultsYet")
List<String> search(String query);

default List<String> noResultsYet(String query, AdaptiveLimitFullException overloaded) {
    return List.of();
}
```

- **从 `initialLimit`（20）开始**，随延迟变化在 `minLimit` 和 `maxLimit` 之间移动。
- **超时为它提供信号。** 超时位于限流之内，所以 `CallTimeoutException` 被计为丢弃，这是降低上限的过载信号。
- **超过当前上限的调用** 立即被 `AdaptiveLimitFullException` 拒绝，fallback 返回空结果而不是错误。

### 尾延迟：对冲 :id=hedge

当对复制后端的幂等读取中 p99 远高于 p50 时，在短暂延迟后发起的第二次尝试往往先完成。`@Hedge` 在组合中取代 `@Retry` 的位置，适用于返回 `CompletableFuture` 的方法。[Hedge](../policies/hedge.md#with-other-policies) 有一个带熔断器、超时和 fallback 的完整组合。

## 整套组合只写一次：bundle :id=bundle

一个合作方的每个客户端都需要同样的组合，在每个方法上复制四个注解迟早会走样。把它们写一次，作为 [bundle](bundles.md)：

<!-- snippet: combining-bundle -->
```java
import dev.resilience4cata.annotation.CircuitBreaker;
import dev.resilience4cata.annotation.ResiliencePolicy;
import dev.resilience4cata.annotation.Retry;
import dev.resilience4cata.annotation.TimeBudget;
import dev.resilience4cata.annotation.Timeout;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

@ResiliencePolicy
@Retention(RetentionPolicy.CLASS)
@Target({ElementType.METHOD, ElementType.TYPE})
@Retry(maxAttempts = 3, delay = "200ms")
@CircuitBreaker(name = "partner", windowSize = 20, minimumCalls = 4)
@Timeout("1s")
@TimeBudget("4s")          // 3 × 1s + waits 200ms + 400ms = 3.6s: checked when you compile
public @interface PartnerCall {
}
```

然后把它放在接口上，每个方法只改不同的地方：

<!-- snippet: combining-bundle-usage -->
```java
@PartnerCall
public interface PaymentsApi {

    @Fallback(method = "pending")
    String status(String paymentId);

    @Retry(maxAttempts = 1)                  // never repeat a charge: the bundle's retry, one attempt
    String charge(String orderId);

    @PolicyOrder({CIRCUIT_BREAKER, RETRY})   // the breaker counts each refund once, not each attempt
    String refund(String paymentId);

    default String pending(String paymentId, CallNotPermittedException open) {
        return "pending";                    // only while the breaker is open
    }
}
```

- **每个方法都得到 bundle。** 写在方法上的注解按属性逐一覆盖 bundle 的：`charge` 保留熔断器和超时，但只尝试一次。
- **一个合作方一个熔断器。** 三个方法共享名为 `partner` 的熔断器：合作方宕机时，它们都会快速失败。
- **顺序可以按方法不同**，如 `refund`。Fallback 仍然在最外层。
- **不重新编译就能改数字。** 每个具名实例从[配置](configuration.md)读取其值，例如键 `instances.partner.circuitBreaker.waitInOpen`。包装接口时会用配置后的值再次检查时间预算。

## 要避免的错误 :id=mistakes

- **重试不能安全重复的操作。** 没有幂等键的支付、邮件或插入可能发生两次。对它们使用 `maxAttempts = 1`，如上面的 `charge`。
- **收窄了 `retryOn` 却忘了超时。** `CallTimeoutException` 不是 `IOException`（第 2 步）。
- **限流器在熔断器之外。** 它会把许可花在熔断器随后拒绝的调用上。默认顺序把它放在里面。
- **舱壁在超时之外。** 它会一直占着名额直到超时触发。默认顺序把它放在里面。
- **隐藏 bug 的 fallback。** 接收 `Throwable` 的 fallback 也会为 `OutOfMemoryError` 或你自己代码里的 `NullPointerException` 给出结果。接收最窄的、表示“依赖失败了”的异常。
- **没有总上限的重试。** 每次都带超时的三次尝试，可能比调用方愿意等待的时间更长。加上 `@TimeBudget`，让编译器来求和。
