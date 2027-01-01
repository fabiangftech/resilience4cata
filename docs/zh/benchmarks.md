# 基准测试

> 这里只收录实测结果。每个数字都来自本仓库中的一次运行；其他内容都只是假设，应放在研究文档中。

## 重试，单线程（2026-10-23） :id=retry-single-thread-2026-10-23

`./gradlew :benchmark:jmh -Pjmh="RetryBenchmark -prof gc"` — 源码：`benchmark/src/main/java/dev/resilience4cata/benchmark/RetryBenchmark.java`。

**环境：** JMH 1.37，JDK 21.0.10，Apple M1 笔记本，3 forks × 5 × 1 s 预热 × 5 × 1 s 测量，`-Xms1g -Xmx1g`。两个库：3 次尝试，零延迟，无抖动，所有异常都重试，没有事件监听器。失败使用预先分配、无栈的异常，因此两个库都无需为创建异常付出代价。

| 场景 | 基线（无库） | resilience4cata 0.1.0-SNAPSHOT | Resilience4j 2.4.0 |
|---|---:|---:|---:|
| 第一次尝试成功 | 1.14 ± 0.13 ns | **1.55 ± 0.08 ns**，0 B/op | 12.61 ± 0.10 ns，0 B/op |
| 失败一次后成功 | 3.03 ± 1.43 ns | **7.50 ± 0.75 ns**，0 B/op | 411.6 ± 15.1 ns，16 B/op |
| 同上，Resilience4j 去掉其 `Thread.sleep(0)` | — | — | 38.8 ± 3.6 ns，16 B/op |

**相对基线的开销：**
- 成功路径：resilience4cata 约 **0.4 ns**，Resilience4j 约 **11.5 ns**。
- 一次重试：约 **4.5 ns**；而 Resilience4j 仅重试机制本身就是 **36 ns**，按其默认行为则是 **409 ns**。

**如何解读这些数字：**
- Resilience4j 2.4.0 即使延迟为零，也会在两次尝试之间调用 `Thread.sleep`（已在其字节码中核实）。411 ns 中的大部分来自于此。`NoSleep` 变体用 Resilience4j 自己的 `RetryImpl.setSleepFunction` 去掉了它，以便单独衡量其余部分的成本。
- 这是 Resilience4j 的最佳情况：只有一个被装饰的 supplier，JIT 在每个调用点只看到一种类型，逃逸分析能在成功路径上消除它每次调用产生的对象。真实应用会装饰很多方法。研究预测在 JIT profile 被污染时差距会更大（[03 §7.4](research/03-performance-internals.md)）；该场景尚未测量。
- 仅单线程。重试没有共享的可变状态，因此预计竞争对它影响不大；但对熔断器和限流器会有影响。
- 一台笔记本，一个 JDK。待测：JDK 25、x86-64、被污染的 profile。

## 重试，四个服务（2026-10-23） :id=retry-four-services-2026-10-23

`./gradlew :benchmark:jmh -Pjmh="MultiTypeRetryBenchmark -prof gc"` — 源码：`benchmark/src/main/java/dev/resilience4cata/benchmark/MultiTypeRetryBenchmark.java`。

环境和设置同上，但有四个互不相关的服务（各自的接口、各自的实现类），各自从自己的调用点调用，就像真实应用一样。**一次操作调用这四个服务**；"每次调用"一栏是除以四后的结果。

| 场景 | 基线 | resilience4cata | Resilience4j 2.4.0 | Resilience4j，无 `Thread.sleep(0)` |
|---|---:|---:|---:|---:|
| 第一次尝试成功，每次操作 | 1.87 ± 0.03 ns | **4.39 ± 0.11 ns**，0 B | 87.1 ± 4.0 ns，320 B | — |
| ↳ 每次调用的开销 | — | **0.6 ns**，0 B | 21.3 ns，80 B | — |
| 失败一次后成功，每次操作 | 3.57 ± 0.09 ns | **41.1 ± 0.9 ns**，0 B | 2794 ± 128 ns，64 B | 1094 ± 13 ns，64 B |
| ↳ 每次调用的开销 | — | **9.4 ns**，0 B | 698 ns，16 B | 273 ns，16 B |

**与单服务运行相比的变化：**
- **Resilience4j 开始在成功路径上分配内存：每次调用 80 B**，而单服务运行时为 0 B。四个被装饰的 supplier 都经过 `Retry.decorateSupplier` 内部同一个 `supplier.get()` 调用点。JIT 无法再跨它内联，逃逸分析也就不再消除 Resilience4j 每次调用产生的对象。这正是 [03 §7.4](research/03-performance-internals.md) 预测的效果，现在已经实测。
- **resilience4cata 保持 0 B**，其成功路径开销几乎没变（每次调用 0.4 → 0.6 ns）：每个生成的类都有自己的调用点，只有单一的接收者类型。
- 它的重试路径从每次调用 4.5 ns 变为 9.4 ns。Resilience4j 在去掉 sleep 后从 36 ns 变为 273 ns：穿过 JIT 无法内联的栈帧的失败，展开（unwind）起来要昂贵得多。

仍待测：JDK 25、x86-64、多于一个线程。

## 熔断器，1 和 4 个线程（2026-10-23） :id=circuit-breaker-1-and-4-threads-2026-10-23

`./gradlew :benchmark:jmh -Pjmh="CircuitBreakerBenchmark -t 4 -prof gc"` — 源码：`benchmark/src/main/java/dev/resilience4cata/benchmark/CircuitBreakerBenchmark.java`。

机器和 JMH 设置同上。两个库：基于计数的窗口，100 次调用，100 次调用后开始评估，失败率 50% 时打开，没有事件监听器。所有线程共享**一个**熔断器。Resilience4j 用两种窗口策略分别测量：`SYNCHRONIZED`（其默认值）和 `LOCK_FREE`。在混合场景中十次调用有一次失败，因此熔断器保持关闭，同时其窗口记录失败。默认值的差异：Resilience4j 总是为慢调用检测给调用计时；resilience4cata 除非设置了 `slowCallDuration`，否则不计时。

| 场景 | 线程数 | 基线 | resilience4cata | R4j `SYNCHRONIZED` | R4j `LOCK_FREE` |
|---|---:|---:|---:|---:|---:|
| 每次调用都成功 | 1 | 1.10 ns | **2.03 ± 0.03 ns**，0 B | 66.4 ± 1.7 ns，16 B | 124 ± 16 ns，224 B |
| 十次失败一次 | 1 | 1.91 ns | **11.4 ± 0.3 ns**，0 B | 95.0 ± 4.6 ns，7 B | 135 ± 7 ns，243 B |
| 每次调用都成功 | 4 | 1.44 ns | **3.16 ± 0.08 ns**，0 B | 477 ± 41 ns，1 B | 1074 ± 96 ns，776 B |
| 十次失败一次 | 4 | 2.82 ns | **202 ± 21 ns**，0 B | 601 ± 13 ns，1 B | 1103 ± 64 ns，768 B |

（时间为每次调用；B 为每次调用分配的字节数。）

**相对基线的开销：** 单线程每次成功调用约 **0.9 ns**（Resilience4j：65 ns），四个线程共享熔断器时约 **1.7 ns**（Resilience4j：476 ns）。

**成功路径是如何做到这一步的。** 第一个可用版本在单线程上需要 9.5 ns，四个线程时 244 ns。每一步都经过了测量：

| 改动 | 1 线程，成功 | 4 线程，成功 | 4 线程，混合 |
|---|---:|---:|---:|
| 第一版：原子计数器位于独立对象中，acquire 读 | 9.5 ns | 244 ns | 500 ns |
| 窗口中只有快速成功时跳过写入 | 9.5 ns | 10.2 ns | 259 ns |
| 用 opaque 读代替 acquire 读（安全：能到达的一切都是 `final`） | 5.7 ns | — | — |
| 计数器作为窗口的字段，不再跳指针 | 4.9 ns | — | — |
| `quiet` 字段：健康时每次调用只读一次 | 2.0 ns | 3.1 ns | 317–351 ns ⚠ |
| 仅在变化时写 `quiet`；游标放在独立对象中；关闭状态下不维护 `completed` 计数器 | 2.0 ns | 3.2 ns | 202–230 ns |

- **在竞争下，起主导作用的是共享写入，而不是锁。** 写一条被其他核心读取的缓存行，代价超过无锁设计所节省的。最大的收益来自于没有变化时干脆不写。
- **在 ARM 上，acquire 读并不免费。** 每一次都变成一条 `ldar`；每次调用五次，约 4 ns。
- **每个改动都在全部四个场景中检查过。** 其中两个改动在修复之前让四线程混合场景变得更糟（⚠ 行）：把游标和计数器放在一起，以及每次失败都重写 `quiet`，二者都把每次调用的写入放到了每次调用都会读的缓存行上。
- **四线程混合场景仍是瓶颈**（约 200 ns）：每次调用都推进一个共享游标，使窗口精确保留最近 100 次调用。放宽这一语义（例如分条带的窗口）可以消除它；这是一个设计决策，尚未实施。
- Resilience4j 的 `LOCK_FREE` 策略在这里每个场景都比其默认策略慢，并且每次调用分配 200–800 B。
- 一台笔记本（Apple M1：4 个性能核 + 4 个能效核），JDK 21。待测：JDK 25、x86-64、8 个以上线程。

## 熔断器，基于时间的窗口（2026-10-23） :id=circuit-breaker-time-based-window-2026-10-23

同一个基准测试类（`*Time*` 方法）：10 秒窗口，100 次调用后开始评估，阈值 50%；Resilience4j 使用 `TIME_BASED` 及其默认的 `SYNCHRONIZED` 策略。

| 场景 | 线程数 | resilience4cata | Resilience4j 2.4.0 |
|---|---:|---:|---:|
| 每次调用都成功 | 1 | **46.6 ± 0.3 ns**，0 B | 111.4 ± 0.5 ns，0 B |
| 十次失败一次 | 1 | **69 ± 19 ns**，0 B | 135.3 ± 0.8 ns，0 B |
| 每次调用都成功 | 4 | **164 ± 28 ns**，0 B | 703 ± 52 ns，41 B |
| 十次失败一次 | 4 | **191 ± 11 ns**，0 B | 744 ± 53 ns，41 B |

**时钟占主导。** 基于时间的窗口每次调用都要读时钟，而在这台机器上仅 `System.nanoTime()` 本身就要 **单线程 21 ns、四线程 163 ns**（单独测量）。在 macOS 上，HotSpot 通过对一个全局值做 compare-and-set 来保证 `nanoTime` 跨线程单调，因此并发调用者会在它上面竞争；在 Linux 上它是一次没有共享状态的 vDSO 调用。去掉时钟后，resilience4cata 的时间窗口单线程约 25 ns，四线程只有几纳秒。每个计数器都是分条带的（`LongAdder`），因此成功调用之间不会竞争；唯一的内存分配是每秒一个桶。

两个结论：
- 基于计数的窗口除非设置了 `slowCallDuration`，否则不读时钟，在两者都适用的地方要便宜得多。它是默认值。
- 一个缓存的粗粒度时钟（由后台线程每毫秒更新）可以消除这部分成本的大头。尚未实施：这意味着每个 JVM 一个守护线程，以及毫秒级精度。

## 超时，1 和 4 个线程（2026-10-23） :id=timeout-1-and-4-threads-2026-10-23

`./gradlew :benchmark:jmh -Pjmh="TimeoutBenchmark -t 4 -prof gc"` — 源码：`benchmark/src/main/java/dev/resilience4cata/benchmark/TimeoutBenchmark.java`。

按时完成的调用（工作量极小，超时 1 s）。resilience4cata 在调用者的线程上执行调用，如果调用超时，一个共享的 watchdog 会中断它。Resilience4j 的 `TimeLimiter` 需要一个 `Future`，因此阻塞调用必须交给另一个线程：这就是它用于同步代码的方式，也是这里测量的方式（一个固定的 4 个平台线程的线程池）。

| 线程数 | 基线 | resilience4cata | Resilience4j 2.4.0（`TimeLimiter` + executor） |
|---:|---:|---:|---:|
| 1 | 1.10 ns | **15.6 ± 0.1 ns**，0 B | 9 225 ± 1 353 ns，189 B |
| 4 | 1.44 ns | **20.2 ± 2.4 ns**，0 B | 19 194 ± 3 763 ns，160 B |

- **每次调用约 14.5 ns 开销**，大约比把调用交给另一个线程少 600 倍。每次调用既不读时钟，也没有共享写入：每个线程只写它自己可复用的 scope。
- 这比其他策略的成本高（重试 0.4 ns，熔断器 0.9 ns）。可能的原因（尚未调查）：查找线程 scope 的 `ThreadLocal` 查找，以及调用结束时的 compare-and-set。
- 不读时钟的代价是精度：watchdog 以当前使用中最短超时的 `timeout / 16` 为间隔滴答（1 到 50 ms），并在调用超时后、大约两个滴答之内中断它，绝不会提前。

## 舱壁隔离，1 和 4 个线程（2026-10-23） :id=bulkhead-1-and-4-threads-2026-10-23

`./gradlew :benchmark:jmh -Pjmh="BulkheadBenchmark -t 4 -prof gc"` — 源码：`benchmark/src/main/java/dev/resilience4cata/benchmark/BulkheadBenchmark.java`。

所有线程共享一个舱壁隔离（bulkhead）。*空闲*：上限 1000，永远达不到，不等待。*等待*：同样的上限，加上 `maxWait = 100ms`，因此 resilience4cata 使用其 `Semaphore` 模式。*已满*：上限为 1，由 setup 占用，因此每次调用都被拒绝。Resilience4j：`SemaphoreBulkhead`，相同上限，其拒绝异常禁用了栈跟踪。

| 场景 | 线程数 | resilience4cata | Resilience4j 2.4.0 |
|---|---:|---:|---:|
| 空闲 | 1 | **9.3 ± 0.2 ns**，0 B | 22.9 ± 0.1 ns，0 B |
| 空闲 | 4 | **324 ± 15 ns**，0 B | 445 ± 4 ns，0 B |
| 等待模式，空闲 | 1 | 23.2 ± 0.3 ns，0 B | 23.4 ± 1.2 ns，0 B |
| 等待模式，空闲 | 4 | 447 ± 6 ns，0 B | 451 ± 12 ns，0 B |
| 已满（每次调用都被拒绝） | 1 | **2.4 ± 0.6 ns**，0 B | 143 ± 11 ns，464 B |
| 已满（每次调用都被拒绝） | 4 | **3.3 ± 0.4 ns**，0 B | 267 ± 41 ns，464 B |

- **拒绝便宜 60–80 倍**：已满的舱壁只读取其计数器（没有写入，因此没有竞争），并抛出一个预先分配的异常。在过载时（这正是舱壁起作用的时候），这能防止拒绝路径本身成为瓶颈。
- **空闲槽位：单线程 9.3 ns 对 22.9 ns。** 第一版测得 23.2 ns，与 Resilience4j 相同：它使用了全屏障（volatile）原子操作。获取槽位只需要 *acquire* 语义，释放只需要 *release* 语义，和锁一样；在 ARM 上这会把 `casal`/`ldaddal` 变成更便宜的指令，使其降到 9.3 ns（四线程时 421 → 324 ns）。
- **四个线程时，两个库都要为竞争付出代价**（300–450 ns）：精确的全局上限需要一个共享计数器，每次调用写两次。把上限拆分到多个条带上可以降低它，代价是上限只能按条带执行；尚未实施。
- 等待模式使用 JDK 的 `Semaphore`，和 Resilience4j 一样，因此成本相同。
- 同样的弱化内存序的改动也许适用于超时在调用结束时的 compare-and-set 以及熔断器的窗口更新；尚未测量。

## 限流器，1 和 4 个线程（2026-10-24） :id=rate-limiter-1-and-4-threads-2026-10-24

`./gradlew :benchmark:jmh -Pjmh="RateLimiterBenchmark -t 4 -prof gc"` — 源码：`benchmark/src/main/java/dev/resilience4cata/benchmark/RateLimiterBenchmark.java`。

所有线程共享一个限流器，两个库都不等待许可。*空闲*：每秒十亿个许可，永远达不到，因此每次调用都放行。*耗尽*：每小时一个许可，由 setup 取走，因此每次调用都被拒绝。Resilience4j：其默认的 `AtomicRateLimiter`，相同上限，其拒绝异常禁用了栈跟踪。两个库每次调用都读一次 `System.nanoTime()`。

| 场景 | 线程数 | resilience4cata | Resilience4j 2.4.0 |
|---|---:|---:|---:|
| 空闲 | 1 | **25.3 ± 0.4 ns**，0 B | 57.5 ± 5.2 ns，40 B |
| 空闲 | 4 | **131 ± 1 ns**，0 B | 206 ± 7 ns，40 B |
| 耗尽（每次调用都被拒绝） | 1 | **22.9 ± 0.1 ns**，0 B | 243 ± 12 ns，560 B |
| 耗尽（每次调用都被拒绝） | 4 | **164 ± 1 ns**，0 B | 1763 ± 60 ns，524 B |

- **resilience4cata 的大部分成本来自时钟。** 在这台机器上，`System.nanoTime()` 单线程 21 ns、四线程 163 ns（见上面的时间窗口一节）；限流器本身在单线程上只增加约 2–4 ns。拒绝只读不写，因此四个线程时，耗尽的限流器的成本恰好等于有竞争的时钟的成本。在 Linux 上，`nanoTime` 没有共享状态，这些数字应该会低得多；尚未测量。
- **拒绝便宜 10 倍且不分配内存**；Resilience4j 每次尝试都分配一个新的 `State`，每次被拒绝的调用约 520 B。
- **竞争：第一版在四线程时落败，658 ns 对 214 ns。** 每个被放行的调用都会写那唯一的共享 `tat`，而在 compare-and-set 中失败的调用者会立即重试，于是缓存行在核心之间来回弹跳。换用不同的原子操作（strong、weak、acquire）毫无变化；用 `onSpinWait` 自旋（一次或带指数退避）和 `Thread.yield()` 几乎没有帮助（565–665 ns 和 414 ns）。像 Resilience4j 那样在 compare-and-set 失败后 park 1 ns，把它降到了 **131 ns**（八线程时 351 ns，Resilience4j 为 523 ns）。成本转移到了竞争失败的调用者身上：在 Linux 上，平台线程最短的 park 大约是 50 µs 的定时器松弛（timer slack）。这只在被放行的调用到达速度快于缓存行在核心间移动的速度时才会发生，远高于限流器通常配置的任何速率。

## 异步方法，1 个线程（2026-10-24） :id=async-methods-1-thread-2026-10-24

`./gradlew :benchmark:jmh -Pjmh="AsyncBenchmark -prof gc"` — 源码：`benchmark/src/main/java/dev/resilience4cata/benchmark/AsyncBenchmark.java`。

只测成功路径：委托返回一个已经完成的 `CompletableFuture`，每个基准测试返回调用者拿到的 stage。Resilience4j 使用其 `decorateCompletionStage` 变体，设置相同；它的重试和 time limiter 各得到一个单线程的 `ScheduledExecutorService`。*组合*（Stack）在两个库中以相同顺序嵌套重试、熔断器、超时和舱壁隔离。熔断器、限流器、超时和组合这几行用 6 个 fork 重跑过，因为第一次运行噪声很大（resilience4cata 的熔断器 ±137 ns）。

| 策略 | resilience4cata | Resilience4j 2.4.0 |
|---|---:|---:|
| 熔断器 | **18.8 ± 0.5 ns**，48 B | 85.8 ± 3.7 ns，71 B |
| 重试 | **19.3 ± 1.6 ns**，48 B | 28.7 ± 1.4 ns，48 B |
| 舱壁隔离 | **28.1 ± 0.8 ns**，48 B | 33.1 ± 9.5 ns，48 B |
| 限流器 | **48.0 ± 1.6 ns**，48 B | 63.6 ± 1.3 ns，88 B |
| 超时 | **213 ± 19 ns**，200 B | 3551 ± 1772 ns，184 B |
| 组合（重试、熔断器、超时、舱壁隔离） | **344 ± 21 ns**，362 B | 3600 ± 2205 ns，352 B |

- **内存分配与 Resilience4j 大致相同**：每一层都返回一个新的 future（48 B）。异步不可能做到零分配；同步路径不受这项工作影响。
- **超时在两个库中都占主导。** 每次调用都在 `ScheduledThreadPoolExecutor` 上调度一个任务，并在 stage 完成时取消它：一把锁，外加一次堆插入和删除。resilience4cata 会立即移除被取消的任务（`setRemoveOnCancelPolicy`）。Resilience4j 的数字在不同 fork 之间差异很大（1.8–5.3 µs）；未调查。一个像同步 watchdog 那样不加锁的定时器应该能降低 resilience4cata 的 213 ns；尚未实施。
- 限流器这一行包含一次 `System.nanoTime()`（≈21 ns，见上文）；熔断器除非设置了 `slowCallDuration`，否则不读时钟。

## 定时器重写与异步舱壁等待（2026-10-24） :id=timer-rewrite-and-async-bulkhead-wait-2026-10-24

机器和设置相同。在异步定时器（`TimeoutTimer`）、同步超时协议和异步舱壁等待的并行工作合并之后运行，在空闲机器上逐个运行基准测试。

**异步超时。** `*TimeoutPending` 返回一个仍处于 pending 状态的 future，基准测试在调用后立即完成它，因此测量的是定时器的调度和取消；`baselinePending` 是不用任何库时的同样操作（14.5 ns，24 B）。这里 Resilience4j 得到一个 remove-on-cancel 的调度器。`*Timeout` 返回一个已经完成的 future：resilience4cata 能识别它并跳过定时器（它不可能超时）。

| 场景 | 线程数 | resilience4cata | Resilience4j 2.4.0 |
|---|---:|---:|---:|
| 待完成的 stage | 1 | **127 ± 10 ns**，192 B | 257 ± 11 ns，234 B |
| 待完成的 stage | 4 | **510 ± 35 ns**，192 B | 928 ± 60 ns，234 B |
| 已完成的 stage | 1 | **7.1 ± 0.2 ns**，24 B（原为 213 ns） | 3795 ± 3163 ns，181 B |
| 已完成的 stage | 4 | **11.2 ± 0.6 ns**，24 B | 3173 ± 1003 ns，180 B |

- 与 Resilience4j 的调度器相比，无锁定时器让一次带超时的异步调用成本减半，即使给 Resilience4j 设置了 remove-on-cancel 也是如此。四个线程时两者都要为共享状态付出代价：resilience4cata 的按线程 id 分条带的收件箱，以及结果 future 的完成。
- 行为变化：异步超时现在和同步超时一样基于滴答（绝不提前，最多晚约两个滴答，滴答 = 最短异步超时 / 16，限定在 1–50 ms 内），而之前 `ScheduledThreadPoolExecutor` 的精度在亚毫秒级。

**同步超时**（`TimeoutBenchmark`），去掉每次调用的一次 ThreadLocal 查找，并在调用结束时使用 acquire CAS 之后：

| 线程数 | 之前 | 之后 | Resilience4j 2.4.0 |
|---:|---:|---:|---:|
| 1 | 15.6 ns | **13.1 ± 0.1 ns** | 9039 ± 439 ns |
| 4 | 20.2 ns | **15.9 ± 0.7 ns** | 18423 ± 771 ns |

单线程上相对基线的开销从约 14.5 ns 降到 12 ns。只带 release 的 CAS 会更便宜，但会允许提前中断（见 `TimeoutPolicy.end` 中的注释），因此不采用。

**异步等待队列之后的舱壁隔离同步路径**（`BulkheadBenchmark`）：`maxWait > 0` 时，`exit()` 现在多做一次 volatile 读，以查看是否有异步调用者在排队。没有可测量的成本：*等待* 单线程 23.1 ± 0.05 ns（原为 23.2），四线程 442 ± 3 ns（原为 447）；*空闲* 9.2 ns 和 *已满* 2.2 ns，没有变化。

## 在 AWS 上并行运行（`infra/`） :id=parallel-runs-on-aws-infra

`infra/bench.sh <base-rev> <new-rev> [include-regex]` 在临时 EC2 机器上并行运行所有基准测试，并比较两个 git 版本。一次完整运行（150 个基准测试/线程数单元，283 次 JMH 运行）端到端约 20 分钟，而在一台机器上约需 3 小时，费用远低于 1 美元。

- **准备。** 每个版本都在一个全新的克隆中本地编译；其基准测试运行时 classpath 被打包并上传到每次运行专用的 S3 bucket，因此机器上只需安装一个 JDK（Amazon Corretto 21）并运行 `org.openjdk.jmh.Main`。Terraform（`infra/main.tf`）创建一个一次性的 VPC、bucket、仅限该 bucket 的实例角色以及机器；`bench.sh` 在结束时销毁一切，失败时也会销毁。
- **公平性。** 一个单元是一个基准测试方法在一种线程数下的运行。它的 base 和 new 运行在同一台机器上背靠背执行（轮流决定谁先跑），因此每一次 base/new 比较都在相同的硬件上进行。单元按耗时从长到短分配给负载最轻的机器（`infra/plan.py`）。
- **硬件。** `c7g.xlarge`：4 个 Graviton3 核心，没有 SMT，时钟固定（无睿频），这使得机器之间可以互换：每台机器还会运行一个校准基准测试（`BulkheadBenchmark.resilience4cataFree`，1 个线程），在 19 台机器上测得 20.45–20.47 ns（0.1% 的离散度）。JMH 设置沿用基准测试自身的设置（3 forks × 5 × 1 s 预热和测量，`-prof gc`）。
- **账户限制。** 该账户同一时间只允许 3 个 spot 实例（与其 96 vCPU 的 spot 配额分开计算）以及 64 个按需 vCPU，因此一次运行使用同一类型的 3 台 spot 机器和 16 台按需机器（`MACHINES`、`SPOT_MACHINES`）。
- Graviton 的数字不能与上面各节中 Apple Silicon 的数字比较；只在同一次运行内比较 base 和 new。

HTTP 负载测试有自己的驱动脚本和 Terraform 状态：`infra/loadtest.sh [variant...]` 构建 14 个服务（`./gradlew :loadtest:bundles`），为每个服务创建一个由三台按需机器组成的单元（`infra/loadtest/`，有自己的状态、VPC、bucket 和角色），在所有单元中并行运行 10 分钟的 k6 负载，按按需 vCPU 配额允许的最少批次进行，结束时销毁所有资源，失败或按 Ctrl+C 时也一样；随后用 AWS CLI 列出仍带有本次运行标签的资源（`cleanup.txt`）。`RATE`、`RAMP` 和 `SCALE` 设定负载，`PHASES=local,zero` 加上 `RATES` 则改为运行[廉价的受保护调用](#http-cheap-call)；`infra/loadtest/local.sh` 在一台机器上以更短的阶段运行同样的单元，作为演练。方法和结果：[HTTP 负载测试](#http-load-test)。

## MVP 完成：分类器、pipeline、事件、testkit（2026-10-24，AWS Graviton3） :id=mvp-completion-classifier-pipeline-events-testkit-2026-10-24-aws-graviton3

Base：commit `3bc496f`。New：分类器、编程式 `Pipeline`、事件和快照，以及 testkit（`PolicyEnvironment`）的合并工作。按上文所述用 `infra/bench.sh` 测量。第一次运行中发现的两个性能回退已修复并重新测量；表格展示的是最终数字。

**无回退检查**（resilience4cata，ns/op，同步路径全部 0 B/op）：

| 基准测试 | 线程数 | Base | New | 变化 |
|---|---:|---:|---:|---:|
| 重试，成功 | 1 | 1.4 ± 0.0 | 1.2 ± 0.1 | −11% |
| 重试，成功 | 4 | 1.3 ± 0.0 | 1.4 ± 0.1 | +3% |
| 重试，重试一次 | 1 | 7.3 ± 0.1 | 6.5 ± 0.1 | −11% |
| 重试，重试一次 | 4 | 7.3 ± 0.1 | 6.6 ± 0.1 | −10% |
| 重试，四个服务，重试一次 | 1 | 38.4 ± 0.1 | 38.8 ± 0.1 | +1% |
| 重试，四个服务，重试一次 | 4 | 39.2 ± 0.6 | 37.6 ± 1.2 | −4% |
| 熔断器，成功 | 1 | 1.9 ± 0.0 | 1.9 ± 0.0 | 0% |
| 熔断器，成功 | 4 | 1.9 ± 0.0 | 1.9 ± 0.0 | 0% |
| 熔断器，混合 | 1 | 17.5 ± 0.1 | 17.2 ± 0.0 | −2% |
| 熔断器，混合 | 4 | 282 ± 10 | 274 ± 29 | −3% |
| 熔断器（时间窗口），混合 | 4 | 126 ± 9 | 130 ± 10 | +3% |
| 限流器，空闲 | 1 | 42.2 ± 0.1 | 41.8 ± 0.1 | −1% |
| 限流器，空闲 | 4 | 188 ± 2 | 187 ± 2 | 0% |
| 限流器，耗尽 | 4 | 35.0 ± 0.3 | 34.7 ± 0.2 | −1% |
| 舱壁隔离，空闲 | 1 | 20.5 ± 0.0 | 20.5 ± 0.0 | 0% |
| 舱壁隔离，已满（拒绝） | 1 | 2.1 ± 0.1 | 2.3 ± 0.0 | **+12%** |
| 舱壁隔离，已满（拒绝） | 4 | 2.0 ± 0.0 | 2.3 ± 0.0 | **+15%** |
| 舱壁隔离，等待模式 | 1 | 18.9 ± 0.0 | 18.9 ± 0.0 | 0% |
| 舱壁隔离，等待模式 | 4 | 359 ± 36 | 338 ± 38 | −6% |
| 超时（同步） | 1 | 22.4 ± 0.2 | 22.2 ± 0.2 | −1% |
| 超时（同步） | 4 | 23.5 ± 0.3 | 23.5 ± 0.5 | 0% |
| 异步熔断器 | 1 | 24.4 ± 0.1 | 24.4 ± 0.1 | 0% |
| 异步重试 | 1 | 24.1 ± 0.1 | 24.1 ± 0.1 | 0% |
| 异步限流器 | 4 | 275 ± 1 | 273 ± 6 | −1% |
| 异步超时，待完成的 stage | 1 | 152 ± 17 | 152 ± 12 | 0% |
| 异步组合（五个策略） | 1 | 122 ± 0.3 | 122 ± 0.2 | 0% |

- **舱壁隔离的拒绝多花 0.3 ns**（在 Apple Silicon 上也测到了：2.06 → 2.36 ns）。已满的舱壁现在在返回 `false` 之前会检查 `final` 的事件监听器字段：这是拒绝事件的代价。成功路径上没有这样的检查。
- **已修复：有竞争的重试失败。** 第一次运行显示 *四个服务，重试一次* 在 4 线程下从 37 ns 变为 57 ± 22 ns，各 fork 分成约 40 ns 和 60–85 ns 两组。`RetryPolicy` 新增了第二个 `ClassValue`（用于分类器的判定），在没有分类器时从未被查询。每个 `ClassValue` 共享异常类那个小小的查找缓存，在某些 JVM 中多出来的这一个让查找发生冲突，退回到 `ClassValue` 较慢的路径，而该路径会写这个共享缓存。改为每个策略一个 `ClassValue`、返回三值判定，各 fork 恢复一致（39.2 → 37.6 ns）。
- **已修复：同步超时，单线程**（22.4 → 23.8 ns，复现了两次）。`TimeoutPolicy.end` 的超时分支因为事件调用而变大，这影响了 JIT 如何内联每次调用的方法。把该分支移到单独的方法中，使其回到 22.2 ns。
- 在第一次运行中，*舱壁隔离，等待模式* 在 4 线程下显示 366 → 452 ns；重复运行得到 359 → 338 ns，因此那个差异是 JVM 运行之间的噪声，而不是回退。

**在 Graviton3 上与 Resilience4j 2.4.0 对比**（新版本，ns/op 和 B/op）：

| 基准测试 | 线程数 | resilience4cata | Resilience4j |
|---|---:|---:|---:|
| 重试，成功 | 1 | **1.2 ns**，0 B | 22.9 ns，0 B |
| 重试，重试一次（Resilience4j 去掉其 `sleep(0)`） | 1 | **6.5 ns**，0 B | 61.6 ns，16 B |
| 熔断器，成功（Resilience4j：计数窗口，默认 `SYNCHRONIZED` 策略） | 1 | **1.9 ns**，0 B | 89.2 ns，0 B |
| 熔断器，成功 | 4 | **1.9 ns**，0 B | 832 ns，2 B |
| 熔断器，混合 | 4 | **274 ns**，0 B | 910 ns，2 B |
| 限流器，空闲 | 4 | **187 ns**，0 B | 275 ns，40 B |
| 限流器，耗尽 | 4 | **34.7 ns**，0 B | 1599 ns，505 B |
| 舱壁隔离，空闲 | 1 | 20.5 ns，0 B | 20.4 ns，0 B |
| 舱壁隔离，空闲 | 4 | **264 ns**，0 B | 432 ns，0 B |
| 舱壁隔离，已满 | 1 | **2.3 ns**，0 B | 139 ns，416 B |
| 超时（同步） | 1 | **22.2 ns**，0 B | 8842 ns，176 B |
| 异步超时，待完成的 stage | 1 | **152 ns**，192 B | 598 ns，240 B |
| 异步超时，待完成的 stage | 4 | **369 ns**，192 B | 1563 ns，234 B |

**分类器**（`ClassifierBenchmark`：受保护调用上的一个基于结果的分类器，所有调用都成功）：

| 基准测试 | 线程数 | resilience4cata | Resilience4j |
|---|---:|---:|---:|
| 熔断器，无分类器 | 1 | 2.1 ns，0 B | — |
| 熔断器 + 分类器 | 1 | **2.4 ns**，0 B | 102 ns，24 B（`recordResult`） |
| 熔断器 + 分类器 | 4 | **2.4 ns**，0 B | 902 ns，18 B |
| 重试 + 熔断器 + 分类器 | 1 | **2.7 ns**，0 B | 148 ns，104 B（`retryOnResult` + `recordResult`） |
| 重试 + 熔断器 + 分类器 | 4 | **2.8 ns**，0 B | 1274 ns，90 B |

在一次成功调用上，分类器每个策略约花费 0.3 ns：一次直接的、单态的 `classify` 调用。

**编程式 `Pipeline`**（`PipelineBenchmark`，ns/op；生成的代码和 pipeline 都分配 0 B）：

| 策略 | 线程数 | 生成的代码（注解） | `Pipeline` | Resilience4j |
|---|---:|---:|---:|---:|
| 重试 + 熔断器 | 1 | 2.3 | 2.9 | 175，288 B |
| 重试 + 熔断器 | 4 | 2.4 | 3.0 | 1647，830 B |
| 重试、熔断器、限流器、舱壁隔离 | 1 | 61.6 | 62.3 | 261，328 B |
| 重试、熔断器、限流器、舱壁隔离 | 4 | 318 | 294 | 1234，350 B |
| 全部六个策略 | 1 | 76.3 | 80.3 | — |
| 捕获变量的 lambda（重试 + 熔断器） | 1 | 2.4 | 2.8 | 190，336 B |

- 在这些组合上，pipeline 比生成的代码多约 0.5 ns，并且保持零分配，即使 lambda 每次调用都捕获一个参数也是如此（逃逸分析会消除它）。
- `pipelinePolluted`（同一个 pipeline，在另外五个 pipeline 经过 `Pipeline.execute` 运行之后）单线程测得 7.9 ns，未污染时为 2.9 ns：在有很多 pipeline 的应用中，`Pipeline` 内唯一的 `call.call()` 调用点会变成超多态（megamorphic）。生成的代码每个方法一个调用点，没有这项成本。
- Resilience4j 没有在调用者线程上执行的同步超时，因此六个策略那一行没有 Resilience4j 的数据。

## 注解类、泛型、配置覆盖、ticker 舱壁隔离（2026-10-24，AWS Graviton3） :id=annotated-classes-generics-config-overrides-ticker-bulkhead-2026-10-24-aws-graviton3

Base：commit `53a6651`。New：注解类（子类风格）、泛型方法和通配符异步 stage 上的 `@Fallback`、`onExhaustedResult` / 分类器失败时的 `GaveUp` / `Pipeline.run` 和异步 pipeline 降级、`config` 的按实例覆盖，以及同步舱壁隔离在手动 ticker 上的 `maxWait`。方法与上一节相同（`infra/bench.sh`，19 台 `c7g.xlarge`，160 个单元，329 次运行；校准 20.51–20.54 ns，0.1% 离散度）。

**无回退检查**（resilience4cata，ns/op，除非注明均为 1 个线程；同步路径全部 0 B/op）：

| 基准测试 | Base | New | 变化 |
|---|---:|---:|---:|
| 重试，成功 | 1.3 ± 0.0 | 1.3 ± 0.0 | +2% |
| 重试，重试一次 | 6.5 ± 0.0 | 6.5 ± 0.0 | +1% |
| 重试，四个服务，重试一次（4 线程） | 37.8 ± 0.9 | 37.7 ± 0.5 | 0% |
| 熔断器，成功 | 1.8 ± 0.0 | 1.9 ± 0.0 | +1% |
| 熔断器，混合 | 17.2 ± 0.0 | 17.2 ± 0.0 | 0% |
| 限流器，空闲 | 41.7 ± 0.1 | 41.7 ± 0.1 | 0% |
| 限流器，耗尽 | 34.2 ± 0.1 | 34.6 ± 0.1 | +1% |
| 舱壁隔离，空闲 | 20.5 ± 0.0 | 20.5 ± 0.0 | 0% |
| 舱壁隔离，已满 | 2.3 ± 0.0 | 2.3 ± 0.0 | −1% |
| 舱壁隔离，等待模式 | 18.9 ± 0.0 | 18.9 ± 0.0 | 0% |
| 重试 + 熔断器上的分类器 | 2.8 ± 0.0 | 2.7 ± 0.0 | −3% |
| 异步熔断器 | 24.4 ± 0.1 | 24.4 ± 0.1 | 0% |
| 异步超时，待完成的 stage | 149 ± 12 | 149 ± 12 | 0% |
| 异步组合（五个策略） | 122 ± 0.2 | 122 ± 0.2 | 0% |
| 超时（同步） | 22.1 ± 0.2 | 23.7 ± 0.1 | **+7%** |
| 超时（同步），4 线程 | 23.6 ± 0.2 | 23.4 ± 0.3 | −1% |

- 单线程下除同步超时外，一切都在 ±2% 之内。四线程下差异有正有负，都在误差范围内（例如 *舱壁隔离，空闲* 258 → 228 ± 32 ns，*熔断器，混合* 257 → 271 ± 22 ns）。
- **未解决：同步超时单线程 +1.5 ns。** 它是稳定的（6 个 fork：22.1–22.4 对 23.6–23.8 ns，用 `-XX:-TieredCompilation` 也是：22.3–22.5 对 23.6–23.8 ns），但它运行的代码没有变化：生成的 `TimedService$Resilient`、`TimeoutPolicy` 和 `Watchdog` 完全相同，策略解析后的状态完全相同，watchdog 的 `ThreadLocal` 在两个构建中都落在它的本位槽中。四线程下没有差异。上一节对同一数字的"修复"（把超时分支移出 `end`）可能是同一种布局效应朝另一方向的表现。下一步：在机器上用 `-prof perfasm`（需要 `perf` 和 `hsdis`）比较编译后的代码。
- 带分类器的重试层在 `classify` 外面多了一个 `try`/`catch`（用于分类器抛异常时的 `GaveUp`）；分类器基准测试显示没有成本。

**本轮新增**（ns/op，0 B/op）：

| 基准测试 | 线程数 | 结果 |
|---|---:|---:|
| 重试，成功：注解类（子类）对接口包装器 | 1 | **1.0** 对 1.2 |
| 重试，重试一次：注解类对接口包装器 | 1 | **5.6** 对 6.5 |
| 重试，重试一次：注解类对接口包装器 | 4 | **5.5** 对 6.6 |
| `Pipeline.run`（void 调用），重试 + 熔断器 | 1 | 3.0（`execute`：2.9） |

- 子类风格比包装器略快：覆盖方法直接调用 `super.method()`，而不是经过 `delegate` 字段，少一次加载和一次接口调用。
- `Pipeline.run` 的成本与 `execute` 相同，并且不分配内存。
- 按设计未测量：配置的按实例覆盖（在创建时解析一次）以及舱壁隔离的 ticker 模式（仅用于测试时钟；默认路径在 `tryAcquire` 失败后多读一个 `final` boolean，而 *舱壁隔离，等待模式* 没有变化）。

## 重试预算，0.3.0（2026-10-25，AWS Graviton3） :id=retry-budget-030-2026-10-25-aws-graviton3

Base：`6d82305`（0.2.0）。New：0.3.0 的合并内容（重试预算、Micrometer、OpenTelemetry 和 JUnit 模块、`onInstanceCreated`）。方法同上（`infra/bench.sh`，`c7g.xlarge`；校准 20.48–20.53 ns，0.2% 离散度）。所有同步路径保持 0 B/op。

**不带预算时无回退**（ns/op，1 / 4 线程）：

| 基准测试 | Base | New |
|---|---:|---:|
| `RetryBenchmark.resilience4cataSuccess` | 1.4 / 1.3 | 1.2 / 1.3 |
| `MultiTypeRetryBenchmark.resilience4cataSuccess` | 4.3 / 4.3 | 3.9 / 4.0 |
| `PipelineBenchmark.pipelineRetryCircuitBreaker` | 2.9 / 2.9 | 2.9 / 2.9 |
| `RetryBenchmark.resilience4cataRetryOnce` | 6.7 / 6.5 | 6.8 / 6.7 |
| `SubclassBenchmark.wrapperRetryOnce` | 6.6 / 6.5 | 6.8 / 6.8 |

被重试的调用多花 0.1–0.3 ns（失败路径上对预算的 null 检查）；成功调用不变。

**预算对每次调用的计数**（`RetryBudgetBenchmark`，`budgetPercent = 1000`，因此每次重试都被批准；ns/op，1 / 4 线程；不带预算时：成功 1.3 / 1.3，重试 6.9 / 7.1）：

| 调用如何计数 | 成功 | 重试一次 |
|---|---:|---:|
| 在线程自己的条带上做 compare-and-set 循环（`threadId & mask`） | 9.7 / 9.8 | 64 / 380 |
| 在哈希得到的条带上做一次原子加（`getAndAddRelease`，LDADD） | 12.0 / 12.0 | 73 / 400 |
| **在哈希得到的条带上普通的读后写（已发布）** | **3.5 / 3.6** | **62 / 301** |

两条经验。一次 compare-and-set，即使在一条没有其他线程写的缓存行上、没有竞争，在 Graviton3 上每次调用也要约 8 ns，而单指令的原子加更贵；因此发布的计数器改为有损的（共享一个条带并发生竞争的两个线程可能丢失一次调用，这只会降低预算）。另外，用线程 id 的低位选取条带，会把所有 JMH 工作线程放到同一个条带上（它们的 id 恰好是条带数的倍数）：compare-and-set 版本为此付出了竞争的代价（380 ns），而有损版本丢失了太多调用，以至于即使留了所需的十倍余量，预算仍然拒绝重试。先对 id 做混合（Fibonacci 哈希）修复了这两个问题。4 个线程时，被重试的调用主要耗在共享的重试计数器和时钟读取上，而这些只发生在失败路径上。

## 对冲请求与异步取消，0.4.0（2026-10-25，AWS Graviton3） :id=hedge-and-async-cancellation-040-2026-10-25-aws-graviton3

Base：`4fc079a`（0.3.0 加文档）。New：0.4.0 的合并内容（所有异步策略中的向下取消、`@Hedge`、生成的子类不再是 `final`）。方法同上（`infra/bench.sh`，`c7g.xlarge`；校准 20.51–20.54 ns）。

**异步取消。** 第一版在构造函数中用一次 release 存储把每个策略的 future 链接到其内层 stage。在 Graviton3 上，C2 把它编译成每个策略层额外两个全屏障（`dmb ish`），每个约 5 ns（异步熔断器 24.4 → 29.1 ns）；在 Apple Silicon 上同样的屏障在噪声范围内。普通存储就足够了（future 总是通过 happens-before 关系传递出去），并把成本降到每层约 0.5 ns（ns/op，1 / 4 线程；内存分配不变）：

| 基准测试 | Base | Release 存储 | 普通存储（已发布） |
|---|---:|---:|---:|
| `AsyncBenchmark.resilience4cataCircuitBreaker` | 24.4 / 24.9 | 29.1 / 29.9 | 24.9 / 25.6 |
| `AsyncBenchmark.resilience4cataRetry` | 24.1 / 24.6 | 28.9 / 29.5 | 24.7 / 25.3 |
| `AsyncBenchmark.resilience4cataBulkhead` | 41.8 / 392 | 46.2 / 503 | 42.8 / 418 |
| `AsyncBenchmark.resilience4cataRateLimiter` | 66.0 / 275 | 71.2 / 294 | 66.9 / 278 |
| `AsyncBenchmark.resilience4cataStack` | 121.5 / 573 | 139.3 / 554 | 123.5 / 558 |

同一改动中的一次重构还把舱壁隔离的异步回调移到了一个共享的辅助方法中；多出来的一层调用让 C2 无法内联组合路径，逃逸分析也不再消除其中一个对象（四策略组合从 200 B/op 变为 224 B/op）。内存分配门禁发现了它；回调已重新放回一个方法中。

**对冲请求**（新增，无 base；ns/op 和 B/op，1 / 4 线程）。Resilience4j 2.4.0 的 `resilience4j-hedge` 使用相同设置（调整见 `HedgeBenchmark` 的 Javadoc）：

| 基准测试 | resilience4cata | Resilience4j 2.4.0 | 手写 `CompletableFuture` |
|---|---:|---:|---:|
| 第一次尝试已经完成 | 9.4 / 9.7 ns，24 B | — | — |
| 第一次尝试在延迟之前胜出 | 154 / 267 ns，216 B | 3601 / 5577 ns，1561 B | 649 / 1968 ns，297 B |
| 同上，无对冲预算 | 150 / 268 ns，216 B | | |
| 对冲请求触发（1 ms 延迟；µs） | 2114 / 2116 µs | 1067 / 1070 µs | |

对冲请求触发时，耗时是延迟加上各库定时器的精度：我们的定时器以延迟的十六分之一（至少 1 ms）为滴答，最多晚约两个滴答触发，因此 1 ms 的延迟约在 2 ms 后发出对冲；Resilience4j 的调度 executor 准时触发，但把每个被取消的延迟都留在队列中，这正是其常见路径上大部分成本的来源。生成的子类去掉 `final` 后没有可测量的变化（`SubclassBenchmark` 在噪声范围内）。

## 自适应限流，0.6.0（2026-10-26，AWS Graviton3） :id=adaptive-limit-060-2026-10-26-aws-graviton3

Base：`67e1ebd`（0.5.0 加文档）。New：`@AdaptiveLimit` 的合并内容。方法同上（`infra/bench.sh`，`c7g.xlarge`，3 forks；在 19 台机器上校准 20.47–20.50 ns）。`AdaptiveLimitBenchmark` 是新增的，因此没有 base；ns/op 和 B/op，1 / 4 线程，所有线程使用同一个限流器（公平性调整见基准测试的 Javadoc：相同的上限、Netflix 默认的容差和窗口，以及 `minRttThreshold(0)`，使 Netflix 像 `@AdaptiveLimit` 一样记录每个样本）：

| 基准测试 | ns/op，1 / 4 线程 | B/op，1 / 4 线程 |
|---|---:|---:|
| `@AdaptiveLimit`（Gradient2，上限从未达到） | 86.3 / 380 | 0 / 0 |
| 同上，在已完成 stage 上的异步调用 | 108.7 / 565 | 48 / 48 |
| 同上，每次调用都被拒绝（上限已满） | 2.1 / 2.1 | 0 / 0 |
| 上限相同的固定 `@Bulkhead` | 20.5 / 284 | 0 / 0 |
| Netflix concurrency-limits 0.5.4，`SimpleLimiter` + 窗口化的 `Gradient2Limit` | 118.0 / 1087 | 40 / 95 |
| Netflix，每次调用都被拒绝 | 3.0 / 2.9 | 0 / 0 |

- **与固定舱壁隔离的差别在于时钟。** 自适应限流必须为每次调用计时，因此要读两次 `System.nanoTime()`。在这台机器上一次读取约 33 ns（耗尽的限流器读一次时钟、几乎不做别的事，耗时 34.6 ns），因此两次读取解释了单线程上 `@AdaptiveLimit` 与 `@Bulkhead` 之间的 66 ns；限流器自身的工作（槽位、写到本线程条带上的样本、窗口检查）在这个噪声之内。
- **与 Netflix 的限流器相比：** 单线程快 27%，四线程快 2.9 倍，并且不分配内存。Netflix 每次调用都分配 `Optional` 和监听器，其窗口化样本由所有线程共享；而 `@AdaptiveLimit` 把每个样本写到调用线程的条带上，只让结束窗口的那个线程读取所有样本。
- **拒绝只读不写：** 无论线程数多少都是 2.1 ns。

套件的其余部分没有变化，只有 `Pipeline` 例外：未配置 `adaptiveLimit` 的 pipeline 现在每次调用多检查一个 null 字段，+0.2 ns（`pipelineRetryCircuitBreaker` 3.0 → 3.2 ns；生成的代码不变）。第一次运行中有四个 4 线程基准测试变化了 15–48%（`CircuitBreakerBenchmark.resilience4cataMixed`、`PipelineBenchmark.pipelineFour`、`BulkheadBenchmark.resilience4cataWaiting`、`HedgeBenchmark.resilience4cataPending`），尽管它们的代码没有改变；每个用 6 个 fork 重跑后，base 与 new 的范围完全重叠（−7% 到 +5%），因此它们是噪声。

## Reactor 支持与异步限流器，0.11.0（2026-10-27，AWS Graviton3） :id=reactor-support-and-the-async-rate-limiter-0110-2026-10-27-aws-graviton3

Base：`9a26494`（0.10.0 加文档）。New：`resilience4cata-reactor`，以及不再 park 的异步限流器。方法同上（`infra/bench.sh`，`c7g.xlarge`，3 forks；在 19 台机器上校准 20.45–20.48 ns）。

**`Mono` 方法与 resilience4j-reactor 2.4.0 对比。** `ReactorBenchmark` 是新增的，因此没有 base。每个基准测试构建受保护的 `Mono` 并订阅它；Resilience4j 使用其 Reactor 操作符配合 `transformDeferred`，以及 `AsyncBenchmark` 的设置（公平性说明见基准测试的 Javadoc）。数据源是 `Mono.just`（订阅时值已存在），对于 `*Pending` 则是一个在订阅后立即填充的 `Sinks.One`，使每一层都要等待。ns/op 和 B/op，1 / 4 线程；字节数取典型 fork（见下面的说明）：

| 基准测试 | resilience4cata，ns/op | Resilience4j，ns/op | resilience4cata，B/op | Resilience4j，B/op |
|---|---:|---:|---:|---:|
| 无策略（`baseline`） | 52.4 / 53.1 | — | 88 | — |
| 熔断器 | **130.2 / 118.8** | 246.4 / 1378.7 | 200 | 248 |
| 重试，第一次尝试成功 | **127.8 / 139.0** | 726.2 / 734.1 | 200 | 1000 |
| 超时 | **105.2 / 105.3** | 3165.5 / 6229.7 | 176 | 1344 |
| 舱壁隔离 | **144.1 / 621.7** | 157.5 / 683.7 | 200 | 200 |
| 限流器 | **166.5 / 351.6** | 184.2 / 659.3 | 200 | 240 / 195 |
| 重试 + 熔断器 + 超时 + 舱壁隔离 | **227.3 / 587.7** | 4337.8 / 5598.1 | 368 | 2624 |
| 同一组合，`MonoPipelineOperator` | 251.0 / 606.2 | （同样的 Resilience4j 组合） | 448 | — |
| 无策略，pending（`baselinePending`） | 152.7 / 154.3 | — | 168 | — |
| 超时，pending | **441.0 / 560.5** | 3725.1 / 6332.8 | 480 | 1787 |
| 组合，pending | **703.1 / 935.5** | 4394.8 / 6513.9 | 912 | 2704 |

- **每一组对比都更快，单线程和四线程都是。** 差距：从 1.9 倍（熔断器，单线程）到 11.6 倍（熔断器，四线程），重试 5.7 倍，组合在单线程上 19 倍。舱壁隔离最接近：单线程快 9%，四线程在误差范围内（621.7 ± 107.6 对 683.7 ± 38.0），两者都要为一个共享计数器付出代价。
- **超时：** 订阅时就已存在的值不可能错过截止时间，因此 `@Timeout` 不会为它启动定时器（105 ns）；Resilience4j 的 `TimeLimiterOperator` 就是 `Mono.timeout`，每次订阅都会在 Reactor 的 parallel 调度器上调度一个任务。值处于 pending 时两者都会启动定时器，resilience4cata 仍快 8.4 倍（单线程）和 11.3 倍（四线程）。
- **订阅本身 88 B 之外的每次调用字节数：** 包在常量 `Mono` 外的一个策略花费 112 B（方法的 `Mono` 及其 lambda、递送值的订阅、调用的 lambda、策略的 future、常量的已完成 future）；它的值不需订阅即可读取，Reactor 自己的操作符也是这样做的。这些对象在某些 fork 中被标量替换，在另一些中则没有：同一个基准测试在一个 fork 中测得 200 B，在另一个中测得 224–280 B，因此内存分配门禁的预算取最高的 fork，而不是这些典型值。

**异步限流器不再 park。** `RateLimiterPolicy.reserve` 过去在其 `tat` 上的 CAS 失败后会 park 1 ns，与同步的 `tryAcquire` 一样。异步调用者可能是事件循环线程，绝不能 park，BlockHound 也报告了这一点（examples 中的 `MonoBlockHoundTest`），因此 `reserve` 现在立即重试 CAS（`Thread.onSpinWait()` 也会被 BlockHound 报告）。`AsyncBenchmark.resilience4cataRateLimiter`，base → new：单线程 67.1 → 66.9 ns，四线程 277.7 ± 0.6 → 297.2 ± 28.1 ns（+7%）；两者都是 48 B。测量的其他 `AsyncBenchmark` 方法没有变化（熔断器 25.0 → 24.9 / 25.6 → 25.6，组合 123.6 → 123.4 / 589.0 → 558.0）。在 Apple M1 上（JDK 21，4 forks），同样的改动在竞争下代价大得多，四线程时 264.5 ± 52.2 → 661.0 ± 29.0 ns，那里 park 也让失败者远离了 macOS 上有竞争的 `System.nanoTime()`；指数式 `onSpinWait` 退避（最多 64 次自旋）在那里测得同样的 659.9 ± 16.0 ns，因此被否决。同步路径仍然会 park。

## Flux 方法与已完成的 stage，0.11.0（2026-10-29，AWS Graviton3） :id=flux-and-done-stages

Base：`4649484`（这次调优之前的 `Flux` 支持）。New：`53cba0a`：没有超时的尝试中，元素原样交给订阅者；超时在监听时使用更便宜的序列化器；没有重试或降级时不设尝试边界；仲裁器（arbiter）的快速路径；以及熔断器、舱壁隔离、限流器和自适应限流的"已完成"捷径。方法同上（`infra/bench.sh`，`c7g.xlarge`，3 forks；在 19 台机器上校准 20.51–20.54 ns）。

**`Flux` 方法与 resilience4j-reactor 2.4.0 对比。** `FluxBenchmark` 是新增的，因此没有 base。每个基准测试构建受保护的 `Flux` 并订阅，每个元素都到达一个 `Blackhole`；一次操作是一整个流。Resilience4j 使用其 Reactor 操作符配合 `transformDeferred` 以及 `ReactorBenchmark` 的设置；在 `Flux` 上它的 time limiter 是 `flux.timeout`，一个每个元素都会重启的截止时间，与 `@Timeout` 相同（公平性说明见基准测试的 Javadoc）。除非注明，订阅时就有十个元素；`pending`：订阅后立即发出十个元素，使每一层都要等待，两种超时都会启动定时器；`1000 elements`：订阅时就有一千个元素。ns/op 为 1 / 4 线程，B/op 为单线程上的典型 fork：

| 基准测试 | resilience4cata，ns/op | Resilience4j，ns/op | resilience4cata，B/op | Resilience4j，B/op |
|---|---:|---:|---:|---:|
| 无策略（`baseline`） | 56.0 / 57.3 | — | 96 | — |
| 熔断器 | **195.1 / 189.3** | 272.3 / 1322.0 | 283 | 216 |
| 重试，第一次尝试成功 | **270.3 / 215.8** | 1196.8 / 1257.1 | 392 | 1024 |
| 超时 | **680.5 / 688.4** | 28896.1 / 63439.9 | 384 | 3983 |
| 舱壁隔离 | **212.3** / 754.9 | 244.6 / **697.2** | 288 | 219 |
| 限流器 | 240.1 / **354.1** | **234.3** / 885.4 | 283 | 248 |
| 重试 + 熔断器 + 超时 + 舱壁隔离 | **788.8 / 984.3** | 30583.2 / 63403.4 | 616 | 5104 |
| 同一组合，`FluxPipelineOperator` | 824.4 / 1040.0 | （同样的 Resilience4j 组合） | 752 | — |
| 无策略，pending（`baselinePending`） | 1088.3 / 1004.5 | — | 1248 | — |
| 超时，pending | **1842.8 / 2135.3** | 30396.9 / 50648.3 | 1656 | 5390 |
| 组合，pending | **2157.6 / 2703.1** | 31580.6 / 55194.6 | 2224 | 6264 |
| 无策略，1000 个元素（`baselineLong`） | 1043.2 / 1042.6 | — | 96 | — |
| 超时，1000 个元素 | **45057.8 / 45107.2** | 2632248.7 / 5172988.8 | 384 | 241529 |
| 组合，1000 个元素 | **46189.5 / 46545.0** | 2822600.4 / 5586559.5 | 579 | 242903 |

- **差距在超时上：** Reactor 的 `flux.timeout` 为每个元素在 parallel 调度器上调度一个任务（这里每个元素约 2.6 µs 和 240 B）；`@Timeout` 每个元素读一次时钟、写一个字段，不移动定时器（每个元素约 44 ns，0 B），因此一千个元素耗时 45 µs，对比 2.6 ms。十个元素时：单线程 42 倍，四线程 92 倍；组合 39 倍和 64 倍。
- **熔断器**单线程快 1.4 倍，四线程快 7 倍，那里 Resilience4j 的熔断器发生竞争。**重试**快 4.4 倍和 5.8 倍：Resilience4j 的 `RetryOperator` 每次订阅都要构建一个重试上下文和重新订阅的机制。
- **有两种情况在误差范围内：** 四线程的舱壁隔离（754.9 ± 36.7 对 697.2 ± 41.8，两者都要为一个共享计数器付出代价，和 `Mono` 方法一样），以及单线程的限流器（240.1 ± 9.7 对 234.3 ± 0.9）。单线程的舱壁隔离和四线程的限流器更快（1.2 倍和 2.5 倍）。
- **字节数：** 一个受保护的流会分配其 `Flux`、调用的订阅、尝试及其订阅者，以及各层的 lambda，订阅之外约 190 B，每个流一次；它的元素不分配内存。对于单个熔断器、舱壁隔离或限流器，Resilience4j 分配得更少（各一个订阅者），但一旦涉及重试或超时就多得多。

**调优，在进行时于 Apple M1 上测量（JDK 21，2 forks，十个元素）：** 第一版在单个策略上落败（熔断器 428 ns 对 148 ns）。每个元素两次 CAS 来将元素与结束信号串行化，每个元素约花费 8.5 ns；替代它们的 store-buffering 配对约 7–11 ns（在 volatile 写之后的 volatile 读要等待 store buffer），因此没有超时的尝试的元素（其结束只可能来自它自己的流）完全跳过它（在那里熔断器 217 → 146 ns）。"已完成"捷径以及在没有重试时跳过的边界拿下了剩下的部分。

**现有基准测试中的"已完成"捷径**，base → new，ns/op 1 / 4 线程（单线程上的字节数）：

| 基准测试 | Base | New |
|---|---:|---:|
| `AsyncBenchmark` 熔断器 | 24.9 / 25.5（48 B） | **9.7 / 9.2**（24 B） |
| `AsyncBenchmark` 舱壁隔离 | 42.7 / 396.1（48 B） | **28.4 / 312.1**（24 B） |
| `AsyncBenchmark` 限流器 | 67.1 / 283.8（48 B） | **52.5** / 289.6（24 B） |
| `AsyncBenchmark` 组合 | 123.4 / 586.2（200 B） | **91.2 / 474.5**（152 B） |
| `AdaptiveLimitBenchmark` 异步 | 108.6 / 505.1（48 B） | **94.7** / 499.8（24 B） |
| `ReactorBenchmark` 熔断器 | 129.3 / 121.7 | **105.7 / 105.3**（176 B） |
| `ReactorBenchmark` 舱壁隔离 | 140.8 / 514.5 | **126.4** / 525.3（176 B） |
| `ReactorBenchmark` 限流器 | 166.7 / 360.7 | **146.5** / 377.6（176 B） |
| `ReactorBenchmark` 组合 | 228.5 / 567.4 | **201.4 / 540.8**（376 B） |

调用返回时已经完成的 stage（缓存的值、`Mono.just`、在订阅期间就已结束的流）现在会立即被记录，并以一个已完成的副本作答，就像超时早已做的那样，而不再使用链接的 future、lambda 以及 `whenComplete` 的依赖 future。重试、超时、对冲请求、pending 的 stage 以及所有同步路径的变化都没有超出误差（`PipelineBenchmark`、`HedgeBenchmark`、`AsyncBenchmark.resilience4cataRetry`/`Timeout*`、`ReactorBenchmark.*Pending`：都在 ±9% 之内，全部落在误差范围内）。`ReactorBenchmark` 中 Resilience4j 的数字也没有变化（熔断器 243.3 / 1290.7，组合 4318.7 / 6671.2），因此与 resilience4j-reactor 相比，`Mono` 熔断器现在单线程快 2.3 倍，四线程快 12.3 倍。

## 框架 bean 与全面对比，0.13.0（2026-11-01，AWS Graviton3） :id=frameworks

每个基准测试对比每个竞品，外加三个新的基准测试，调用框架交给应用的 bean：`SpringBenchmark`（Spring Boot 4.1.2，resilience4j-spring-boot4 2.4.0 的切面）、`MicronautBenchmark`（Micronaut 5.2.2 运行在 JDK 25 上，resilience4j-micronaut 2.4.0 的拦截器以及 Micronaut 自己的 `@Retryable`/`@CircuitBreaker`）和 `QuarkusBenchmark`（Quarkus 3.40.1，SmallRye Fault Tolerance 的注解，以及在 bean 中构建的 Resilience4j 装饰器）。resilience4cata 的 bean 是各集成创建的生成子类。New：`f6e9097`。方法同上（`infra/bench.sh`，`c7g.xlarge`，3 forks；在 19 台和 10 台机器上校准 20.48–20.53 ns，两次运行）。设置与核心基准测试相同（重试 3 次尝试、无延迟，熔断器计数窗口 100，舱壁隔离 1000、不等待，永不耗尽的限流器，超时 1 s）；每个 setup 都会检查每个 Resilience4j 实例确实参与了调用，因此缺失的拦截器不会被误认为很快（公平性说明见各基准测试的 Javadoc）。在每个框架中，普通 bean 的成本为 0.5–1.6 ns。

**框架 bean**，ns/op 1 / 4 线程，与该框架中最快的竞品对比（单线程上的 B/op：resilience4cata 在每一行都分配 0 B）：

| 调用 | Spring：resilience4cata | Spring：Resilience4j | Micronaut：resilience4cata | Micronaut：最快的竞品 | Quarkus：resilience4cata | Quarkus：最快的竞品 |
|---|---:|---:|---:|---:|---:|---:|
| 重试，第一次尝试成功 | **1.1 / 1.1** | 1346.0 / 1530.9 | **1.1 / 1.0** | 104.8 / 100.4 (R4j) | **1.1 / 1.1** | 22.9 / 51.5 (R4j) |
| 重试，失败一次 | **6.1 / 6.7** | 5068.3 / 6007.2 | **10.2 / 9.3** | 959.5 / 1758.8 (R4j / Micronaut) | **6.2 / 6.3** | 471.3 / 568.4 (R4j) |
| 熔断器 | **1.5 / 1.4** | 1737.0 / 2142.5 | **1.5 / 1.5** | 304.5 / 1500.7 (R4j) | **1.5 / 1.5** | 101.6 / 897.6 (R4j) |
| 打开的熔断器 | **2.3 / 2.3** | 4174.2 / 4444.6 | **2.3 / 2.3** | 1127.4 / 1316.6 (R4j) | **2.3 / 2.3** | 355.9 / 452.7 (R4j) |
| 舱壁隔离 | **20.4 / 280.4** | 1687.7 / 4411.2 | **20.7 / 279.9** | 490.2 / 2797.8 (R4j) | 20.4 / **270.2** | 20.3 / 460.8 (R4j) |
| 限流器 | **42.0 / 184.4** | 1481.8 / 3956.2 | **42.0 / 181.7** | 141.9 / 629.8 (R4j) | **42.0 / 180.6** | 66.7 / 270.2 (R4j) |
| 超时，同步 | — | — | — | — | **24.2 / 23.2** | 1510.2 / 2246.9 (FT) |
| 超时，已完成的 future | **3.7 / 3.7** | 3632.2 / 8404.7 | **4.2 / 4.2** | 27816.7 / 17510.6 (R4j) | **3.7 / 3.7** | 444.1 / 1194.5 (R4j) |
| 重试 + 熔断器 + 限流器 + 舱壁隔离 | **62.1 / 289.6** | 6104.4 / 8317.4 | **62.1 / 268.2** | 1117.9 / 3474.8 (R4j) | **62.0 / 329.3** | 217.2 / 1067.9 (R4j) |

- **Spring：** resilience4j-spring-boot4 的切面每次调用花费 1.3–6 µs 和 1.6–6.3 KB：它们的切点是动态的，匹配时每次调用都要按名称加载一个类（`Class.forName`）。resilience4cata 的子类就是一个普通的覆盖方法，因此一个 Spring bean 的成本就是策略在核心基准测试中的成本。
- **Micronaut：** resilience4j-micronaut 的拦截器花费 100 ns–1.1 µs；Micronaut 自己的 `@Retryable` 和 `@CircuitBreaker` 花费 1.0–1.8 µs 和 2.3–3.6 KB（`micronautRetry`、`micronautCircuitBreaker`）。经由拦截器的 Resilience4j 超时在不同 fork 之间波动很大（27.8 ± 23.1 µs）。
- **Quarkus：** Fault Tolerance 的拦截器每次调用花费 0.3–1.9 µs 和 0.6–2.2 KB；Resilience4j 的装饰器在一个完全没有拦截器的 bean 中手工调用，在除同步超时（Resilience4j 没有）之外的每一行都是最快的竞品。它的舱壁隔离（两个原子操作，和我们一样）在单线程上打平：20.3 ± 0.0 对 20.4 ± 0.1。

**其他基准测试**，与上面各节相同的行，重新与最快的 Resilience4j 变体（`LockFree`、`Synchronized`、`NoSleep`）或 Netflix 的限流器对比：本次运行和框架基准测试中共 156 个可比较的情况，赢了 150 个。其余六个是单线程的 Quarkus 舱壁隔离（见上文）和下面五个；允许等待的舱壁隔离在单线程上险胜、在四线程上打平，因此也列出：

| 基准测试 | resilience4cata | 最快的竞品 | 原因 |
|---|---:|---:|---|
| `HedgeBenchmark` 对冲请求触发（1 ms 延迟），1 / 4 线程 | 2114.7 / 2116.6 | **1067.6 / 1069.4** | `TimeoutTimer` 的粗粒度滴答：绝不提前，最多晚约 2 个滴答，因此 1 ms 的对冲请求在约 2 ms 后开始 |
| `BulkheadBenchmark` 空闲槽位，1 线程 | 20.5 ± 0.0 | **20.4 ± 0.0** | 两者都是两个原子操作：硬件的下限 |
| `BulkheadBenchmark` 允许等待，1 / 4 线程 | **18.9** / 427.0 ± 85.1 | 20.4 / 445.6 ± 52.6 | 四线程时打平 |
| `FluxBenchmark` 舱壁隔离，4 线程 | 740.4 ± 83.9 | 688.2 ± 38.6 | 在误差范围内（309 B 对 203 B） |
| `FluxBenchmark` 限流器，1 线程 | 256.6 ± 22.9 | 234.2 ± 1.0 | 在误差范围内（296 B 对 248 B） |

## 准时的对冲延迟（2026-11-01，AWS Graviton3） :id=hedge-precision

Base：`04e045e`（main）。New：`7c9f25f`：对冲请求的延迟进入 `TimeoutTimer` 的一条精确通道；调用者传入它的开始时间（一次时钟读取），截止时间是 `start + delay`，定时器线程在最早的此类截止时间醒来，而不只是在下一个滴答。方法同上（`infra/bench.sh`，`c7g.xlarge`；三次运行，后两次用 6 forks；校准 20.49–20.54 ns）。ns/op 1 / 4 线程（触发的对冲请求为 µs）：

| 基准测试 | Base | New | Resilience4j |
|---|---:|---:|---:|
| 对冲请求触发（1 ms 延迟），µs | 2113.5 / 2116.8 | **1059.6 / 1067.7** | 1067.3 / 1070.5 |
| 第一次尝试仍在运行，调用返回 | 149.9 / 280.3 | 179.4 / 259.1 | 3667.7 / 5441.8 |
| 同上，无预算 | 152.4 / 256.7 | 180.1 / 268.7 | — |
| 第一次尝试已经完成 | 9.4 / 9.7 | 9.5 / 9.7 | — |

- **触发的对冲请求**过去最多会晚两个定时器滴答才开始：在 1 ms 延迟下滴答为 1 ms，定时器在调用后最多一个滴答才取到该条目，然后再等待完整的延迟，因此在这个闭环中每次调用两者都要付出（2.1 ms）。现在它在延迟加上线程唤醒时间时触发，与 Resilience4j 的 `ScheduledThreadPoolExecutor` 相同：单线程快 0.7%，四线程快 0.3%（在那里属于误差范围内）。两个库都不可能更低：两者都要等待延迟和操作系统的唤醒。
- **代价是一次时钟读取**，发生在调用返回时第一次尝试仍在运行的情况下，单线程约 29 ns（四线程时变化在误差范围内）。已经完成的尝试不读时钟。仍比 `resilience4j-hedge` 快约 20 倍。
- **异步超时没有变化**（`AsyncBenchmark.resilience4cataTimeout*`、`TimeoutBenchmark`、`ReactorBenchmark` 和 `FluxBenchmark` 的超时：都在 ±5% 之内）。第一版通过反转每个收件箱来按从旧到新的顺序取出条目，这让定时器线程把每个收件箱遍历两遍：四线程下的 `AsyncBenchmark.resilience4cataTimeoutPending` 在两次运行中从 436 ns 变为 514 ns，因为定时器线程与基准测试的线程共享这四个核心。现在只有精确条目会被重新排序，普通条目像以前一样一遍取完（455.0 ± 61.1 → 437.1 ± 36.7）。

## Flux 流：每次尝试少一个对象，每层不再复制（2026-11-01，AWS Graviton3） :id=flux-ended

Base：`04e045e`（main）。New：`b6d6ac4`：一个 `Flux` 尝试就是它自己的订阅者（一个对象而不是两个），并且在订阅期间就已结束的流以一个共享、不可变的 stage（`Elements.ended()`）穿过每一个策略层，而不是每层一个已完成的副本；超时、`Pipeline` 和尝试边界都能识别它。方法同上（`infra/bench.sh`，`c7g.xlarge`，在 19 台机器上 3 forks；舱壁隔离、限流器和 resilience4j 的行再次用 6 forks 运行，表中显示的就是这些结果；校准 20.47–20.53 ns）。ns/op 1 / 4 线程，B/op 为单线程上的典型 fork：

| `FluxBenchmark` | Base | New | Base B/op | New B/op | Resilience4j |
|---|---:|---:|---:|---:|---:|
| 熔断器 | 189.2 / 204.0 | **182.8 / 200.5** | 288 | 264 | 272.2 / 1401.7 |
| 舱壁隔离 | 211.1 / 762.2 | **194.6 / 702.8** | 288 | 264 | 267.7 / 721.0 |
| 限流器 | 239.8 / 376.7 | **222.5 / 348.2** | 283 | 264 | 229.2 / 843.0 |
| 重试，第一次尝试成功 | 249.7 / 232.3 | 252.8 / 222.7 | 392 | 392 | 1202.0 / 1277.3 |
| 超时 | 676.9 / 683.9 | **665.7 / 666.2** | 384 | 360 | 29051.8 / 63827.3 |
| 重试 + 熔断器 + 超时 + 舱壁隔离 | 787.8 / 1023.1 | **751.3 / 928.8** | 616 | 512 | 31170.0 / 61439.4 |
| 同一组合，`FluxPipelineOperator` | 822.6 / 1047.2 | **778.6 / 975.3** | 752 | 648 | — |

- [全面对比](#frameworks)中**处于误差范围内的两个 `Flux` 情况**现在领先了：单线程限流器领先 3%（Resilience4j 的各 fork 测得 234 ns，只有一个是 205 ns），四线程舱壁隔离领先 2.5%，仍在双方误差范围内（我们的 fork 592–804 ns，Resilience4j 的 695–742 ns：两者都在竞争下为一个共享计数器付出代价，和 `Mono` 方法一样）。单线程的舱壁隔离快 1.4 倍。
- **字节数**：每个单一策略每个流少 24 B，组合少 104 B。对于一个熔断器、舱壁隔离或限流器，一个流仍比 resilience4j-reactor 的操作符多分配 27–48 B（它的 `Flux`、调用的订阅、尝试以及各层的 lambda，对比一个操作符订阅者），而一旦涉及重试或超时就少得多。
- **未变化：** pending 流和长流、重试（它的尝试对已结束的流本来就跳过边界），以及 `ReactorBenchmark`（`Mono`）和 `AsyncBenchmark` 的每一行，都在误差范围内。第一次运行显示四线程的 `Flux` 限流器慢 10%、`Mono` 重试最多慢 10%，各自来自一两个慢的 fork；用六个 fork 时两者分别快 8% 和没有变化。四线程的同步自适应限流（`AdaptiveLimitBenchmark.resilience4cata`，本次改动未触及的代码）在那次运行中测得 +40%，用六个 fork 时 +6%（342.3 ± 43.6 → 364.2 ± 45.2），而它旁边的普通舱壁隔离变化了 −12%：那里的四线程行在不同运行之间就是有这么大的波动。

## 使用无等待舱壁隔离原子操作的等待舱壁隔离（2026-11-01，AWS Graviton3） :id=bulkhead-semaphore

Base：`410a649`（main）。New：`6395eb1`：在 `maxWait > 0` 时，舱壁隔离过去使用 `java.util.concurrent.Semaphore`，其 `tryAcquire` 和 `release` 是在 AQS 状态上的全屏障 compare-and-set 循环；现在它使用 `BulkheadSemaphore`，其许可是一个带填充的计数器，通过一次 opaque 读和一次 acquire compare-and-set 获取，与不等待时相同，而 `AbstractQueuedSynchronizer` 只负责让等待的线程排队和 park。释放是一次 volatile 加，随后唤醒队列。方法同上（`infra/bench.sh`，`c7g.xlarge`，在 8 台机器上 6 forks；校准 20.48–20.51 ns）。ns/op 1 / 4 线程：

| 基准测试 | Base | New | Resilience4j |
|---|---:|---:|---:|
| `BulkheadBenchmark`，允许等待 | 18.9 / 385.1 | **18.6 / 209.7** | 20.1 / 475.4 |
| `BulkheadBenchmark`，不等待（代码未变） | 20.5 / 263.9 | 20.5 / 257.4 | 20.0 / 430.4 |
| `AsyncBenchmark` 舱壁隔离（不等待） | 28.4 / 321.2 | 28.5 / 329.2 | 40.9 / 590.3 |
| `QuarkusBenchmark` 舱壁隔离（不等待） | 20.4 / 275.0 | 20.4 / 278.7 | 20.3 / 467.3 |

- **四线程时，等待舱壁隔离比之前快 1.8 倍**，比 Resilience4j 的 `SemaphoreBulkhead` 快 2.3 倍，而之前两者打平（都在一个共享状态上使用 AQS 的全屏障原子操作）。
- **等待舱壁隔离现在比不等待的更快**（18.6 对 20.5 ns，210 对 257 ns），尽管两者获取槽位的方式相同。剩下的唯一区别是归还的方式：等待版本用 volatile `getAndAdd`，不等待版本用 `getAndAddRelease`。
- 字节数不变（同步 0 B）。不等待的舱壁隔离没有变化，在误差范围内。

## 用 volatile 加归还槽位（2026-11-01，AWS Graviton3） :id=release-counters

不等待的舱壁隔离和自适应限流过去用 `getAndAddRelease` 归还槽位，这是在那里正确的最弱原子操作；现在它们使用 volatile `getAndAdd`（`95aa67a`）。更强的原子操作测得更快。这来自[等待舱壁隔离](#bulkhead-semaphore)的发现：它的释放是一次 volatile 加，而它已经变得比不等待的舱壁隔离更快。release 变体在 Graviton3 上为何更慢，没有得到证实。两次运行（`infra/bench.sh`，`c7g.xlarge`，6 forks）：异步、`Mono`、`Flux` 和框架各行在 8 台按需机器上对比 `a0139b2`；同步、自适应限流和 `Pipeline` 各行来自一次 base 为 `410a649` 的运行，其代码与 `a0139b2` 的区别只在 `Flux` 和异步捷径上，这些行用不到。校准基准测试就是这个舱壁隔离，因此它现在测得 17.3 ns 而不是 20.5。ns/op 1 / 4 线程：

| 基准测试 | Base | New | Resilience4j |
|---|---:|---:|---:|
| `BulkheadBenchmark`，不等待 | 20.5 / 259.0 | **17.3 / 195.5** | 20.4 / 347.6–450.3 |
| `QuarkusBenchmark` 舱壁隔离 | 20.4 / 264.1 | **17.2 / 198.6** | 20.3 / 381.4–467.5 |
| `SpringBenchmark` 舱壁隔离 | 20.4 / 278.8 | **17.2 / 197.4** | 1696.8 / 3934.1 |
| `MicronautBenchmark` 舱壁隔离 | 20.8 / 276.5 | **17.3 / 264.3** | 496.2 / 2760.2 |
| `FluxBenchmark` 舱壁隔离 | 195.2 / 737.4 | **191.3 / 537.5** | 257.2 / 729.3 |
| `ReactorBenchmark` 舱壁隔离 | 126.3 / 518.2 | **122.8 / 464.3** | 157.2 / 686.0 |
| `AsyncBenchmark` 舱壁隔离 | 28.4 / 346.0 | **25.4** / 359.5 | 40.9 / 510.5 |
| `AsyncBenchmark` 组合 | 91.8 / 410.6 | **87.8 / 343.5** | 990.9 / 1766.5 |
| `AdaptiveLimitBenchmark` 同步 | 86.1 / 345.3 | **83.2 / 289.8** | 118.0 / 1068.6 (Netflix) |
| `AdaptiveLimitBenchmark` 异步 | 94.7 / 441.9 | **92.2 / 369.5** | — |
| `PipelineBenchmark` 四个策略，生成的代码 | 62.2 / 339.3 | **59.7 / 268.1** | 259.7 / 1253.0 |

- **最后两个打平的情况现在都赢了**：单线程上有空闲槽位的舱壁隔离，直接调用（17.3 对 20.4 ns）和在 Quarkus 中（17.2 对 20.3 ns），[全面对比](#frameworks)曾把它们算作在硬件下限处打平。那个下限并不是硬件的。
- **四线程的 `Flux` 舱壁隔离**在 [Flux 改动](#flux-ended)之后只是在误差范围内领先，现在快 1.4 倍（537.5 对 729.3 ns）。
- 在误差范围内的行：四线程的异步舱壁隔离（+4%，± 57 ns），以及四线程下包含舱壁隔离的 `Pipeline` 各行（+6 到 +8%，± 12 到 ± 38 ns，来自另一个 base 的那次运行）。Resilience4j 自己的各行在两个版本之间、代码相同的情况下，四线程时变化最多达 30%。

## 真实失败率下的熔断器（2026-11-02，AWS Graviton3） :id=failure-rates

熔断器的标题数字是两个极端：每次调用都成功（四线程 1.9 ns）和十次调用失败一次（274 ns）。大多数健康的服务处于两者之间，因此 `CircuitBreakerFailureRateBenchmark` 让 1 000 次调用中失败一次（0.1 %）或 100 次中失败一次（1 %），配置与 `*Mixed` 基准测试相同（100 次调用的计数窗口，100 次后开始判断，50 % 时打开，两个库使用同样预先分配的无栈失败）。下面成功和十分之一失败的行来自同一次运行（`CircuitBreakerBenchmark`）。代码为 0.13.0 之后（`1ea4fc6`），作为每台机器的两半运行（8 台机器，`-f 6`；两半在误差范围内一致，因此表格给出它们的平均值），每次调用的纳秒数：

| 失败 | 线程数 | resilience4cata | Resilience4j `SYNCHRONIZED` | Resilience4j `LOCK_FREE` |
|---|---:|---:|---:|---:|
| 无 | 1 | **1.9** | 89.9 | 134.6 |
| 无 | 4 | **1.9** | 807.8 | 1708.3 |
| 0.1 % | 1 | **4.6** | 103.6 | 146.3 |
| 0.1 % | 4 | **11.2** | 1024.8 | 1596.8 |
| 1 % | 1 | **16.2** | 104.6 | 147.4 |
| 1 % | 4 | **65.4** | 1005.5 | 1592.0 |
| 10 % | 1 | **17.2** | 98.3 | 136.3 |
| 10 % | 4 | **278.0** | 939.6 | 1615.2 |

resilience4cata 在每一行都分配 0 B；Resilience4j 为 0 到 26 B（`SYNCHRONIZED`）和 208 到 816 B（`LOCK_FREE`）。

- **成本取决于窗口中包含失败的频率**（从代码推断，未经 profiling）。1 000 次调用中失败一次时，大小为 100 的窗口在十分之一的调用期间包含该失败；其余十分之九是安静的，每次读一个字段。100 次中失败一次时，窗口中总有一个失败，因此每次调用都要推进共享的窗口游标；此时大多数调用发现自己的槽位已经是成功，便不再写别的。十次中失败一次时，失败几乎每一圈都在槽位之间移动，因此更多调用要重写槽位和共享计数器。
- **四线程时与 Resilience4j 的差距**：0.1 % 时 91 倍，1 % 时 15 倍，10 % 时 3.4 倍。Resilience4j 的成本几乎不随失败率变化：无论如何它都会记录每次调用。
- 唯一有离散的一行：四线程 1 %，两半分别为 63.1 和 67.6 ns（fork 从 57 到 74 ns），这是竞争下的共享游标。

## 1.0 前审查中的修复，以及每个新虚拟线程上的超时（2026-11-02，AWS Graviton3） :id=review-fixes

[1.0 计划](plan-1.0.md)（第 3 阶段）修复了审查中发现的四个竞态：异步调用者等待时舱壁隔离的一个槽位被闲置、条带回退后自适应限流的窗口被读成 1 ns、限流器根据 park 之前读取的时钟计算等待时间，以及同步超时清除了调用者原本就有的中断。Base `9184cc5` 对比 `a307d4b`，10 台机器，`-f 6`，单线程和四线程下每次调用的纳秒数：

| 基准测试 | Base | New |
|---|---:|---:|
| `RateLimiterBenchmark`，许可空闲 | 41.7 / 187.0 | 41.7 / **183.6** |
| `RateLimiterBenchmark`，耗尽 | 34.6 / 34.8 | 34.6 / 34.8 |
| `BulkheadBenchmark`，等待模式，空闲 | 18.7 / 204.8 | 18.6 / 209.9 |
| `BulkheadBenchmark`，空闲 | 17.3 / 205.9 | 17.3 / 208.1 |
| `AdaptiveLimitBenchmark` | 83.6 / 306.7 | 83.1 / 290.9 |
| `TimeoutBenchmark` | 23.8 / 23.6 | 23.8 / 23.5 |

- **限流器现在在竞争失败后会重新读取时钟**，因此有竞争的调用者不再从一个过时的时间开始等待。额外的读取只在已经 park 过的路径上：四线程时 183.6 对 187.0 ns（fork 182.9–184.0 对 185.5–188.8）。
- 其他修复都在冷路径上（放弃等待的同步等待、结束的窗口、触发的超时）。四线程的舱壁隔离各行变化了 +1 % 和 +3 %，与同一次运行中的噪声相当：Resilience4j 自己的舱壁隔离代码未变，却变化了 +3 % 和 +9 %。

**每次调用一个新虚拟线程的同步超时**（`VirtualThreadTimeoutBenchmark`，新增）：每次调用都启动一个虚拟线程，在其上进行带超时的调用并 join 它，因此每次调用都是其线程的第一次调用，都要把线程注册到 watchdog（一个 `ThreadScopes` 对象，以及向 watchdog 共享队列的一次添加；死掉的线程会在下一个滴答时被遗忘）。

| 线程数 | 线程，普通调用 | 线程，`@Timeout` 调用 | 差异 |
|---:|---:|---:|---:|
| 1 | 9291 ns，487 B | 9254 ns，760 B | 无可测量差异，+273 B |
| 4 | 9274 ns，443 B | 10069 ns，711 B | +795 ns（+8.6 %），+268 B |

启动虚拟线程占主导。四个线程同时启动时，超时给每个线程增加约 0.8 µs，最可能的原因是注册要经过的共享队列（推断，未经 profiling）。在一个进行多次带超时调用的线程上，只有第一次需要付出代价。

## 候选版本上的首页数据行（2026-11-02，AWS Graviton3） :id=release-candidate

首页上的四个对比，在 1.0.0-RC1 的代码上重新测量（`439ba5c`；发布提交只改动了版本号），以便它们都来自同一次运行。每个基准测试都作为每台机器的两半运行（8 台机器，`-f 6`）；表格给出两半的平均值，每次调用的纳秒数和字节数：

| 场景 | 线程数 | resilience4cata | Resilience4j 2.4.0 |
|---|---:|---:|---:|
| 重试，第一次尝试成功 | 1 | **1.4 ns**，0 B | 22.9 ns，0 B |
| 重试，第一次尝试成功 | 4 | **1.3 ns**，0 B | 23.0 ns，0 B |
| 熔断器，每次调用都成功（Resilience4j 使用 `SYNCHRONIZED`） | 1 | **1.9 ns**，0 B | 89.9 ns，0 B |
| 熔断器，每次调用都成功 | 4 | **1.9 ns**，0 B | 849.5 ns，2 B |
| 同步超时（Resilience4j：`TimeLimiter` + executor） | 1 | **23.6 ns**，0 B | 8907.6 ns，183 B |
| 同步超时 | 4 | **23.6 ns**，0 B | 9976.8 ns，151 B |
| 舱壁隔离，有空闲槽位 | 1 | **17.3 ns**，0 B | 20.1 ns，0 B |
| 舱壁隔离，有空闲槽位 | 4 | **192.3 ns**，0 B | 410.8 ns，0 B |

- 单线程重试在两半之间有差异，代码相同：一半为 1.42 到 1.54 ns，另一半为 1.25 到 1.28 ns，各自在六个 fork 之间都很稳定。这是 JVM 运行之间的布局效应；表格给出平均值 1.4 ns。0.1.0 的标题数字测得 1.2 ns。
- 同步超时测得 23.6 ns，与 [MVP 之后的那次运行](#annotated-classes-generics-config-overrides-ticker-bulkhead-2026-10-24-aws-graviton3)（23.7 ns）一致；0.1.0 标题数字中的 22.2 ns 此后再未出现。
- 四线程时，舱壁隔离（192.3 ns）和 Resilience4j 的（fork 从 361 到 528 ns）都带有通常的竞争离散。

## 首页数据行在 1、4、8 和 16 个线程下的结果（2026-12-10，AWS Graviton3） :id=landing-threads

首页上的四项对比在 1、4、8 和 16 个线程下的结果，基于 1.4.0 发布之前 `main` 的代码（`3e20f0e`），对比 Resilience4j 2.4.0。测试运行在 `c7g.4xlarge` 机器上：16 个不带 SMT 的 Graviton3 核心，时钟频率固定，与其他小节使用的 `c7g.xlarge` 相同，因此 16 个线程能用上 16 个真实核心（在 4 个核心上，8 和 16 个线程测到的会是操作系统的调度器）。每个基准测试都作为其机器的两半各运行一次（7 台机器，`-f 6`，预热和测量各 5 × 1 s，`-prof gc`）；表中给出两半的平均值，单位为每次调用的纳秒数和字节数。校准（`BulkheadBenchmark.resilience4cataFree`，1 个线程）：7 台机器上为 17.30 到 17.34 ns（离散度 0.2%）。

```bash
TF_VAR_instance_type=c7g.4xlarge MACHINES=7 SPOT_MACHINES=3 THREADS=1,4,8,16 JMH_OPTIONS="-prof gc -f 6" \
  infra/bench.sh 3e20f0e 3e20f0e '^(RetryBenchmark[.]resilience4(cata|j)Success|CircuitBreakerBenchmark[.]resilience4(cataSuccess|jSynchronizedSuccess|jLockFreeSuccess)|TimeoutBenchmark[.]resilience4(cata|j)|BulkheadBenchmark[.]resilience4(cata|j)Free)$'
```

| 场景 | 线程数 | resilience4cata | Resilience4j 2.4.0 |
|---|---:|---:|---:|
| 重试，第一次尝试即成功 | 1 | **1.3 ns**, 0 B | 22.9 ns, 0 B |
| 重试，第一次尝试即成功 | 4 | **1.3 ns**, 0 B | 22.9 ns, 0 B |
| 重试，第一次尝试即成功 | 8 | **1.3 ns**, 0 B | 22.9 ns, 0 B |
| 重试，第一次尝试即成功 | 16 | **1.3 ns**, 0 B | 23.0 ns, 0 B |
| 熔断器，每次调用都成功（Resilience4j 使用 `SYNCHRONIZED`） | 1 | **1.9 ns**, 0 B | 89.7 ns, 0 B |
| 熔断器，每次调用都成功（Resilience4j 使用 `SYNCHRONIZED`） | 4 | **1.9 ns**, 0 B | 872.7 ns, 2 B |
| 熔断器，每次调用都成功（Resilience4j 使用 `SYNCHRONIZED`） | 8 | **1.9 ns**, 0 B | 1768.0 ns, 2 B |
| 熔断器，每次调用都成功（Resilience4j 使用 `SYNCHRONIZED`） | 16 | **1.9 ns**, 0 B | 3428.7 ns, 2 B |
| 同步超时（Resilience4j：`TimeLimiter` + executor） | 1 | **22.5 ns**, 0 B | 9008.7 ns, 196 B |
| 同步超时（Resilience4j：`TimeLimiter` + executor） | 4 | **22.7 ns**, 0 B | 6984.9 ns, 183 B |
| 同步超时（Resilience4j：`TimeLimiter` + executor） | 8 | **22.7 ns**, 0 B | 7343.3 ns, 178 B |
| 同步超时（Resilience4j：`TimeLimiter` + executor） | 16 | **22.7 ns**, 0 B | 15626.8 ns, 181 B |
| 舱壁隔离，有空闲槽位 | 1 | **17.3 ns**, 0 B | 20.1 ns, 0 B |
| 舱壁隔离，有空闲槽位 | 4 | **199.5 ns**, 0 B | 437.8 ns, 0 B |
| 舱壁隔离，有空闲槽位 | 8 | **503.1 ns**, 0 B | 1672.5 ns, 0 B |
| 舱壁隔离，有空闲槽位 | 16 | **1051.3 ns**, 0 B | 6365.0 ns, 0 B |

- resilience4cata 的重试、熔断器和超时从 1 到 16 个线程耗时不变：分别为 1.3 ns、1.9 ns 和 22.5 到 22.7 ns。
- 两个舱壁都在线程之间共享一个计数器，因此耗时都随线程数增长。Resilience4j 在 16 个线程下各 fork 的结果从 1.9 到 8.3 µs 不等（两半分别为 5684.6 和 7045.5 ns）：那里的平均值是这次运行中最不稳定的数字。
- 作为参考，Resilience4j 熔断器在其默认的无锁模式下：1 个线程 134.8 ns、208 B；4 个线程 1695.4 ns、754 B；8 个线程 4412.3 ns、958 B；16 个线程 18574.5 ns、957 B。首页对比的是 `SYNCHRONIZED`，在这里无论线程数多少，它都是 Resilience4j 更快的模式。
- 这些数字不能与 `c7g.xlarge` 的小节相比较：在四个线程下，Resilience4j 的 `TimeLimiter` 在这里耗时 7.0 µs，而在[候选版本的那次运行](#release-candidate)中为 10.0 µs，可能是因为那里它的 executor 线程要和基准测试的线程争用 4 个核心（未经测量）。

## 竞争下的百分位数（2026-11-12，AWS Graviton3） :id=percentiles

其他各节给出的是每次调用的平均时间，这会掩盖尾部。这里同样的 `RateLimiterBenchmark` 和 `BulkheadBenchmark` 在 JMH 的 `SampleTime` 模式下运行，该模式为单个调用计时：在 `580a090` 上执行 `MACHINES=6 JMH_OPTIONS="-bm sample" infra/bench.sh HEAD HEAD '^(RateLimiterBenchmark|BulkheadBenchmark)[.]'`，6 台 `c7g.xlarge`，每个基准测试和线程数 3 forks，每次运行都作为其机器的两半（表格给出两半的平均值；四线程时每行有 120 万到 220 万次计时调用）。

如何解读：

- **每个值都包含约 34 ns 的测量开销。** 每个被采样的调用都用两次时钟读取计时：`baseline` 行（直接调用服务，没有策略）的中位数为 34 ns，而平均时间模式测得约 1 ns。请在行与行之间比较，而不要与其他各节的平均值比较。
- **2 到 6 µs 的 p99.99 来自机器**，而不是库：基线也有（一次中断、一次 JIT 或 GC 安全点）。最大的样本（四线程时约 10 ms）在基线中也有，因此被排除。
- **闭环**，与其他各节一样：每个线程在调用返回后立即再次调用，因此一次停顿的调用会推迟该线程后续的调用，而不是堆积更多调用者。开环运行（按固定速率发起调用，延迟从计划的开始时间算起）尚未进行。

四个线程，共享一个限流器或舱壁隔离：

| 场景 | 库 | p50 | p90 | p99 | p99.9 | p99.99 | 平均值 |
|---|---|---:|---:|---:|---:|---:|---:|
| 无策略（`baseline`） | — | 34 ns | 35 ns | 46 ns | 52 ns | 3.5 µs | 54 ns |
| 限流器，许可空闲 | resilience4cata | 78 ns | 81 ns | 160 ns | **110 µs** | 320 µs | 539 ns |
| | Resilience4j 2.4.0 | 100 ns | 102 ns | 167 ns | 910 µs | 8.4 ms | 4.4 µs |
| 限流器，耗尽（全部被拒绝） | resilience4cata | 74 ns | 76 ns | 78 ns | 81 ns | 3.9 µs | 96 ns |
| | Resilience4j 2.4.0 | 431 ns | 488 ns | 56.7 µs | 224 µs | 387 µs | 2.1 µs |
| 舱壁隔离，有空闲槽位 | resilience4cata | 348 ns | 410 ns | 526 ns | 555 ns | 5.9 µs | 373 ns |
| | Resilience4j 2.4.0 | 540 ns | 784 ns | 1.1 µs | 1.8 µs | 6.2 µs | 605 ns |
| 舱壁隔离，允许等待，有空闲槽位 | resilience4cata | 354 ns | 477 ns | 544 ns | 716 ns | 5.4 µs | 407 ns |
| | Resilience4j 2.4.0 | 576 ns | 850 ns | 1.5 µs | 3.1 µs | 7.6 µs | 643 ns |
| 舱壁隔离，已满（全部被拒绝） | resilience4cata | 36 ns | 38 ns | 47 ns | 54 ns | 2.8 µs | 48 ns |
| | Resilience4j 2.4.0 | 297 ns | 316 ns | 348 ns | 1.9 µs | 15.3 µs | 347 ns |

- **有竞争的限流器有平均值所掩盖的尾部。** 0.1 % 到 1 % 的调用在争夺共享 `tat` 时失败，park 1 ns，然后等待 110 µs 或更久（p99.9），最长 320 µs（p99.99）；539 ns 的平均值主要来自这些调用。这比[限流器一节](#rate-limiter-1-and-4-threads-2026-10-24)预期的 50 µs 定时器松弛更长。Resilience4j 的 `AtomicRateLimiter` 也会让失败者 park，它的尾部在 p99.9 长 8 倍（910 µs），在 p99.99 长 26 倍（8.4 ms）。这只在被放行的调用到达速度快于共享缓存行在核心间移动的速度时才会发生，这里是四个什么别的都不做的线程。
- **耗尽的限流器没有尾部**：拒绝只读不写，因此直到 p99.9 的每个百分位数都在其中位数 30 ns 之内。Resilience4j 的拒绝会写其共享状态，并在竞争失败时 park：p99 为 56.7 µs。
- **舱壁隔离没有 park 造成的尾部**：槽位通过一次 compare-and-set 获取，通过一次加法归还，有空闲槽位时没有人 park。resilience4cata 的 p99.9 为 555 ns（允许等待时 716 ns），Resilience4j 为 1.8 µs（3.1 µs）。
- **已满舱壁隔离的拒绝在 resilience4cata 中保持在基线水平**（中位数 36 ns，一次读取和一个预先分配的异常）。Resilience4j 的在 p99.9 达到 1.9 µs（未调查）。

单线程时没有任何东西会 park。resilience4cata 的各行直到 p99.9 都在其中位数 10 ns 之内（限流器 80 → 88 ns，舱壁隔离 54 → 62 ns）。Resilience4j 的各行在调用通过时也一样，在拒绝时 p99.9 达到 1.5 到 1.9 µs（它的限流器每次拒绝分配约 550 B，[见上文](#rate-limiter-1-and-4-threads-2026-10-24)）。

## CPU 限制下的服务（2026-11-15，AWS Graviton3） :id=cpu-limit

试点（`pilot/README.md`：基于 Maven Central 上 1.0.0-RC4 的 Spring Boot、Micronaut 和 Quarkus 服务，以每秒 1500 个订单的 k6 负载运行 10 分钟，其中后端宕机一分钟、缓慢另一分钟，一台 `c7g.4xlarge`，JDK 25）运行了三次：不加限制，以及每个服务分别限制为 1 个和 0.5 个核心（`CPU=<cores> pilot/run.sh aws`）。该限制是一个周期为 100 ms 的 cgroup v2 配额，也就是 Kubernetes `limits.cpu` 所设置的东西；服务的线程运行在 4 个核心上，因此它可能提前用完一个周期的配额，然后被冻结到下一个周期。有限制时 JVM 只看到 1 个处理器。在除第一分钟（JIT 编译期间）以外的时间，服务平均使用 0.34–0.42 个核心。

| | 无限制 | 1 核 | 0.5 核 |
|---|---|---|---|
| 被限流的周期，第一分钟 | – | 16–22 % | 67–99 %（线程每秒等待 1.6–2.2 s） |
| 被限流的周期，稳定阶段 | – | 0 % | Spring 8 %，Micronaut 0 %，Quarkus 2 % |
| 200 ms `@Timeout` 的最晚中断，在方法中的时间 | 221.6–225.1 ms | 最长 1629 ms | 最长 4802 ms，全部在第一分钟 |
| 最早中断 | 188 ms | 188 ms | 188 ms |
| 第一分钟内由打开的熔断器应答的订单 | 0 % | Spring 2.5 % | 2.9–35.9 % |

- **超时只有在进程被冻结时才会迟到。** 不加限制时，最晚的中断发生在 watchdog 的两个滴答之内（200 ms 超时的滴答为 25 ms）。在 0.5 核时，每个晚于 250 ms 的中断都发生在第一分钟，那时服务大部分时间都在被限流：watchdog 的线程和被中断的线程一起被冻结。在稳定阶段没有晚于 250 ms 的中断。任何一次运行中都没有超时提前触发。
- **资源不足的冷启动会打开熔断器**：调用确实花了超过 200 ms，而超时会被算作依赖的失败。熔断器在 `waitInOpen`（5 s）后再次关闭。
- **策略在每次运行中都守住了它们的上限**：舱壁隔离中最多 40 个调用，限流器的许可，熔断器在结束时关闭，没有任何东西残留在内部，一个库线程，堆保持平稳。
- **在这个负载下 Spring 需要多于半个核心**：在 0.5 核时它的调用慢到在稳定阶段填满了舱壁隔离（1.4 % 的订单由舱壁隔离的降级应答，p99 318 ms）。Micronaut 和 Quarkus 通过了每一项检查。

## 原生镜像的资源占用（2026-11-17，GitHub runner） :id=native-footprint

resilience4cata 给原生镜像增加了什么：`./gradlew :native:footprint:footprint`（`native` workflow 的 `native (footprint)` 作业）构建原生测试中的 Spring Boot 和 Micronaut 应用（`native/spring`、`native/micronaut`：一个注解类、一个带降级的被包装接口、两种风格的 `Mono` 和 `Flux` 方法、YAML 配置、健康检查、Micrometer 指标、端点），以及不带该库的相同源码（`native/spring-plain`、`native/micronaut-plain`：不使用注解处理器编译，classpath 上没有任何 resilience4cata 模块，即同样的 bean 但不受保护）。四个镜像依次启动，每个 10 次。启动时间是从启动进程到第一个被应答的 `GET /stock/abc` 的时间，在带该库的应用中这是一次经过重试和熔断器的调用。RSS 在该调用之后立即用 `ps` 测量，并在 8 个线程向五个端点发出 2000 个请求之后再测一次。GraalVM CE for JDK 25.0.2，`ubuntu-24.04` runner（x86，4 个 CPU），Spring Boot 4.1.2，Micronaut platform 5.2.4。中位数，以及 10 次运行的范围：

| 镜像 | 大小 | 启动 | 启动后 RSS | 负载后 RSS |
|---|---:|---:|---:|---:|
| Spring Boot | 91.6 MB | 78 ms (73–129) | 122.5 MB | 149.8 MB (145.2–149.9) |
| 不带 resilience4cata 的 Spring Boot | 89.7 MB | 67 ms (64–81) | 113.4 MB | 139.2 MB (139.1–139.3) |
| Micronaut | 79.3 MB | 32 ms (28–37) | 86.9 MB | 134.2 MB (133.6–134.7) |
| 不带 resilience4cata 的 Micronaut | 77.3 MB | 27 ms (25–34) | 82.5 MB | 131.1 MB (130.9–131.6) |

差异（带减去不带）：两者都是 **镜像 +1.9 MB**；**启动 +11 ms（Spring Boot）和 +5 ms（Micronaut）**；**启动后 RSS +9.1 和 +4.4 MB，负载后 +10.6 和 +3.1 MB**。该差异涵盖了带该库的应用所拥有的一切：core、config、框架集成、Micrometer 绑定、reactor 模块、生成的类和策略的状态，以及第一次调用的工作（注册表的实例、从 YAML 读取的配置）。额外的 RSS 用在了哪里没有分析。这些数字针对的是这些小型应用；更大的应用会在两边都加入自己的类，因此该库所占的比例更小。RSS 在不同运行之间几乎不变，启动时间相差几毫秒。

## 调用计数与延迟，1.4.0（2026-12-05，AWS Graviton3） :id=call-metrics

`recordCalls` 和 `recordLatency`（[设计](design.md#call-metrics)），用 `infra/bench.sh` 在 8 台 `c7g.xlarge` 机器上测量（JDK 21；校准基准在机器间的差异为 0.3%），对比 `main`（`cda7ee0`）与本次修改（`f4ec1da`）。`CallStatsBenchmark` 让同一个成功调用分别经过 circuit breaker、retry（第一次尝试即成功）和 timeout，两个键都关闭、开启 `recordCalls`、开启 `recordLatency` 三种情况。ns/op：

| | 关闭 | `recordCalls` | `recordLatency` |
|---|---:|---:|---:|
| Circuit breaker，1 / 4 线程 | 1.9 / 1.9 | 12.3 / 12.9 | 89.1 / 95.0 |
| Retry，1 / 4 线程 | 1.3 / 1.3 | 12.2 / 13.0 | 89.0 / 98.1 |
| Timeout，1 / 4 线程 | 22.6 / 22.7 | 30.9 / 34.7 | 106.0 / 111.9 |

- **关闭时没有任何变化**：与 `main` 相比，breaker 成功 1.8 → 1.8 ns，retry 成功 1.4 → 1.3 ns，重试一次的调用 6.8 → 6.6 ns，四个带重试的服务 3.9 → 3.9 ns，timeout 21.9 → 22.4 ns，异步 breaker、retry 和 timeout 的差异在 4% 以内，1 线程和 4 线程皆然；B/op 相同（同步为 0，异步为 24 和 48）。
- **计数每次调用约 11 ns**，1 线程或 4 线程都一样：一次分段累加，不读时钟，不分配内存。计数的 breaker 在没有失败时仍会在成功时跳过其窗口（quiet 状态）。
- **延迟再多约 87 ns**：每次调用读取两次时钟。作为参照，使用时间窗口的 breaker 每次调用读取一次时钟，在这些机器上为 60 ns。因此分为两个键：计数永远不必为时钟付出代价。
- 作为对比，在同样的机器上：Resilience4j 的 circuit breaker（对每次调用计时）为 135 ns（1 线程）和 1613 ns（4 线程）；其 retry（对每次调用计数）为 22.9 ns。
- 在本地 Apple M1 上，竞争时时钟更昂贵：4 线程时 `recordLatency` 每次调用约 340 ns（retry 和 timeout）。

## 尝试计数，1.4.0（2026-12-16，AWS Graviton3） :id=attempt-metrics

`recordAttempts`（[设计](design.md#attempt-metrics)），用 `infra/bench.sh` 在 14 台 `c7g.xlarge` 机器上测量（JDK 21，6 个 fork；校准基准在机器间的差异为 0.3%），对比 `main`（`e496dbc`）与本次修改（`90c6795`）。`CallStatsBenchmark` 运行一个 retry（3 次尝试，无等待），分为所有键都关闭、开启 `recordCalls`、开启 `recordLatency`、只开启 `recordAttempts`、同时开启 `recordAttempts` 和 `recordLatency` 五种情况：一个第一次尝试即成功的调用（分别在生成代码和 `Pipeline` 中），以及一个第一次尝试失败的调用（`retryOnce`）。ns/op，1 / 4 线程，所有情况均为 0 B/op：

| | 关闭 | `recordCalls` | `recordLatency` | `recordAttempts` | `recordAttempts` + `recordLatency` |
|---|---:|---:|---:|---:|---:|
| 第一次尝试成功 | 1.3 / 1.3 | 12.3 / 13.9 | 87.2 / 93.2 | 12.5 / 14.0 | 108.4 / 112.8 |
| 同上，`Pipeline` | 2.1 / 2.1 | 12.7 / 13.8 | 87.5 / 93.7 | 13.1 / 16.6 | 108.8 / 113.2 |
| 第二次尝试成功 | 7.1 / 7.0 | 20.8 / 28.1 | 94.0 / 103.1 | 40.5 / 47.0 ± 6.1 | 203.0 / 228.5 |

- **计数尝试的开销与计数调用相同**：每次尝试一次分段累加，约 11 ns，不读时钟。重试一次的调用做两次累加。
- **第一次尝试即成功时，对尝试计时与调用共用时钟读取**（比 `recordLatency` 多约 21 ns，用于该尝试的两次累加）；每次被重试的尝试则增加两次时钟读取，即前一次尝试的结束和下一次尝试的开始：在这些机器上，重试一次的调用多约 109 ns。
- **关闭时，与 `main` 相比**：第一次尝试即成功的 retry 1.3 → 1.3 ns，在带 circuit breaker 的 pipeline 中 3.3 → 3.4 ns，生成代码 2.2 → 2.3 ns，四个策略 59.5 → 59.5 ns，异步 retry 8.8 → 8.5 ns，异步 stack 68.5 → 67.9 ns，每次调用的字节数相同（同步为 0，异步为 24 B 和 128 B）。重试一次的调用现在要在循环中携带尝试的开始时间，1 线程 7.0 → 7.3 ns，4 线程 7.1 → 7.7 ns（子类风格 6.0 → 6.2 和 6.4 ns）。
- **六个策略的 stack**（`PipelineBenchmark.*All`，1 线程）在 `main` 上每个 fork 都测得 74 ns，在本次修改上部分 fork 为 74 ns，多数为 80 ns。`Pipeline.execute` 和 `Pipeline.retrying` 编译后的代码在两个版本中大小相同（3032 和 2904 字节，Apple M1）：超过了 C2 的 `InlineSmallCode`，因此基准测试的循环能否内联它们，取决于该循环是否先于它们被编译，而在这些机器上本次修改的 fork 大多输掉了这场竞争。4 线程时，以及策略换成另一种顺序时，两者的差异都在误差范围内。

## 异步重试对已完成阶段的捷径，1.4.0（2026-12-06 Apple M1，2026-12-07 AWS Graviton3） :id=async-retry-done

CI 的内存分配门禁有时会在 `AsyncBenchmark.resilience4cataStack` 上失败：在没有改动运行时的 pull request 中，所有 fork 都测得 208 B 而不是 152 B。多出的 56 B 是异步重试的每次调用状态（`AsyncAttempts`），即使第一次尝试已经成功也会创建；只有当 JIT 内联了该阶段的 `whenComplete` 时它才不会分配到堆上，而 GitHub 双核 x86 runner 上的部分 fork 没有内联。其他策略早已对已完成的阶段返回一个已完成的副本（[0.11.0](#flux-and-done-stages)）；从 1.4.0 起，没有 classifier 的重试也这样做，因此不再依赖 JIT。关闭逃逸分析时，stack 测得 160 B，而不是 240 B。

在 Apple M1（JDK 21）上测量，base → new，1 / 4 线程的 ns/op（3 个 fork；stack 的 4 线程为 5 个 fork），Reactor 为 1 线程、1 个 fork（字节数为单线程）：

| Benchmark | Base | New |
|---|---:|---:|
| `AsyncBenchmark` retry | 19.1 / 24.5 (48 B) | **9.7 / 16.0** (24 B) |
| `AsyncBenchmark` stack | 77.7 / 346.8 ± 2.8 (152 B) | 75.0 / 348.8 ± 2.9 (**112 B**) |
| `ReactorBenchmark` retry | 80.1 ± 2.3 (224 B) | 70.0 ± 15.6 (**176 B**) |
| `ReactorBenchmark` stack | 144.6 ± 4.5 (376 B) | **131.7 ± 6.9** (296 B) |
| `FluxBenchmark` retry | 154.2 ± 6.5 (392 B) | 158.9 ± 8.5 (**288 B**) |
| `FluxBenchmark` stack | 473.9 ± 130.8 (512 B) | 448.9 ± 7.4 (**408 B**) |

用 `infra/bench.sh` 在 12 台 `c7g.xlarge` 机器（AWS Graviton3，JDK 21；校准基准测试在它们之间的离散度为 0.3%）上重新测量，`f481e81`（改动之前的 `main`）对比 `d283054`（包含改动的 `main`；它还包含之后合并的十二个 pull request，#218 到 #228；其中只有 #218 修改了 `RetryPolicy`，把 backoff 的计算移到一个共享方法中，而第一次尝试就成功的调用不会执行它，也没有任何一个修改 `reactor` 模块），3 个 fork，1 / 4 线程的 ns/op（每次调用的字节数）：

| Benchmark | Base | New |
|---|---:|---:|
| `AsyncBenchmark` retry | 25.2 / 26.0 (48 B) | **8.8 / 9.2** (24 B) |
| `AsyncBenchmark` stack | 88.9 / 384.4 ± 63.5 (152 B) | **68.2** / 351.2 ± 40.6 (**128 B**) |
| `ReactorBenchmark` retry | 129.4 / 126.2 ± 6.4 (200 B) | **112.1 / 113.1** (**176 B**) |
| `ReactorBenchmark` stack | 199.1 / 503.5 ± 49.5 (339–376 B) | **172.4 ± 5.9** / 529.1 ± 13.0 (280–296 B) |
| `FluxBenchmark` retry | 260.3 ± 15.5 / 226.8 ± 42.1 (328–392 B) | **222.4 / 190.2 ± 9.9** (275–288 B) |
| `FluxBenchmark` stack | 758.6 ± 9.1 / 872.9 ± 23.5 (483–512 B) | **703.8** / 851.2 ± 17.7 (395–408 B) |

- 当第一次尝试已经成功时，**重试在 Graviton3 上的速度约为原来的三倍**（在 M1 上为两倍），并且只分配一个 future 而不是两个。
- **stack 以及 `Mono` 和 `Flux` 方法**每次调用少分配 24-104 B，在 Graviton3 上单线程耗时减少 7-15%。四线程时，各 stack 的耗时都在误差范围内。
- `Mono` 和 `Flux` 的 retry 与 stack 的**内存分配预算**降到了在 Graviton3、M1 以及 CI 门禁 12 次运行（36 个 fork）中测得的最高 fork：`ReactorBenchmark` retry 280 → 200 B，stack 424 → 296 B；`FluxBenchmark` retry 392 → 312 B，stack 512 → 432 B。
- 仍在等待中的第一次尝试，或带 classifier 的重试，走原来的路径。

## 事件历史，1.4.0（2026-12-06 Apple M1，2026-12-07 AWS Graviton3） :id=event-history

`EventHistoryBenchmark`：一个第一次尝试失败的重试，每次调用发布一个 `Retry.Retrying` 事件，分别在没有监听器、有一个什么都不做的监听器，以及每个实例 100 个事件的 [`EventHistory`](guides/observability.md#history) 下测量。注册表是共享的，因此每个线程都写入同一个实例的环：4 个线程时它们争用其计数器，这是最坏情况。Resilience4j 2.4.0 运行同样的重试（3 次尝试，无等待，由所有线程共享），分别在没有 consumer 和有一个 100 个事件的 `CircularEventConsumer` 下测量，后者是其 Spring Boot starter 为 actuator 的事件端点附加到每个实例上的缓冲区；在这里它每次调用发布两个事件（重试以及随后的成功），并且它在两次尝试之间的 `Thread.sleep(0)` 被替换为空操作，与[重试](#retry-single-thread-2026-10-23)一节相同。3 个 fork，`-prof gc`，ns/op。AWS Graviton3：10 台 `c7g.xlarge` 机器（Linux，JDK 21，`infra/bench.sh`，`c5ffd55`；校准基准在机器间的差异为 0.6%）。Apple M1：macOS，JDK 21，仅 resilience4cata：

| 监听器 | Graviton3，1 线程 | Graviton3，4 线程 | M1，1 线程 | M1，4 线程 | 分配 |
|---|---:|---:|---:|---:|---:|
| resilience4cata，无 | 6.9 ± 0.3 | 6.8 ± 0.2 | 7.0 ± 0.4 | 13.1 ± 2.4 | 0 B |
| resilience4cata，空 | 40.0 ± 0.1 | 40.8 ± 1.0 | 27.6 ± 0.6 | 174.9 ± 4.2 | 0 B |
| resilience4cata，`EventHistory` | **79.6 ± 0.4** | **217.4 ± 26.2** | 43.0 ± 2.3 | 250.9 ± 5.2 | **40 B** |
| Resilience4j，无 | 62.5 ± 0.4 | 100.4 ± 39.1 | — | — | 16 B |
| Resilience4j，`CircularEventConsumer` | 422.9 ± 8.1 | 2,479.8 ± 214.6 | — | — | 408–447 B |

- **任何监听器**都要付出事件和一次时钟读取的代价，且仅在失败路径上；对于空监听器，JIT 会消除事件本身。在 Linux 上，四线程时的这一代价与单线程时相同。在 macOS 上则不然，因为那里 `System.nanoTime()` 会让调用者串行化（[基于时间的窗口](#circuit-breaker-time-based-window-2026-10-23)）：一个只调用 `nanoTime` 的简单循环在这台 M1 上单线程 21 ns、四线程 161 ns，而在同一台机器的 Linux 上（Docker，Temurin 21，4 个 CPU）为 32 和 34 ns。
- **历史额外增加**：在 Graviton3 上，单线程 40 ns，四个线程同时在同一实例上失败时 155 到 177 ns，此时它们争用该实例环的计数器（三次运行测得整个调用为 196.2、207.9 和 217.4 ns）；以及它保留的事件（`Retrying` 为 40 B）。在不同实例上失败的线程写入不同的环。成功的调用不发布任何东西，也不付出任何代价。
- **与 Resilience4j 的缓冲区相比**，一次失败并重试的调用在开启历史时，单线程下耗时约为其五分之一（79.6 对 422.9 ns），四个线程在一个实例上时约为其十分之一（217.4 对 2,479.8 ns），字节数为其十分之一。Resilience4j 的事件带有一个 `ZonedDateTime`，其缓冲区是一个位于 `StampedLock` 之后的队列。

## 1.4.0 与 1.3.0 及 Resilience4j 2.4.0 对比（2026-12-07，AWS Graviton3） :id=release-1-4

全部基准测试，由 `infra/bench.sh v1.3.0 1a27ffe` 在 19 台 `c7g.xlarge` 上运行（JDK 21；校准基准在各机器间的离散度为 0.5 %）：488 个“基准测试 × 线程数”单元，每个 3 个 fork，两个版本在同一台机器上运行。`1a27ffe` 是 #229 之后的 `main` 加上 `ContextPropagationBenchmark`。它发现的两处回归已在发布前修复并重新测量（见下文）。

**与 1.3.0 对比**，超出误差且变化 5 % 或以上的项：

| | 线程 | 1.3.0 | 1.4.0 |
|---|---:|---:|---:|
| 异步重试，第一次尝试已完成 | 1 | 24.9 ns, 48 B | **8.8 ns**, 24 B |
| 异步重试 + 熔断器 + 超时 + 舱壁隔离 | 1 | 88.0 ns, 152 B | **68.0 ns**, 128 B |
| `Mono` 重试 | 1 | 128.9 ns, 216 B | **111.8 ns**, 176 B |
| `Mono` 重试 + 熔断器 + 超时 + 舱壁隔离 | 1 | 197.6 ns, 357 B | **172.3 ns**, 280 B |
| `Flux` 重试 | 1 | 259.1 ns, 392 B | **226.5 ns**, 288 B |
| `Flux` 重试 + 熔断器 + 超时 + 舱壁隔离 | 1 | 756.2 ns, 512 B | **703.7 ns**, 408 B |
| `Flux` 舱壁隔离 | 4 | 605.8 ns | **487.2 ns** |

- **带预算的重试，3.5 → 4.0 ns**（单线程和四线程）：自调用计数之后，其启动多读了两个字段。已在 #230 修复（对比 `main` 为 4.1 → 3.5 ns，8 台机器）。
- **四线程下的限流器自 1.1.0 起变慢**（1.3.0 也存在）：已修复，测量见[竞争下的限流器](#rate-limiter-clock-first)。
- **每 100 次调用失败一次的熔断器，四线程，62.5 → 71.7 ns**：各用 10 个 fork 重新测量，67.4 ± 1.8 对 69.4 ± 2.0 ns，在误差范围内；共享的窗口游标使这一行噪声较大（fork 从 63 到 79 ns）。
- 小于 0.2 ns 的变化（带捕获 lambda 的 `Pipeline`、Micronaut 的打开熔断器，+6 %）是噪声：不触及库的 `baseline` 方法在这一量级上的波动为 −12 % 到 +19 %。

**与 Resilience4j 2.4.0 对比**：152 对（两个库中相同场景、相同线程数）中，resilience4cata 有 147 对更快。其余五对是四线程下的限流器（同步、异步、`Mono`、`Flux`、Quarkus），即上面的回归；修复后重新测量，同步 184 对 268 ns，异步 275 对 352 ns，`Mono` 398 对 689 ns。`Flux` 和 Quarkus 没有重新测量。部分行，每次调用的 ns 和字节：

| 场景 | 线程 | resilience4cata | Resilience4j 2.4.0 |
|---|---:|---:|---:|
| 重试，第一次尝试即成功 | 1 | **1.3 ns**, 0 B | 22.9 ns, 0 B |
| 重试，失败一次（Resilience4j 去掉其 `sleep(0)`） | 1 | **6.7 ns**, 0 B | 62.7 ns, 16 B |
| 熔断器，每次调用都成功（`SYNCHRONIZED`） | 1 | **1.9 ns**, 0 B | 90.5 ns, 0 B |
| 熔断器，每次调用都成功（`SYNCHRONIZED`） | 4 | **1.9 ns**, 0 B | 840.9 ns, 2 B |
| 熔断器，每 10 次调用失败 1 次（`SYNCHRONIZED`） | 4 | **238.5 ns**, 0 B | 881.2 ns, 2 B |
| 熔断器，打开 | 1 | **2.2 ns**, 0 B | 299.2 ns, 568 B |
| 舱壁隔离，已满 | 1 | **2.3 ns**, 0 B | 136.4 ns, 416 B |
| 同步超时（Resilience4j：`TimeLimiter` + executor） | 1 | **22.6 ns**, 0 B | 8463.1 ns, 176 B |
| 异步超时，stage 已完成 | 1 | **8.7 ns**, 24 B | 589.9 ns, 163 B |
| 对冲，第一次尝试按时完成 | 1 | **183.3 ns**, 224 B | 3573.6 ns, 1537 B |
| Spring bean，重试 + 熔断器 + 限流器 + 舱壁隔离 | 1 | **59.3 ns**, 0 B | 6086.9 ns, 6270 B |
| Micronaut bean，同样四个 | 1 | **59.5 ns**, 0 B | 1079.2 ns, 1243 B |

- 最接近的：单线程下有空闲槽位的舱壁隔离（17.3 对 20.0 ns）、单线程下包裹 `Flux` 的限流器（228.2 对 232.9 ns），以及触发的对冲（1059.6 对 1066.9 µs，其中对冲延迟占了大部分时间）。
- 响应式和异步路径在两个库中都会分配内存；包裹 `Flux` 时，resilience4cata 的舱壁隔离、熔断器和限流器每个流比 Resilience4j 多分配 16 到 77 B。

**上下文传播**（`ContextPropagationBenchmark`）：把一个 thread-local 值带到另一个线程，分别不带和带 context propagator。每个库在各自的位置转移工作：resilience4cata 在新的虚拟线程上开始异步重试的第二次尝试，Resilience4j 在一个四线程的 `ThreadPoolBulkhead` 中运行 supplier，这是其 `ContextPropagator` 适用的策略。总数不可比；propagator 增加的部分可比。

| | 线程 | resilience4cata | Resilience4j 2.4.0 |
|---|---:|---:|---:|
| 无 propagator | 1 | 6846 ± 526 ns, 1531 B | 8896 ± 123 ns, 472 B |
| 有 propagator | 1 | 7184 ± 613 ns, 1614 B | 8917 ± 160 ns, 632 B |
| 无 propagator | 4 | 8423 ± 240 ns, 1501 B | 10069 ± 118 ns, 449 B |
| 有 propagator | 4 | 8813 ± 224 ns, 1581 B | 10683 ± 88 ns, 617 B |

- **propagator 增加的开销**：单线程下两者都在误差范围内（+338 ± 1139 ns，+21 ± 283 ns）；四线程下，resilience4cata 为 390 ns，Resilience4j 为 614 ns。字节方面，80 到 83 B 对 160 到 168 B。
- 两个库中都是线程切换占主导：时间并不花在 propagator 上。

## 竞争下的限流器，1.4.0（2026-12-07，AWS Graviton3） :id=rate-limiter-clock-first

1.3.0 → 1.4 的完整测量中，四线程下限流器每次调用耗时 470 到 550 ns，各 fork 结果分散，而[评审修复](#review-fixes)当时测得 183.6 ns。以下两次测量使用 `infra/bench.sh`，4 台 `c7g.xlarge`（校准离散度 0.2 % 和 0.4 %），10 个 fork，四线程，单位 ns/op。

`80945d9`（1.1.0）之前与之后，该提交让限流器先读取其状态（`tat`）再读取时钟：

| | `189ddfe` | `80945d9` |
|---|---:|---:|
| 有空闲许可 | 183.9（fork 183 到 184） | 592.4（fork 261 到 1240） |
| 异步，有空闲许可 | 284.5 | 1456.1 |
| 已耗尽，每次调用都被拒绝 | 34.9 | 34.0 |
| Resilience4j 2.4.0，有空闲许可 | 275.7 | 267.5 |

`main`（`341f4d6`）与修复（`a08af38`）对比：

| | `main` | 修复 | Resilience4j 2.4.0（`main` / 修复的测量） |
|---|---:|---:|---:|
| 有空闲许可 | 513.3（fork 195 到 2243） | **184.1**（fork 183 到 186） | 269.9 / 268.3 |
| 异步，有空闲许可 | 1207.7 | **274.8** | 355.1 / 352.2 |
| `Mono`，有空闲许可 | 1024.2 | **397.5** | 634.9 / 689.1 |
| 已耗尽，每次调用都被拒绝 | 34.0 | 68.1 | — |

- **原因。** `80945d9` 先读 `tat` 再读时钟，这样另一个线程在本次读时钟之后取走的许可，不会按那个较早的时间来判断；那样会得出过长的等待，并在 `maxWait = 0` 时产生不必要的拒绝（由 `RateLimiterLincheckTest` 发现）。于是读取时钟（这里约 34 ns）落在读取 `tat` 与 compare-and-set 之间，四个线程失败的次数大大增加，而每次失败都会 park。异步路径会立即重试，并且在每次竞争失败后也会重新读取时钟。
- **修复。** 重新改为先读时钟。空闲许可按这个时间直接取走，因为较早的时间只会让等待显得更长。在等待或拒绝之前，会在读取 `tat` 之后再读一次时钟，因此 `RateLimiterLincheckTest` 保持其精确的规约。竞争失败的异步调用只重新读取 `tat`，与 1.0 相同。
- **代价：一次拒绝读取两次时钟**，单线程和四线程下都从 34 ns 变为 68 ns。Resilience4j 的拒绝单线程为 274 ns，四线程为 1623 ns（同一天 1.3.0 → 1.4 完整测量中的 `RateLimiterBenchmark.resilience4jExhausted`，19 台机器）。
- **尝试过但放弃：** 在一次读时钟的前后各读一次 `tat`（拒绝保持 34 ns）：四线程有空闲许可时为 354 ns，异步路径仍约 1270 ns。
- **为什么之前没人发现：** 内存分配门禁检查的是字节而不是时间，而 1.1.0 到 1.4 之间没有任何一次测量用四线程测过限流器。
- 单线程下，其余各行的差异都在 3 % 以内。

## 集成的上下文传播器，1.4.0（2026-12-12，AWS Graviton3） :id=context-defaults

Spring Boot、Micronaut 和 Quarkus 是否应该自行注册一个上下文传播器（`ContextPropagationBenchmark`）。两种情况：第一次尝试失败、因此第二次在另一个线程上启动的异步重试，以及第一次尝试就成功的异步重试。重试在调用开始时就捕获，此时还不知道会是哪一种，所以第二种情况就是传播器在每次异步调用上的开销。Micrometer 传播器通过一个只知道这一个值的 `ContextRegistry` 携带该值；Micronaut 的传播器携带一个元素。AWS `c7g.xlarge`（Graviton3），JDK 21，3 个 fork，通过 `infra/bench.sh` 在同一个提交上运行：每个基准测试在同一台机器上连续运行两次，表中给出第二次的结果；ns/op 和 B/op：

| 传播器 | 在另一个线程上重试，1 / 4 线程 | 第一次尝试即成功，1 / 4 线程 |
|---|---:|---:|
| 无 | 7153 ± 539 / 8509 ± 172 ns (1549 / 1501 B) | 13.1 ± 0.1 / 14.0 ± 0.5 ns (24 B) |
| 手写（一个 thread-local） | 7383 ± 496 / 8893 ± 211 ns (1642 / 1581 B) | 19.5 ± 1.4 / 20.5 ± 1.6 ns (24 B) |
| Micronaut `PropagatedContext` | 7147 ± 622 / 8724 ± 135 ns (1662 / 1595 B) | 19.0 ± 0.7 / 21.9 ± 1.5 ns (24 B) |
| `MicrometerContextPropagator` | 7935 ± 886 / 9219 ± 381 ns (1994 / 1934 B) | **82.9 ± 4.2 / 78.0 ± 8.4 ns** (**232 / 205 B**) |
| `OpenTelemetryContextPropagator` | 8719 ± 495 / 8960 ± 182 ns (1682 / 1614 B) | 22.2 ± 0.1 / 22.3 ± 2.0 ns (24 B) |

- **Micronaut 的传播器**与手写的开销相同：约 6 到 8 ns，不分配内存，因为它的快照留在栈上。它默认开启。
- **OpenTelemetry 的传播器**开销约 9 ns，同样不分配内存：它的快照留在栈上。Quarkus 默认注册它。
- **Micrometer 的 `captureAll()`** 在每次调用时都构建一个快照：第一次尝试成功时，耗时是原来的 5.6 到 6.3 倍，并多分配 180 到 210 B。因此 Spring Boot 只在 `resilience4cata.spring.context-propagation.enabled=true` 时注册它（[异步方法](guides/async.md#context-frameworks)）。
- 在另一个线程上重试时，线程切换占主导：手写的传播器和 Micronaut 的传播器差异在误差范围内。Micrometer 和 OpenTelemetry 的传播器在两次运行中都多花：单线程 0.8 到 1.6 µs，四线程 5% 到 8%；它们的字节数也不同。
- 每个基准测试的第一次运行与第二次相差不到 6%，只有 Micronaut 的传播器在四线程、第一次尝试即成功时例外（19.5 和 21.9 ns）。

## 截止时间，1.4.0（2026-12-15，AWS Graviton3） :id=deadlines

[截止时间](guides/deadlines.md)给遵守它的策略带来的开销（`DeadlineBenchmark`）：一个包着超时的重试，分别同步和异步调用，以及一个对冲，调用都立即成功。*JVM 中从未有截止时间*：从未创建过，这就是不使用截止时间的应用所付出的。*截止时间在别处用过*：准备阶段用过一次，所以策略在每次调用时都会查找，但找不到。*在截止时间内*：每次调用都在一小时长的 `Deadline.call` 中运行。AWS `c7g.xlarge`（Graviton3），JDK 21，通过 `infra/bench.sh`：基准 `cc618c2`（第一版），新版 `a310d06`（每个线程把截止时间存在自己的槽里，安装和恢复不再写入或移除 thread-local；异步重试只在第一次尝试没有成功时才读取截止时间）。ns/op 1 / 4 线程，B/op 为单线程；"原为" 为基准：

| 情形 | 同步重试 + 超时 | 异步重试 + 超时 | 对冲 |
|---|---:|---:|---:|
| JVM 中从未有截止时间 | 22.8 / 27.3 (0 B) | 25.1 / 26.1 (48 B) | 8.5 / 8.8 (24 B) |
| 截止时间在别处用过 | 23.3 / 26.0 (0 B), 原为 34.1 / 31.0 | 31.9 / 33.2 (64 B), 原为 32.1 / 32.5 | 8.6 / 8.9 (24 B) |
| 在截止时间内 | 68.1 / 84.1 (16 B), 原为 131.2 / 191.3 (48 B) | 67.4 / 137.5 (64 B), 原为 145.9 / 167.4 (120 B) | 22.5 / 26.1 (24 B), 原为 77.2 / 83.1 (72 B) |
| 仅 `Deadline.call` | 7.7 / 8.6 (0 B), 原为 57.9 / 71.3 (32 B) | | |

- **不使用截止时间时几乎没有变化。** `main`（`d22aaac`）对比 `cc618c2` 的已有基准：都在误差内，除了 `RetryBenchmark.resilience4cataRetryOnce` 6.7 → 6.9 ns（1 线程）和 6.7 → 7.1 ns（4 线程），以及单线程下异步的 `AsyncBenchmark.resilience4cataTimeout` 8.8 → 9.2 ns 和 `resilience4cataRetry` 8.8 → 9.0 ns。`cc618c2` 对比 `a310d06`：`RetryBenchmark`、`TimeoutBenchmark` 以及异步的重试、超时和组合都在误差内。
- **异步降级，`6f29929`。** 在 `a310d06` 上，包着超时的异步 `@Fallback` 在没有任何截止时间时比 `main` 多 2.6 ns，具有相同策略的 `Pipeline` 即使单线程也会在一些 fork 中分配 72 B、另一些中分配 96 B：超时读取截止时间使它的异步方法变得太大，JIT 不再在原来的位置内联它。从 `6f29929` 起，只要从未安装过截止时间，超时就会通过一个小到总能被内联的分派方法，执行它在截止时间之前的方法体。运行 `20261216-090030`，6 个 fork，带两个降级基准的 `main`（`96da4c1`）对比带它们的 `6f29929`（`338c7d1`），ns/op 1 / 4 线程：`AsyncBenchmark.resilience4cataFallback` 34.2 → 35.0（+0.8 ns）/ 35.1 → 35.8，每个 fork 都是 72 B；`resilience4cataTimeout` 8.6 → 8.8（+0.2 ns）/ 8.9 → 9.2；`pipelineFallback` 34.8 → 35.0 / 38.8 → 39.0，持平；`PipelineBenchmark.pipelineRetryCircuitBreaker` 两者都是 3.2 / 3.3。四线程时 `pipelineFallback` 在六个 fork 中有两个分配 96 B，其余 72 B，`main` 上也是如此。上方的 `DeadlineBenchmark` 表是在 `a310d06` 上测得的，没有在 `6f29929` 上重新运行。
- **截止时间在别处用过**，对同步调用已经没有可测量的开销（23.3 ns 对 22.8 ns）。包着超时的异步重试仍多出约 7 ns 和 16 B：超时必须在开始调用前读取线程的截止时间，以拒绝已经过期的调用；加上这次读取，重试编译后的异步路径超过了 JIT 内联已编译方法的大小上限（`InlineSmallCode`），于是生成方法中调用超时的 lambda 被分配（16 B），而不是被标量替换。在 Apple M1 笔记本上，`-XX:InlineSmallCode=2700` 让它回到 48 B。单独的异步超时或重试不受影响（见上方 `AsyncBenchmark`）。
- **在截止时间内**，策略会读取时钟来计算剩余时间：单线程下同步调用比没有截止时间多 45 ns，异步多 42 ns，对冲多 14 ns。

## `Pipeline` 的策略顺序，1.4.0（2026-12-15，AWS Graviton3） :id=pipeline-order

`Pipeline.Builder.order(...)`（[指南](guides/pipeline.md#changing-the-order)），用 `infra/bench.sh` 在 2 台 `c7g.xlarge` 机器上测量（JDK 21，`-prof gc`；校准基准在两台机器间的差异为 0.0 %），对比 `main`（`d22aaac`）与本次变更（`e83779b`）。`PipelineBenchmark`，成功路径；`*AllOrdered` 与 `*All` 的六个策略相同，只是熔断器移到了重试外面。单位 ns/op，1 / 4 个线程；每一行都是 0 B/op：

| Benchmark | Threads | `main` | `order(...)` change |
|---|---:|---:|---:|
| `pipelineRetryCircuitBreaker` | 1 / 4 | 3.2 / 3.4 | 3.4 / 3.4 |
| `pipelineFour` | 1 / 4 | 59.8 / 341.0 ± 42.0 | 60.5 / 304.2 ± 20.8 |
| `pipelineAll` | 1 / 4 | 74.4 / 347.2 ± 27.1 | 74.1 / 485.1 ± 69.3 |
| `pipelinePolluted` | 1 / 4 | 8.5 / 8.6 | 8.6 / 8.8 |
| `generatedAll` | 1 / 4 | 74.5 / 423.6 ± 24.2 | 73.4 / 459.3 ± 38.1 |
| `pipelineAllOrdered` | 1 / 4 | — | 89.6 / 406.1 ± 72.6 |
| `generatedAllOrdered` | 1 / 4 | — | 72.9 / 450.8 ± 27.4 |

- **默认顺序运行的代码与之前相同**：1 个线程时，所有 pipeline 行的差异都在 0.2 ns 或 2 % 以内。4 个线程时 `pipelineAll` 测得 347 → 485 ns，误差分别为 ± 27 和 ± 69 ns，而 `pipelineFour` 朝相反方向变化（341 → 304 ns），代码未被本次变更触及的 `generatedAll` 也上升了 8 %：这是竞争带来的噪声，而不是变更的开销。
- **在 `Pipeline` 中改变顺序，1 个线程时每次调用约多 15 ns**（同样六个策略，89.6 ns 对比默认顺序的 74.1 ns）。有序路径为每个策略经过一个通用的层方法，而不是默认顺序编译出的固定调用链。生成的代码不会为顺序付出任何代价：`generatedAllOrdered` 72.9 ns，`generatedAll` 73.4 ns。
- 任何顺序下都不分配内存。

## HTTP 负载测试（2026-12-18，AWS Graviton3） :id=http-load-test

上面各节以纳秒为单位测量一次经过策略的调用。本节要回答的是：在一个 HTTP 服务中，这些差异还能看出多少——在那里，一个请求还要付出一次网络往返、一个 HTTP 服务器、一个 HTTP 客户端和一个框架的开销。十四个服务通过配置相同的重试、熔断器、超时和舱壁隔离调用一个下游 stub，承受相同的 k6 负载，每个服务都运行在自己的机器上。

**服务**（`loadtest/`，不发布）。四种编写服务的方式，每种都分为不带韧性（*baseline*）、使用 resilience4cata 和使用 Resilience4j 2.4.0 三种，框架自带容错时再加上一种：

| 框架 | 服务器 | resilience4cata | Resilience4j | 框架自带 |
|---|---|---|---|---|
| 纯 Java | JDK `HttpServer`，每个请求一个虚拟线程 | 在注解接口上使用 `Resilient.of` | core 装饰器 | – |
| Spring Boot 4.2.0 | Tomcat 上的 MVC，虚拟线程 | `resilience4cata-spring`，注解类 | `resilience4j-spring-boot4`（切面） | – |
| Micronaut 4.10.24 | Netty，`@ExecuteOn(VIRTUAL)` | `resilience4cata-micronaut4`，注解类 | `resilience4j-micronaut`（拦截器） | `@CircuitBreaker`（micronaut-retry） |
| Quarkus 4.0.1 | Quarkus REST，`@RunOnVirtualThread` | 扩展，注解类 | 在 bean 中使用 core 装饰器（没有扩展） | SmallRye Fault Tolerance |

Spring Boot 4 是两个库都支持的最新版本线。选择 Micronaut 4.10 而不是 5：`resilience4j-micronaut` 是为 Micronaut 4 构建的，而 Micronaut 5 需要 Java 25，这里所有服务都运行在同一个 JDK 21 上。每个服务都用同一段代码（`DownstreamClient`：JDK 的 `HttpClient`，HTTP/1.1，2 s 的兜底超时）调用 stub 来响应 `GET /work`，返回 200；调用失败时返回 502，被策略拒绝时返回 503，超时时返回 504。

**配置**（`Settings.java`，所有库使用相同的常量；有一个测试用它们核对 Resilience4j 的属性文件）：重试 3 次尝试，固定间隔 5 ms，只针对失败的下游调用或超时；熔断器使用 50 次调用的计数窗口，窗口满后评估，失败率达到 50 % 时打开，打开 5 s 后放行 5 个探测调用；每次尝试超时 100 ms；舱壁隔离允许 100 个并发调用，不等待。所有库都按这个顺序嵌套（重试、熔断器、超时、舱壁隔离），这也是它们的默认顺序。

**公平性调整**（也写在每个服务的 Javadoc 中）：

- Resilience4j 的 `TimeLimiter` 只能对 future 计时。使用 core API 的服务把每次尝试提交给一个虚拟线程 executor 并等待它（`decorateFutureSupplier`，如其文档所示）；超时会取消 future，从而中断该次尝试并取消 HTTP 交换，与 resilience4cata 的中断效果相同。Spring Boot 和 Micronaut 的集成只对返回 `CompletionStage` 的方法应用 `@TimeLimiter`（否则 Micronaut 的集成会在公共 `ForkJoinPool` 上运行同步方法），因此它们的方法在虚拟线程上用 `supplyAsync` 发起调用，由控制器等待；取消该 future 不会中断任务，所以超时之后 HTTP 交换会一直持续到 stub 响应。
- Resilience4j 默认重试所有异常，其熔断器把舱壁隔离的拒绝记为失败：因此它的重试列出要重试的两种异常，熔断器忽略 `BulkheadFullException`，拒绝异常不带栈（`writableStackTraceEnabled(false)`），与 resilience4cata 一致。
- SmallRye Fault Tolerance：出于同样原因设置 `skipOn = BulkheadException`；在半开状态下它需要连续 5 次成功，第一次失败就重新打开，而其他库评估 5 次探测的失败率。
- Micronaut 只有重试和熔断器，且其熔断器没有窗口：一次在最后一次重试后仍失败的调用就会让它打开 5 s。它没有超时策略，因此改为把 HTTP 客户端的请求超时设为 100 ms；它也没有舱壁隔离。设置 `throwWrappedException = true` 让打开的熔断器抛出 `CircuitOpenException`，从而把拒绝与失败的调用区分开。
- 观察到但未调整：在 `resilience4j-micronaut` 中，重试的尝试不会再次经过内层拦截器。stub 在 300 ms 后才响应时，一次调用的第一次尝试在 100 ms 时超时，第二次尝试在总计约 430 ms 后返回 200（本地验证）。因此在该服务中，只有每次调用的第一次尝试受超时限制、计入熔断器并占用舱壁隔离。
- JDK HTTP 服务器默认开启 Nagle 算法，而 Tomcat 和 Netty 会关闭它：stub 和纯 Java 服务都以 `-Dsun.net.httpserver.nodelay=true` 运行。没有这个参数时，第一次运行中凡是路径经过 JDK 服务器的服务，中位数都在 46 到 91 ms，而加上后为 2.5 ms；那次运行已作废。

**机器**（`infra/loadtest/`，由 `infra/loadtest.sh` 驱动）。每个服务一个单元，三台按需机器：服务器（`c7g.xlarge`，4 个 Graviton3 核心）、负载生成器（`c7g.2xlarge`，k6 2.4.0）和 stub（`c7g.xlarge`，一个 2 ms 内响应的 JDK HTTP 服务器）。Amazon Linux 2023、Amazon Corretto 21，所有服务使用相同的 JVM 参数：`-Xms2g -Xmx2g -XX:+UseG1GC -XX:+AlwaysPreTouch`，并以默认设置开启 JFR 记录。

**负载**（`infra/loadtest/loadtest.js`），每个单元 10 分钟，以每秒 RATE 个请求的恒定到达率施压，并在每个阶段切换 stub 的模式：1 分钟预热；2 分钟*健康*；2 分钟*降级*（20 % 的下游调用失败，服务会重试）；1.5 分钟*故障*（所有下游调用失败：熔断器打开并拒绝）；1.5 分钟*缓慢*（stub 在 300 ms 后才响应，超过超时）；最后 2 分钟 `ramping-arrival-rate`：先以 RATE 运行 10 s（让缓慢阶段打开的熔断器重新关闭），再分 8 级、每级 13 s，用来找出每个服务能维持的最高速率。

**测量内容**（按阶段）：每个请求的延迟，不论状态码（k6）、实际达到的速率和各类结果；服务每个请求的 CPU 时间（用户态 + 内核态，每秒采样）；其分配速率（JFR 分配采样的权重之和，也包括虚拟线程）及 GC 停顿（JFR）。最高可持续速率是以至少 95 % 的目标速率完成、非 200 响应不超过 1 %、p99 不超过 100 ms 的最高一级。

**运行情况。** 该账号的按需实例配额为 64 个 vCPU，因此一次只能运行 4 个单元（每个 16 个 vCPU），14 个单元需要分 4 批、约 50 分钟，而不是同时运行：同一次运行中的各单元之间最多相隔 40 分钟，且位于不同的机器上。共进行了两次完整运行，代码相同（`f1cc31f0`），RATE 为每秒 2000 个请求，爬坡各级从 3 000 到 26 000：运行 A 按表格顺序，运行 B 按相反顺序，使每个单元与不同的批次同批。每一批都获得了 cluster 置放群组。表格来自运行 A；最后一张表把两次运行并列对比。此前的一次校准运行和第一次完整运行已作废：那次运行测到的是 JDK 服务器的 Nagle 算法（见上文的调整）。

健康的 stub（2 分钟，240 000 个请求）：

| 服务 | p50 ms | p99 ms | p99.9 ms | 200 / 502 / 503 / 504 | CPU ms/请求 | MB/s | GC 停顿 ms |
|---|---:|---:|---:|---:|---:|---:|---:|
| java-baseline | 2.44 | 2.58 | 3.16 | 240000 / 0 / 0 / 0 | 0.247 | 54.3 | 8.6 |
| java-cata | 2.41 | 2.53 | 3.32 | 239957 / 0 / 0 / 0 | 0.223 | 55.9 | 8.2 |
| java-r4j | 2.43 | 2.56 | 2.99 | 240001 / 0 / 0 / 0 | 0.243 | 56.4 | 7.5 |
| spring-baseline | 2.44 | 2.59 | 4.02 | 240000 / 1 / 0 / 0 | 0.274 | 55.4 | 13.3 |
| spring-cata | 2.43 | 2.57 | 3.32 | 240001 / 0 / 0 / 0 | 0.263 | 57.8 | 11.5 |
| spring-r4j | 2.60 | 2.84 | 3.39 | 240002 / 0 / 0 / 0 | 0.438 | 73.0 | 12.9 |
| micronaut-baseline | 2.41 | 2.53 | 3.61 | 239999 / 0 / 0 / 0 | 0.211 | 41.3 | 14.7 |
| micronaut-cata | 2.43 | 2.55 | 3.49 | 240000 / 0 / 0 / 0 | 0.233 | 41.8 | 6.9 |
| micronaut-r4j | 2.48 | 2.65 | 3.37 | 240001 / 1 / 0 / 0 | 0.321 | 49.8 | 11.1 |
| micronaut-builtin | 2.41 | 2.53 | 3.47 | 240001 / 0 / 0 / 0 | 0.216 | 47.7 | 7.4 |
| quarkus-baseline | 2.43 | 2.56 | 3.06 | 240000 / 1 / 0 / 0 | 0.236 | 45.7 | 9.2 |
| quarkus-cata | 2.42 | 2.55 | 3.35 | 240000 / 0 / 0 / 0 | 0.229 | 46.8 | 17.8 |
| quarkus-r4j | 2.43 | 2.55 | 3.50 | 240000 / 0 / 0 / 0 | 0.244 | 48.8 | 13.5 |
| quarkus-smallrye | 2.44 | 2.57 | 3.59 | 240001 / 0 / 0 / 0 | 0.243 | 50.4 | 19.0 |

降级的 stub，20 % 的下游调用失败：

| 服务 | p50 ms | p99 ms | p99.9 ms | 200 / 502 / 503 / 504 | CPU ms/请求 | MB/s | GC 停顿 ms |
|---|---:|---:|---:|---:|---:|---:|---:|
| java-baseline | 2.44 | 2.59 | 3.49 | 191840 / 48161 / 0 / 0 | 0.255 | 54.0 | 9.1 |
| java-cata | 2.40 | 17.09 | 17.22 | 218106 / 1866 / 20030 / 0 | 0.254 | 60.6 | 9.3 |
| java-r4j | 2.44 | 17.18 | 17.33 | 238110 / 1887 / 4 / 0 | 0.298 | 65.7 | 10.6 |
| spring-baseline | 2.44 | 2.59 | 3.42 | 192055 / 47946 / 0 / 0 | 0.274 | 55.6 | 15.8 |
| spring-cata | 2.44 | 17.16 | 17.31 | 237987 / 2009 / 6 / 0 | 0.305 | 65.6 | 10.9 |
| spring-r4j | 2.61 | 17.74 | 18.04 | 238009 / 1983 / 8 / 0 | 0.512 | 85.9 | 20.2 |
| micronaut-baseline | 2.41 | 2.53 | 3.15 | 191989 / 48012 / 0 / 0 | 0.215 | 41.4 | 15.4 |
| micronaut-cata | 2.44 | 17.16 | 17.29 | 238191 / 1803 / 7 / 0 | 0.283 | 49.7 | 7.1 |
| micronaut-r4j | 2.51 | 17.38 | 17.58 | 237937 / 2027 / 0 / 0 | 0.383 | 59.7 | 17.1 |
| micronaut-builtin | 0.13 | 2.43 | 9.89 | 3289 / 42 / 236670 / 0 | 0.064 | 14.4 | 1.9 |
| quarkus-baseline | 2.43 | 2.57 | 3.43 | 191898 / 48044 / 0 / 0 | 0.241 | 45.8 | 7.3 |
| quarkus-cata | 2.43 | 17.13 | 17.26 | 238068 / 1931 / 2 / 0 | 0.272 | 54.7 | 17.9 |
| quarkus-r4j | 2.45 | 17.23 | 17.39 | 238012 / 1984 / 5 / 0 | 0.307 | 57.5 | 21.2 |
| quarkus-smallrye | 2.48 | 17.29 | 17.46 | 238089 / 1908 / 5 / 0 | 0.319 | 59.7 | 23.5 |

故障，所有下游调用都失败：

| 服务 | p50 ms | p99 ms | p99.9 ms | 200 / 502 / 503 / 504 | CPU ms/请求 | MB/s | GC 停顿 ms |
|---|---:|---:|---:|---:|---:|---:|---:|
| java-baseline | 2.46 | 2.60 | 2.99 | 5 / 179996 / 0 / 0 | 0.257 | 54.1 | 6.5 |
| java-cata | 0.13 | 0.19 | 0.40 | 0 / 0 / 179999 / 0 | 0.052 | 20.9 | 1.4 |
| java-r4j | 0.14 | 0.23 | 0.46 | 0 / 0 / 180000 / 0 | 0.056 | 22.4 | 1.3 |
| spring-baseline | 2.45 | 2.60 | 3.50 | 6 / 179995 / 0 / 0 | 0.276 | 55.4 | 6.5 |
| spring-cata | 0.16 | 0.24 | 0.54 | 0 / 0 / 180001 / 0 | 0.104 | 22.0 | 1.6 |
| spring-r4j | 0.26 | 0.36 | 0.81 | 0 / 0 / 180000 / 0 | 0.204 | 37.7 | 3.3 |
| micronaut-baseline | 2.42 | 2.54 | 3.29 | 4 / 179998 / 0 / 0 | 0.222 | 41.6 | 11.6 |
| micronaut-cata | 0.13 | 0.19 | 0.50 | 0 / 0 / 179900 / 0 | 0.054 | 9.1 | 1.7 |
| micronaut-r4j | 0.15 | 0.22 | 0.87 | 0 / 106 / 179896 / 0 | 0.077 | 22.7 | 5.7 |
| micronaut-builtin | 0.13 | 0.20 | 0.61 | 0 / 122 / 179826 / 0 | 0.058 | 13.8 | 1.6 |
| quarkus-baseline | 2.45 | 2.59 | 3.25 | 5 / 179977 / 0 / 0 | 0.253 | 45.8 | 6.2 |
| quarkus-cata | 0.13 | 0.20 | 0.95 | 0 / 0 / 179981 / 0 | 0.054 | 12.9 | 3.4 |
| quarkus-r4j | 0.13 | 0.18 | 0.56 | 0 / 0 / 180001 / 0 | 0.057 | 14.6 | 1.8 |
| quarkus-smallrye | 0.14 | 0.21 | 0.54 | 0 / 0 / 180000 / 0 | 0.066 | 18.8 | 1.9 |

缓慢的 stub，每次调用 300 ms：

| 服务 | p50 ms | p99 ms | p99.9 ms | 200 / 502 / 503 / 504 | CPU ms/请求 | MB/s | GC 停顿 ms |
|---|---:|---:|---:|---:|---:|---:|---:|
| java-baseline | 300.45 | 300.62 | 305.48 | 178898 / 0 / 0 / 0 | 0.264 | 54.5 | 23.6 |
| java-cata | 0.12 | 0.18 | 0.40 | 0 / 0 / 180000 / 0 | 0.053 | 20.8 | 2.7 |
| java-r4j | 0.14 | 0.22 | 0.44 | 0 / 0 / 180001 / 0 | 0.052 | 22.4 | 3.0 |
| spring-baseline | 300.45 | 300.61 | 304.88 | 178883 / 0 / 0 / 0 | 0.274 | 56.4 | 36.2 |
| spring-cata | 0.16 | 0.24 | 0.49 | 0 / 0 / 180001 / 0 | 0.104 | 22.0 | 3.1 |
| spring-r4j | 0.25 | 0.36 | 0.74 | 0 / 0 / 180001 / 0 | 0.200 | 37.7 | 5.2 |
| micronaut-baseline | 300.43 | 300.58 | 303.13 | 178773 / 0 / 0 / 0 | 0.239 | 41.9 | 17.3 |
| micronaut-cata | 0.13 | 0.18 | 0.39 | 0 / 0 / 180001 / 0 | 0.053 | 9.0 | 0 |
| micronaut-r4j | 0.15 | 0.22 | 0.42 | 90 / 0 / 179910 / 0 | 0.075 | 22.6 | 1.9 |
| micronaut-builtin | 0.14 | 99.77 | 100.37 | 0 / 0 / 176368 / 3229 | 0.070 | 14.6 | 2.0 |
| quarkus-baseline | 300.44 | 300.60 | 304.04 | 178864 / 0 / 0 / 0 | 0.243 | 46.8 | 28.4 |
| quarkus-cata | 0.13 | 0.20 | 0.42 | 0 / 0 / 180000 / 0 | 0.053 | 12.9 | 1.7 |
| quarkus-r4j | 0.13 | 0.18 | 0.37 | 0 / 0 / 179999 / 0 | 0.055 | 14.6 | 2.0 |
| quarkus-smallrye | 0.14 | 0.21 | 0.50 | 0 / 0 / 179999 / 0 | 0.067 | 18.8 | 1.8 |

爬坡：以至少 95 % 的目标速率完成、非 200 响应不超过 1 %、p99 不超过 100 ms 的最高一级：

| 服务 | 可持续 rps | 该级的 p99 ms |
|---|---:|---:|
| java-baseline | 18000 | 5.01 |
| java-cata | 22000 | 5.29 |
| java-r4j | 18000 | 4.69 |
| spring-baseline | 18000 | 6.06 |
| spring-cata | 18000 | 5.29 |
| spring-r4j | 12000 | 4.69 |
| micronaut-baseline | 18000 | 4.42 |
| micronaut-cata | 18000 | 4.13 |
| micronaut-r4j | 18000 | 6.90 |
| micronaut-builtin | 18000 | 3.80 |
| quarkus-baseline | 18000 | 5.71 |
| quarkus-cata | 22000 | 5.14 |
| quarkus-r4j | 18000 | 4.43 |
| quarkus-smallrye | 18000 | 5.58 |

运行 A / 运行 B，两次运行之间变化最大的数字：

| 服务 | CPU ms/请求 健康 | CPU ms/请求 降级 | MB/s 健康 | MB/s 降级 | 可持续 rps |
|---|---:|---:|---:|---:|---:|
| java-baseline | 0.247 / 0.223 | 0.255 / 0.230 | 54.3 / 53.9 | 54.0 / 53.7 | 18000 / 18000 |
| java-cata | 0.223 / 0.258 | 0.254 / 0.309 | 55.9 / 54.8 | 60.6 / 63.0 | 22000 / 18000 |
| java-r4j | 0.243 / 0.256 | 0.298 / 0.313 | 56.4 / 56.8 | 65.7 / 65.0 | 18000 / 18000 |
| spring-baseline | 0.274 / 0.315 | 0.274 / 0.331 | 55.4 / 57.9 | 55.6 / 57.9 | 18000 / 18000 |
| spring-cata | 0.263 / 0.275 | 0.305 / 0.319 | 57.8 / 57.5 | 65.6 / 65.7 | 18000 / 18000 |
| spring-r4j | 0.438 / 0.374 | 0.512 / 0.431 | 73.0 / 69.9 | 85.9 / 82.0 | 12000 / 15000 |
| micronaut-baseline | 0.211 / 0.217 | 0.215 / 0.235 | 41.3 / 41.2 | 41.4 / 41.6 | 18000 / 22000 |
| micronaut-cata | 0.233 / 0.233 | 0.283 / 0.281 | 41.8 / 42.3 | 49.7 / 50.3 | 18000 / 18000 |
| micronaut-r4j | 0.321 / 0.281 | 0.383 / 0.339 | 49.8 / 49.1 | 59.7 / 59.0 | 18000 / 18000 |
| micronaut-builtin | 0.216 / 0.248 | 0.064 / 0.064 | 47.7 / 49.3 | 14.4 / 14.8 | 18000 / 15000 |
| quarkus-baseline | 0.236 / 0.254 | 0.241 / 0.256 | 45.7 / 46.6 | 45.8 / 46.6 | 18000 / 18000 |
| quarkus-cata | 0.229 / 0.230 | 0.272 / 0.289 | 46.8 / 46.6 | 54.7 / 54.8 | 22000 / 22000 |
| quarkus-r4j | 0.244 / 0.246 | 0.307 / 0.303 | 48.8 / 48.9 | 57.5 / 55.9 | 18000 / 22000 |
| quarkus-smallrye | 0.243 / 0.244 | 0.319 / 0.270 | 50.4 / 50.8 | 59.7 / 53.0 | 18000 / 12000 |

**运行 C**（2026-12-19）：只运行三个 Java 单元，并在另一组机器上再运行一次 `java-cata`，代码和负载相同，一批完成：

| 服务 | 健康 p50 / p99 ms | 健康 CPU ms/请求 | 健康 MB/s | 降级 p99 ms | 降级 200 / 502 / 503 | 降级 CPU ms/请求 | 降级 MB/s |
|---|---:|---:|---:|---:|---:|---:|---:|
| java-baseline | 2.42 / 2.56 | 0.228 | 54.1 | 2.59 | 192244 / 47756 / 0 | 0.248 | 54.0 |
| java-cata | 2.42 / 2.56 | 0.234 | 55.1 | 17.15 | 238087 / 1907 / 7 | 0.282 | 63.2 |
| java-cata (2) | 2.41 / 2.54 | 0.228 | 54.6 | 17.15 | 238087 / 1901 / 13 | 0.291 | 62.3 |
| java-r4j | 2.45 / 2.59 | 0.266 | 57.1 | 17.27 | 238102 / 1895 / 2 | 0.318 | 66.4 |

降级阶段没有任何熔断器打开；两个 `java-cata` 单元在健康阶段每个请求的 CPU 相差 0.006 ms，在降级阶段相差 0.009 ms，小于运行 A 和 B 之间的差距。

运行结果说明：

- **健康请求的开销有无 resilience4cata 都一样。** 除一个服务外，所有服务在两次运行中的中位数都是 2.4 到 2.5 ms，p99 为 2.5 到 2.7 ms；stub 本身就需要 2 ms 才响应。同一服务在两次运行之间，每个请求的 CPU 时间最多相差 16 %（`java-cata` 0.223 / 0.258 ms，`spring-baseline` 0.274 / 0.315 ms），与使用 resilience4cata 的服务和其 baseline 之间的任何差距一样大；分配更稳定（两次运行之间约相差 2.5 MB/s），与 baseline 相差 −0.4 到 +2.4 MB/s，即每个请求最多 1 200 字节，而 baseline 每个请求分配 21 000 到 29 000 字节。上面各节中策略之间相差的几十纳秒，在 HTTP 服务器、HTTP 客户端和框架每个请求 220 到 320 µs 的 CPU 时间面前消失不见。
- **能看出来的是集成调用方法的方式。** `spring-r4j` 和 `micronaut-r4j` 为调用单独创建一个 future，这是它们的 `@TimeLimiter` 生效的唯一方式：在两次运行中，`spring-r4j` 每个请求比 `spring-baseline` 多花 0.06 到 0.16 ms 的 CPU（+19 % 到 +60 %），多分配 12 到 18 MB/s，中位数高 0.04 到 0.16 ms；`micronaut-r4j` 多花 0.06 到 0.11 ms 的 CPU，多分配 8 MB/s。Resilience4j 的 core API（`java-r4j`、`quarkus-r4j`）和 SmallRye Fault Tolerance 在 CPU 上与 resilience4cata 的差距在噪声范围内，分配多 0.5 到 4 MB/s。
- **stub 出故障时，所有使用窗口式熔断器的服务表现相同。** 降级：约 0.8 % 的调用三次尝试都失败（502），p99 变为 17 ms（两次重试）。在运行 A 中，`java-cata` 还以 503 响应了 20 030 个请求：它的熔断器打开了两次、每次 5 s，而在 20 % 的失败率下，这需要 50 次尝试中有 25 次失败；运行 B 只有 7 次拒绝，与两次运行中的其他所有服务一样。这是偶然，而不是停顿：该阶段没有任何请求超过 23.5 ms，因此没有任何尝试超时；JFR 记录在两次打开（240 s 和 277 s，每次 5 s 后关闭）之前都没有 GC 停顿，CPU 和每秒失败数也没有任何异常。当每次尝试以 20 % 的概率独立失败时，50 次调用的计数窗口有时会包含 25 次失败：输入相同的随机序列时，resilience4cata 的窗口和 Resilience4j 2.4.0 的熔断器会在相同的尝试处打开，平均每个降级阶段 0.14 次（模拟了 2 000 个阶段，每个 300 000 次尝试），因此在运行 A 和 B 中使用窗口式熔断器的 18 个降级阶段里，预期约有 2.6 次打开，实际看到 2 次。原因在于配置——50 次调用的窗口、50 % 的阈值，对比 20 % 的失败率——所有库都相同；更大的窗口会让这种情况更少见。只运行 Java 单元的一次运行（运行 C，见下文）没有再出现这种情况。故障和缓慢阶段：熔断器在最初几次尝试内打开，拒绝耗时 0.13 到 0.26 ms。一次拒绝的 CPU 开销在各处都是 0.05 到 0.08 ms，只有 Spring Boot 例外（resilience4cata 为 0.10 到 0.12 ms，Resilience4j 为 0.16 到 0.20 ms），分配从 9 MB/s（`micronaut-cata`）到 38 MB/s（`spring-r4j`）不等。
- **Micronaut 自带的熔断器表现不同，这是设计使然。** 它没有窗口，一次三次尝试都失败的调用就会让它打开，而在降级的 stub 下这每隔几毫秒就会发生一次：两次运行中它分别拒绝了 98.6 % 和 99.1 % 的请求，而其他服务完成了 99.2 %。在缓慢阶段，它的探测调用要等到客户端 100 ms 的超时（3 200 个 504 响应，p99 为 100 ms），因为它没有能让它们更早失败的超时策略。
- **爬坡无法给服务排名。** 每个服务都能维持每秒 12 000 到 22 000 个请求，大致相当于 4 个核心在每个请求 0.22 到 0.32 ms CPU 下的能力；同一服务在两次运行之间相差一到两级（`quarkus-smallrye` 18 000 / 12 000，`micronaut-baseline` 18 000 / 22 000），而各级之间相差 3 000 到 4 000。超过极限后，带舱壁隔离的服务会迅速拒绝多余的请求（503），而 baseline 跟不上到达速率；因此前者的峰值接近爬坡的 26 000，后者接近 18 000。26 000 是否也接近一台 k6 机器能发出的上限，没有测量。

### 廉价的受保护调用（2026-12-20） :id=http-cheap-call

在 2 ms 的下游之后，策略的开销被每个请求 220 到 320 µs 的 CPU 淹没。本次运行去掉下游，看受保护调用很廉价时策略的开销是否显现。四个框架的 12 个服务（baseline、resilience4cata、Resilience4j；不含框架自带的）分两个阶段运行，在每个单元中依次进行，每个阶段使用新的 JVM：

- **local**：完全没有下游。设置 `DOWNSTREAM_URL=local` 后，受保护的方法以随机键在一个 `HashMap` 中查找 1 024 个预先构建的字符串之一，不分配任何内存，仍经过同样的重试、熔断器、超时和舱壁隔离，因此一个请求的开销是 HTTP 服务器、框架和策略。stub 处于空闲。
- **zero**：原有的端点，stub 不增加任何延迟。

机器、JVM 参数、设置和代码与上文相同。每个阶段运行 `loadtest.js` 的 `PROFILE=cheap`：45 s 预热，90 s 固定速率（表中的 *healthy* 阶段），以及 2 分钟的爬坡（先以固定速率 10 s，然后 8 级各 13 s，分别为每秒 6 000、10 000、14 000、18 000、24 000、30 000、38 000 和 46 000 个请求）。固定速率对同一框架、同一阶段的所有服务相同，低于一次短校准中三者里最慢者开始失败的位置（四个 Resilience4j 单元，39 s 的爬坡）：local 为 20 000（纯 Java 和 Spring Boot）和 32 000（Micronaut 和 Quarkus）；zero 为 12 000（纯 Java 和 Micronaut）、8 000（Spring Boot）和 14 000（Quarkus）。`java-cata`、`java-r4j`、`spring-cata` 和 `spring-r4j` 在同一次运行中各在独立的机器上运行了两次，以显示噪声。纯 Java 服务的 local 阶段最初以 32 000 运行，在完整时长下证明超出了它们的极限（p50 为 5 到 174 ms，数万次到达被丢弃，baseline 也是如此）；该阶段在另一次单独运行中以 20 000 重做，下面是那次的数据。

local 阶段，没有下游：

| 服务 | rps | p50 / p99 / p99.9 ms | CPU ms/请求 | MB/s | GC 暂停 ms | 可持续 rps |
|---|---:|---:|---:|---:|---:|---:|
| java-baseline | 19995 | 0.17 / 0.36 / 1.02 | 0.050 | 358.1 | 33.5 | 46000 |
| java-cata | 19997 | 0.16 / 0.33 / 0.75 | 0.051 | 377.9 | 36.0 | 46000 |
| java-cata (2) | 19997 | 0.16 / 0.35 / 1.01 | 0.052 | 380.8 | 37.8 | 46000 |
| java-r4j | 19986 | 0.18 / 0.48 / 1.87 | 0.077 | 410.1 | 35.9 | 46000 |
| spring-baseline | 19991 | 0.13 / 0.39 / 2.14 | 0.063 | 194.6 | 52.1 | 46000 |
| spring-cata | 19994 | 0.13 / 0.31 / 1.41 | 0.061 | 198.7 | 54.6 | 46000 |
| spring-cata (2) | 19994 | 0.12 / 0.29 / 1.19 | 0.058 | 200.3 | 49.2 | 46000 |
| spring-r4j | 19985 | 0.21 / 0.86 / 3.83 | 0.128 | 384.3 | 120.7 | 30000 |
| spring-r4j (2) | 19984 | 0.21 / 0.76 / 3.73 | 0.126 | 366.9 | 117.7 | 30000 |
| micronaut-baseline | 31986 | 0.12 / 0.28 / 2.29 | 0.040 | 143.2 | 38.2 | 46000 |
| micronaut-cata | 31987 | 0.12 / 0.28 / 1.98 | 0.041 | 148.3 | 18.5 | 46000 |
| micronaut-r4j | 31988 | 0.16 / 0.38 / 2.37 | 0.077 | 263.7 | 35.4 | 46000 |
| quarkus-baseline | 31987 | 0.13 / 0.34 / 1.86 | 0.041 | 205.4 | 30.5 | 46000 |
| quarkus-cata | 31991 | 0.13 / 0.31 / 2.28 | 0.044 | 212.7 | 31.8 | 46000 |
| quarkus-r4j | 31991 | 0.14 / 0.33 / 2.15 | 0.064 | 252.4 | 23.7 | 46000 |

zero 阶段，stub 不增加延迟：

| 服务 | rps | p50 / p99 / p99.9 ms | CPU ms/请求 | MB/s | GC 暂停 ms | 可持续 rps |
|---|---:|---:|---:|---:|---:|---:|
| java-baseline | 11924 | 0.64 / 3.62 / 94.16 | 0.246 | 557.3 | 224.8 | 18000 |
| java-cata | 11998 | 0.48 / 1.55 / 3.53 | 0.223 | 437.3 | 57.9 | 18000 |
| java-cata (2) | 11997 | 0.44 / 1.29 / 3.70 | 0.220 | 426.9 | 63.5 | 18000 |
| java-r4j | 11995 | 0.49 / 1.99 / 7.18 | 0.232 | 462.2 | 68.0 | 18000 |
| java-r4j (2) | 11996 | 0.46 / 1.70 / 5.72 | 0.233 | 442.8 | 57.2 | 18000 |
| spring-baseline | 7997 | 0.48 / 1.51 / 5.31 | 0.286 | 229.0 | 70.3 | 18000 |
| spring-cata | 7997 | 0.41 / 0.66 / 2.35 | 0.257 | 223.8 | 38.7 | 18000 |
| spring-cata (2) | 7999 | 0.39 / 0.64 / 2.05 | 0.257 | 224.4 | 37.9 | 18000 |
| spring-r4j | 7998 | 0.56 / 1.18 / 4.30 | 0.342 | 281.3 | 73.0 | 14000 |
| spring-r4j (2) | 7998 | 0.52 / 1.02 / 3.61 | 0.333 | 293.7 | 61.0 | 14000 |
| micronaut-baseline | 11975 | 0.47 / 2.01 / 12.57 | 0.217 | 253.3 | 112.1 | 18000 |
| micronaut-cata | 11996 | 0.42 / 0.74 / 1.93 | 0.204 | 254.9 | 34.0 | 18000 |
| micronaut-r4j | 11999 | 0.50 / 1.01 / 2.61 | 0.242 | 290.1 | 43.1 | 18000 |
| quarkus-baseline | 13883 | 0.54 / 6.74 / 146.82 | 0.209 | 327.2 | 283.9 | 18000 |
| quarkus-cata | 13997 | 0.48 / 1.06 / 2.46 | 0.204 | 332.7 | 40.7 | 18000 |
| quarkus-r4j | 13995 | 0.45 / 0.92 / 2.51 | 0.203 | 346.2 | 45.1 | 24000 |

两个固定速率阶段的所有请求都返回 200，只有 local 阶段两个 `spring-r4j` 单元分别有 16 次和 64 次拒绝（503），zero 阶段 `java-r4j` 有 94 次。

廉价调用说明了什么：

- **没有下游时，resilience4cata 的 CPU 开销仍然无法与噪声区分。** 一个请求的 CPU 为 0.040 到 0.063 ms，比在 2 ms stub 之后少五倍，使用 resilience4cata 的服务与其 baseline 相差 −0.005 到 +0.003 ms；同一服务的两个单元相差 0.001 到 0.003 ms。在框架中每个请求的内存分配增加 0.15 到 0.3 KB，纯 Java 中增加 1.0 到 1.1 KB；p50 和 p99 不变。
- **Resilience4j 现在显现出来了，在每个框架中都是。** 通过其核心 API（`java-r4j`、`quarkus-r4j`），每个请求比 baseline 多 0.023 到 0.027 ms 的 CPU（+54 到 +56 %），Micronaut 中多 0.037 ms（+93 %），Spring Boot 中多 0.063 到 0.065 ms（+100 到 +103 %，两个单元皆然）；而同一服务两个单元之间只差 0.003 ms，且低于上文运行 A 与 B 之间 CPU 16 % 的波动（在此开销下为 0.008 ms）；在 2 ms stub 之后，核心 API 仍在噪声范围内。它每个请求多分配 1.5 KB（Quarkus）到 8.6–9.5 KB（Spring Boot），p99 在纯 Java（0.48 对 0.33 到 0.36 ms）、Spring Boot（0.76 到 0.86 对 0.29 到 0.39 ms）和 Micronaut（0.38 对 0.28 ms）中更高，Quarkus 中则不然。数十微秒远多于上文各节中策略之间相差的数十纳秒：最可能的原因（本次运行未单独验证）是 Resilience4j 施加超时的方式，即每次调用都在另一个（虚拟）线程上使用一个 future，而 resilience4cata 不需要这样做。
- **吞吐量只区分出了 Spring Boot。** 除 `spring-r4j` 外，所有 local 服务都承受住了爬坡的最后一级，每秒 46 000 个请求（实际峰值约 45 600）：这是负载生成器的极限，不是服务的极限。`spring-r4j` 在两个单元中都承受住了 30 000，其他服务至少 46 000。
- **一旦有下游调用，即使是 0 ms，HTTP 客户端也占主导。** CPU 升至每个请求 0.20 到 0.34 ms。resilience4cata 对 Resilience4j：纯 Java 0.220 到 0.223 对 0.232 到 0.233 ms（均重复测量，约 5 %），Spring Boot 0.257 对 0.333 到 0.342 ms，Micronaut 0.204 对 0.242 ms，Quarkus 0.204 对 0.203 ms。除 `spring-r4j`（14 000，两个单元）和 `quarkus-r4j`（24 000，一个单元；各级之间相差 4 000 到 6 000）外，所有服务都承受住了每秒 18 000 个请求。
- **zero 阶段的 baseline 尾部延迟更差，原因不明。** `java-baseline`、`micronaut-baseline` 和 `quarkus-baseline` 的 p99.9 为 13 到 147 ms，GC 暂停为 112 到 284 ms，而使用 resilience4cata 的服务为 2 到 4 ms 和 34 到 64 ms；`java-baseline` 每个请求还比 `java-cata` 多分配约 10 KB，并丢弃了 6 885 次到达；`spring-baseline` 较轻（p99 1.51 对 0.64 到 0.66 ms）。每个 baseline 只运行了一次，原因也未调查，因此本次运行并不能说明带韧性的服务比不带的更快；它们在那里少用的 0.005 到 0.03 ms CPU 也在这一差异可以解释的范围内。

## 发布前 1.4.0 与 1.3.0 对比（2026-12-21，AWS Graviton3） :id=release-1-4-final

再次运行全部基准测试，由 `infra/bench.sh v1.3.0 636d2a41` 在 19 台 `c7g.xlarge` 上运行（JDK 21；校准基准在各机器间的离散度为 0.6 %）：536 个“基准测试 × 线程数”单元，每个 3 个 fork，两个版本在同一台机器上运行。`636d2a41` 是包含 1.4.0 自[第一次完整运行](#release-1-4)以来新增全部内容的 `main`：截止时间、`@Timeout(total)`、尝试计数和 `Pipeline` 的顺序。

**比 1.3.0 更快**，超出误差且变化 5 % 或以上的项：

| | 线程数 | 1.3.0 | 1.4.0 |
|---|---:|---:|---:|
| 异步重试，第一次尝试已完成 | 1 | 24.8 ns | **8.6 ns** |
| 异步重试 + 断路器 + 超时 + 舱壁 | 1 | 87.9 ns | **68.3 ns** |
| 异步限流器 | 4 | 1093.8 ns | **267.6 ns** |
| `Mono` 重试 | 1 | 140.7 ns | **115.9 ns** |
| `Mono` 重试 + 断路器 + 超时 + 舱壁 | 1 | 201.0 ns | **172.2 ns** |
| `Mono` 限流器 | 4 | 1128.2 ns | **381.9 ns** |
| `Flux` 重试 + 断路器 + 超时 + 舱壁 | 1 | 755.3 ns | **704.9 ns** |
| `Flux` 限流器 | 4 | 896.6 ns | **409.9 ns** |

**比 1.3.0 更慢**，超出误差的项：

- **耗尽的限流器的一次拒绝，34 → 68 ns**，一个和四个线程均如此：这是[其修复](#rate-limiter-clock-first)带来的第二次时钟读取，符合预期。
- **失败一次后重试的调用，多 0.2 到 0.7 ns**：6.9 → 7.6 ns（`RetryBenchmark`，一个线程），子类风格 6.0 → 6.3 ns，Spring Boot 6.1 → 6.3 ns，Micronaut 10.2 → 10.7 ns。循环现在携带尝试的开始时间，`onFailure` 和 `pause` 会检查是否在计数尝试（[尝试计数](#attempt-metrics)）。第一次尝试就成功的调用开销不变。在 Apple M1 上，Quarkus 的 bean 测得 6.8 → 7.2 ns，同样是 0.35 ns。
- **Quarkus 的重试调用，一个线程下 6.2 → 9.5 ns**：只出现在这些机器上。同样的生成代码在 Spring Boot 中只多 0.2 ns，在 Apple M1 上的 Quarkus 中多 0.35 ns（两次各 2 个 fork 的运行，交替两个版本）。两次构建之间 Quarkus 也从 4.0.0 升级到了 4.0.2。
- **六个策略的 `Pipeline`（`pipelineAll`），一个线程下 73.7 → 80.7 ns**：即[尝试计数](#attempt-metrics)中描述的内联竞争，始于那次改动（2026-12-16 在 `e496dbc` 与 `a73cb014` 之间为 74.2 → 81.3 ns）。相同策略的生成代码在误差范围内（73.6 → 75.7 ± 3.5 ns），在 Apple M1 上 `pipelineAll` 在那次改动之前测得 50.4 ns，之后 50.3 ns（两次运行，各 2 个 fork）。1.4.0 不做修复：没有能复现它的机器，改动只会把竞争挪到别处。
- **框架 bean 中的异步超时，3.7 → 3.9 到 4.0 ns**（Micronaut 中 4.2 → 4.5 ns），同步超时在一个线程下 22.2 → 23.0 ns。超时现在还会检查是否有截止时间，在从未打开过截止时间时只是一次静态字段读取；这次运行没有确认它是否就是原因。
- 四个线程下，`pipelineFour`、`pipelineAll` 和 `generatedAll` 上升了 26 % 到 31 %，误差最高达 ± 95 ns，而同样的行在一个线程下没有变化：即[策略顺序](#pipeline-order)中已经见过的争用噪声。

**与 Resilience4j 2.4.0 对比**：按名称配对的全部 142 对（同一个类和线程数，`resilience4cataX` 对 `resilience4jX`）中，resilience4cata 都更快。差距最小的：一个线程下有空闲槽位的等待舱壁（18.6 对 20.1 ns），一个线程下包裹 `Flux` 的限流器（227.0 对 234.2 ns），以及触发的对冲（1060.3 对 1067.5 µs，其中大部分时间是对冲延迟）。

## 内存分配门禁 :id=allocation-gate

共享 CI runner 上的计时是噪声，但每次操作分配的字节数不是，因此 CI 以它为门禁。`./gradlew :benchmark:allocationCheck` 以简短的设置、三个 fork 运行 `benchmark/allocation-budgets.properties` 中列出的每个基准测试（`-f 3 -wi 3 -w 200ms -i 3 -r 200ms -t 1 -prof gc`），如果分配最少的那个 fork 达到其预算 + 1 B/op，或者某个基准测试从结果中缺失，就会失败。用三个 fork 是因为 C2 在每个 JVM 中只决定一次是否对某个对象做标量替换：一个 fork 在每次迭代中保持相同的字节数，而下一个 fork 可能多分配一两个对象。在 CI runner（x86）上，单 fork 门禁的 21 次运行测得 `FluxBenchmark.resilience4cataPipelineStack` 为 696、728、752 和 776 B，`resilience4cataTimeout` 为 384 到 440 B，因此门禁时不时会因为根本没有分配的改动而失败；更长的预热反而让每个 fork 都落在较高的值上（Apple M1）。代码开始进行的内存分配会在每个 fork 中显现，因此最低的 fork 仍然能捕获它。表格显示每个 fork 的字节数。它会打印一张表格并写入 `benchmark/build/jmh/allocation-report.md`；`alloc-gate` workflow 在每个 PR 上运行它。添加一个基准测试只需一行：`<BenchmarkClass>.<method> = <bytes per op>`。如果一个基准测试的各个 fork 经常分成两个值，可以让它运行更多 fork：一行 `extraForks.<BenchmarkClass>.<method> = <forks>` 会让它再运行这么多个 fork（`allocationExtraForks`），最低的 fork 从所有 fork 中选取。`AsyncBenchmark.pipelineFallback` 运行五个 fork：它测得 72 或 96 B（1.3.0 的代码也是如此），在 CI runner 上大约十个 fork 中有四个落在 96 B，因此曾经出现过三个 fork 全部落在 96 B 的情况。

预算：每个同步成功和拒绝路径都是 0 B/op（重试、熔断器 计数/时间/打开、限流器 空闲/耗尽、舱壁隔离 空闲/已满/等待、超时、分类器、生成的代码和 `Pipeline`（包括 `run` 和捕获变量的 lambda）、子类和包装器）。异步路径会分配它们的 future：重试 48 B；自 0.11.0 起，熔断器、舱壁隔离、限流器、自适应限流和超时在已完成 stage 上为 24 B（一个已完成的副本）（[见上文](#flux-and-done-stages)），四策略组合为 152 B（之前为 200 B）；pending stage 上的超时为 200 B（测得 191–192 B；定时器线程的共享工作会有几个字节的波动，8 B 的余量仍少于每次调用一个对象）。于 2026-10-24 在本地 JDK 21（Apple M1）上测量。`CircuitBreakerBenchmark.*Open`（熔断器被强制打开，每次调用都被拒绝）是为门禁而加的；为了公平，Resilience4j 在那里设置了 `writableStackTraceEnabled(false)`。

## 浸泡测试（soak test） :id=soak-test

每次调用泄漏几个字节，或者每个曾经调用过的线程泄漏一个对象，在只运行几秒钟的测试中是看不出来的。`./gradlew :examples:soakTest -Psoak.duration=2h`（默认 2 分钟）在真实时钟上运行每一个策略，包括同步、异步、`Mono` 和 `Flux`，外加一个 `Pipeline`。负载来自平台线程和新的虚拟线程。后端会应答、失败、太晚应答或从不应答，每四秒中有一秒是失败风暴，因此熔断器一直在打开和关闭。一些调用者会取消。堆固定为 512 MB，测试在运行期间约采样 60 次：

- 一次完整 GC 后的堆；
- 库的线程；
- 超时 watchdog 为其保留 scope 的线程；
- 定时器任务；
- Micrometer 的 meter、OpenTelemetry 的序列（两个模块都监听注册表；OpenTelemetry 通过周期性 reader 每秒导出一次）以及注册表实例。

出现以下情况时测试失败：

- 运行最后四分之一中 GC 后的最低堆，比 20% 到 45% 之间的最低堆高出 16 MB 以上（`-Psoak.heapBudgetMb`）；
- 预热之后出现了新的库线程或注册表实例，或者某个 meter 或 OpenTelemetry 序列不属于任何实例；
- 负载停止后，OpenTelemetry 和 Micrometer 统计的事件不一致；
- 负载停止后，还残留有调用、定时器任务、舱壁隔离或自适应限流的槽位，或者已死线程的 watchdog scope；
- 出现意外的失败，或 Reactor 丢弃了一个错误。有一种情况会被计数但允许：调用者自己的 `timeout` 操作符丢弃了一个与其取消发生竞争的错误，这是 Reactive Streams 规则所允许的。

报告写入 `examples/build/soak/report.md`，堆增长时还会附带一个堆转储。`soak` workflow 每周在 JDK 21 和 25 上运行该测试 2 小时，也可以手动以选定的时长运行，并把报告复制到作业摘要中。

该测试经过了变异检验，于 2026-10-31 在本地 JDK 21（Apple M1，8 个 CPU）上进行：

- 当 watchdog 永不遗忘已死线程时，测试在一分钟后失败：watchdog 检查失败（注册了 89,576 个线程），堆检查也失败了（22.7 → 46.5 MB）。
- 当每个延迟的异步任务都被保留时，堆检查在两分钟后失败（50.8 → 158.0 MB）。

### 在框架应用中 :id=soak-frameworks

框架会在策略周围加入自己的状态：请求作用域的 bean、它的指标注册表、它的上下文传播和它的端点。`./gradlew :spring:soakTest`、`:micronaut:soakTest` 和 `:quarkus:it:soakTest`（`-Psoak.duration`，默认 2 分钟）分别运行一个 Spring Boot 应用（Tomcat 上的 MVC，启用虚拟线程）、一个 Micronaut 应用（Netty）和一个 Quarkus 应用（Quarkus REST），由 16 个线程施加 HTTP 负载。每个应用提供相同的操作：一个包住断路器的重试、一个位于舱壁内的超时、一个包住超时的异步重试、一个限流器，以及一个带无名重试和具名断路器的请求作用域 bean，因此每个请求都会创建一个实例。它们都调用同一个后端，该后端会正常应答、失败或应答过迟，并且每四秒中有一秒是失败风暴。

每三个请求中有两个带有一个标记，应用把它放进自己的上下文：Spring 中是 Micrometer 的上下文传播，Micronaut 中是传播上下文（propagated context），Quarkus 中是 OpenTelemetry 的上下文。后端检查每次尝试都能找到自己请求的标记，包括在库线程上运行的重试；请求不带标记时，则找不到任何标记。测试还每秒读取一次 health、`resilience4cata` 和事件端点（Quarkus 中是 health 和指标）。堆固定为 512 MB，出现以下情况时测试失败：

- GC 后的堆增长超过 32 MB（`-Psoak.heapBudgetMb`），比较方式与上面的测试相同；
- 预热之后出现新的库线程或策略实例，框架注册表中的 `r4c.*` meter 增加超过 8 个（某类事件第一次发生时才会出现对应的 meter），或平台线程增加超过 32 个；
- 某次调用找到了另一个请求的标记，或负载停止后仍有调用留在后端中；
- 某个操作从未应答或从未失败，没有断路器打开，没有超时触发，或某个端点的应答不是 200 或 503。

报告写入各项目的 `build/soak/report.md`。`soak` 工作流每周与上面的测试一起，把每个应用各运行一小时。每个应用十分钟，本地 JDK 21（Micronaut 用 JDK 25），Apple M1（8 个 CPU），2026-12-12：

| | Spring Boot 4.2.0 | Micronaut 5.2.25 | Quarkus 4.0.0 |
|---|---:|---:|---:|
| 调用数 | 3,739,880 | 3,635,082 | 3,609,919 |
| 比较的标记数 | 3,355,262 | 3,275,023 | 3,241,335 |
| GC 后的堆，20–45% → 最后四分之一 | 29.4 → 26.5 MB | 19.7 → 19.3 MB | 83.3 → 81.7 MB |
| `r4c.*` meter，最多 | 48 | 47 | 46 |
| 策略实例 | 9 | 9 | 9 |
| 通过的检查 | 全部 | 全部 | 全部 |

该测试在 Spring Boot 应用上经过了变异检验，每次两分钟：

- 当后端为每次调用保留 100 字节时，堆检查失败（44.4 → 90.5 MB）。
- 当关闭 Spring 的上下文传播时，标记检查失败：119,212 次调用没有找到标记。
