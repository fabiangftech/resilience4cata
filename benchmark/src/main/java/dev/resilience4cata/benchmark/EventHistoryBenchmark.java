package dev.resilience4cata.benchmark;

import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.Resilient;
import dev.resilience4cata.RetryConfig;
import dev.resilience4cata.event.EventHistory;
import dev.resilience4cata.event.ResilienceEvent;
import io.github.resilience4j.consumer.CircularEventConsumer;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.event.RetryEvent;
import io.github.resilience4j.retry.internal.RetryImpl;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;
import org.openjdk.jmh.infra.BenchmarkParams;

/**
 * What an event history costs a call that publishes an event: a retry whose first attempt fails publishes one
 * {@code Retry.Retrying} event, with no listener ({@code retryOnceNoListener}), with a listener that does nothing
 * ({@code retryOnceEmptyListener}: the event's allocation and clock read, which any listener costs) or with an
 * {@link EventHistory} of 100 events per instance ({@code retryOnceWithHistory}). The registry is shared by every thread, and so is the retry
 * instance and its ring: with {@code -t 4} the threads contend for the ring's counter, the worst case. Each thread
 * has its own {@link FakeService}, which is not thread-safe.
 *
 * <p>Resilience4j 2.4.0, with the same retry (3 attempts, no wait, every exception retried) shared by every thread:
 * {@code resilience4jRetryOnceNoListener} without consumers, and {@code resilience4jRetryOnceWithHistory} with a
 * {@link CircularEventConsumer} of 100 events on its event publisher, the buffer its Spring Boot starter attaches to
 * every instance for the actuator's event endpoints. Each library publishes its own events: Resilience4j two per call
 * here (a retry and a success after it), resilience4cata one (the retry). Fairness adjustment: Resilience4j calls
 * {@code Thread.sleep(0)} between attempts even with no wait (see {@link RetryBenchmark}); its methods here replace
 * that sleep with a no-op through {@code RetryImpl.setSleepFunction}, so that they measure the retry and its events.
 * JMH runs each benchmark in its own JVM, so the static setting does not reach the other methods.
 */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(value = 3, jvmArgsAppend = {"-Xms1g", "-Xmx1g"})
public class EventHistoryBenchmark {

    /** The registries, shared by every thread. */
    @State(Scope.Benchmark)
    public static class Registries {

        ResilienceRegistry quiet;
        ResilienceRegistry listened;
        ResilienceRegistry recorded;
        Retry resilience4jQuiet;
        Retry resilience4jRecorded;

        @Setup
        public void setup(BenchmarkParams params) {
            if (params.getBenchmark().contains(".resilience4j")) {
                RetryImpl.setSleepFunction(millis -> { });
            }
            resilience4jQuiet = resilience4jRetry();
            resilience4jRecorded = resilience4jRetry();
            resilience4jRecorded.getEventPublisher().onEvent(new CircularEventConsumer<RetryEvent>(100));
            quiet = registry(UnaryOperator.identity());
            listened = registry(builder -> builder.listen(ResilienceEvent.class, event -> { }));
            recorded = registry(builder -> builder.listen(ResilienceEvent.class, EventHistory.create(100)));
        }

        private static ResilienceRegistry registry(UnaryOperator<ResilienceRegistry.Builder> listeners) {
            return listeners.apply(ResilienceRegistry.builder())
                    .retry("bench", r -> r.maxAttempts(3).delay(Duration.ZERO)
                            .backoff(RetryConfig.Backoff.FIXED).jitter(RetryConfig.Jitter.NONE))
                    .build();
        }

        private static Retry resilience4jRetry() {
            return Retry.of("bench", io.github.resilience4j.retry.RetryConfig.custom()
                    .maxAttempts(3)
                    .waitDuration(Duration.ZERO)
                    .retryExceptions(Exception.class)
                    .build());
        }
    }

    /** Each thread's services, over the shared registries. */
    @State(Scope.Thread)
    public static class Services {

        Service quiet;
        Service listened;
        Service recorded;
        Supplier<String> resilience4jQuiet;
        Supplier<String> resilience4jRecorded;

        @Setup
        public void setup(Registries registries) {
            FakeService quietService = new FakeService();
            FakeService recordedService = new FakeService();
            resilience4jQuiet = Retry.decorateSupplier(registries.resilience4jQuiet, quietService::failOnce);
            resilience4jRecorded = Retry.decorateSupplier(registries.resilience4jRecorded, recordedService::failOnce);
            quiet = Resilient.of(Service.class, new FakeService(), registries.quiet);
            listened = Resilient.of(Service.class, new FakeService(), registries.listened);
            recorded = Resilient.of(Service.class, new FakeService(), registries.recorded);
        }
    }

    @Benchmark
    public String retryOnceNoListener(Services services) {
        return services.quiet.failOnce();
    }

    @Benchmark
    public String retryOnceEmptyListener(Services services) {
        return services.listened.failOnce();
    }

    @Benchmark
    public String retryOnceWithHistory(Services services) {
        return services.recorded.failOnce();
    }

    @Benchmark
    public String resilience4jRetryOnceNoListener(Services services) {
        return services.resilience4jQuiet.get();
    }

    @Benchmark
    public String resilience4jRetryOnceWithHistory(Services services) {
        return services.resilience4jRecorded.get();
    }
}
