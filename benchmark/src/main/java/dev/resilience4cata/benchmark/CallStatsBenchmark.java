package dev.resilience4cata.benchmark;

import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.Resilient;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;

/**
 * What {@code recordCalls} and {@code recordLatency} cost: the same successful calls through a circuit breaker, a retry
 * and a timeout, with both keys off ({@code off}), counting alone ({@code calls}: one striped add per call), and
 * counting with durations ({@code latency}: two clock reads and two striped adds per call). The configuration matches
 * {@link CircuitBreakerBenchmark}, {@link RetryBenchmark} and {@link TimeoutBenchmark}; Resilience4j, which always
 * counts its retry's calls, is measured there.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(value = 3, jvmArgsAppend = {"-Xms1g", "-Xmx1g"})
public class CallStatsBenchmark {

    /** What the three instances record: nothing, the counts, or the counts and durations. */
    @Param({"off", "calls", "latency"})
    public String record;

    private GuardedService breaker;
    private Service retry;
    private TimedService timeout;

    /** Builds the three instances with {@link #record}. */
    @Setup
    public void setup() {
        boolean count = record.equals("calls");
        boolean time = record.equals("latency");
        ResilienceRegistry registry = ResilienceRegistry.builder()
                .circuitBreaker("bench", cb -> cb.windowSize(100).minimumCalls(100).failureRateThreshold(50)
                        .waitInOpen(Duration.ofSeconds(60)).recordCalls(count).recordLatency(time))
                .circuitBreaker("bench-time", cb -> cb.windowType(dev.resilience4cata.CircuitBreakerConfig.WindowType.TIME)
                        .windowDuration(Duration.ofSeconds(10)).minimumCalls(100).failureRateThreshold(50)
                        .waitInOpen(Duration.ofSeconds(60))) // GuardedService's other methods, not measured here
                .retry("bench", r -> r.maxAttempts(3).delay(Duration.ZERO)
                        .backoff(dev.resilience4cata.RetryConfig.Backoff.FIXED)
                        .jitter(dev.resilience4cata.RetryConfig.Jitter.NONE).recordCalls(count).recordLatency(time))
                .timeoutDefaults(t -> t.recordCalls(count).recordLatency(time))
                .build();
        breaker = Resilient.of(GuardedService.class, new GuardedService.Impl(), registry);
        retry = Resilient.of(Service.class, new FakeService(), registry);
        timeout = Resilient.of(TimedService.class, new TimedService.Impl(), registry);
    }

    /** A successful call through the circuit breaker. */
    @Benchmark
    public String circuitBreaker() {
        return breaker.call();
    }

    /** A call whose first attempt succeeds. */
    @Benchmark
    public String retry() {
        return retry.call();
    }

    /** A call that ends in time. */
    @Benchmark
    public String timeout() {
        return timeout.call();
    }
}
