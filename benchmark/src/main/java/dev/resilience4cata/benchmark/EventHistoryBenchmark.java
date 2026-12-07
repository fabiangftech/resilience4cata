package dev.resilience4cata.benchmark;

import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.Resilient;
import dev.resilience4cata.RetryConfig;
import dev.resilience4cata.event.EventHistory;
import dev.resilience4cata.event.ResilienceEvent;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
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

/**
 * What an event history costs a call that publishes an event: a retry whose first attempt fails publishes one
 * {@code Retry.Retrying} event, with no listener ({@code retryOnceNoListener}), with a listener that does nothing
 * ({@code retryOnceEmptyListener}: the event's allocation and clock read, which any listener costs) or with an
 * {@link EventHistory} of 100 events per instance ({@code retryOnceWithHistory}). The registry is shared by every thread, and so is the retry
 * instance and its ring: with {@code -t 4} the threads contend for the ring's counter, the worst case. Each thread
 * has its own {@link FakeService}, which is not thread-safe.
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

        @Setup
        public void setup() {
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
    }

    /** Each thread's services, over the shared registries. */
    @State(Scope.Thread)
    public static class Services {

        Service quiet;
        Service listened;
        Service recorded;

        @Setup
        public void setup(Registries registries) {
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
}
