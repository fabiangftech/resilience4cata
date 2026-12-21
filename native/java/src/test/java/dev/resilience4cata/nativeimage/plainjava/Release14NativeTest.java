package dev.resilience4cata.nativeimage.plainjava;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.resilience4cata.CallStats;
import dev.resilience4cata.CircuitBreakerState;
import dev.resilience4cata.Pipeline;
import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.event.EventHistory;
import dev.resilience4cata.event.ResilienceEvent;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * 1.4.0 features in process, with no HTTP (the shared ones are in {@code scenarios.PlainJavaFeaturesTest}): those
 * that start work on the library's own timer, and the call counts, on the JVM and inside the native image.
 */
class Release14NativeTest {

    private static final Duration WAIT = Duration.ofSeconds(20);

    /**
     * {@code autoHalfOpen}: the library's delay timer moves the breaker to half-open when {@code waitInOpen} ends, with
     * no call. The test waits for that state, never for a fixed time.
     */
    @Test
    void anOpenBreakerMovesToHalfOpenByItself() throws Exception {
        EventHistory history = EventHistory.create(10);
        ResilienceRegistry registry = ResilienceRegistry.builder().listen(ResilienceEvent.class, history).build();
        Pipeline<String> pipeline = Pipeline.builder(registry, "auto-half-open", String.class)
                .circuitBreaker(breaker -> breaker.windowSize(2).minimumCalls(2).failureRateThreshold(50)
                        .waitInOpen(Duration.ofMillis(50)).autoHalfOpen(true))
                .build();
        for (int i = 0; i < 2; i++) {
            assertThatThrownBy(() -> pipeline.execute(() -> {
                throw new IllegalStateException("down");
            })).isInstanceOf(IllegalStateException.class);
        }

        long deadline = System.nanoTime() + WAIT.toNanos();
        while (registry.circuitBreaker("auto-half-open").state() != CircuitBreakerState.HALF_OPEN) {
            assertThat(System.nanoTime()).as("half-open with no call").isLessThan(deadline);
            Thread.sleep(5);
        }
        assertThat(history.toMap("auto-half-open").toString()).contains("from=OPEN, to=HALF_OPEN");
    }

    /** {@code recordCalls}: a retry counts its calls by outcome, read through {@code RetryHandle.callStats()}. */
    @Test
    void aRetryCountsItsCalls() {
        ResilienceRegistry registry = ResilienceRegistry.builder().build();
        AtomicInteger attempts = new AtomicInteger();
        Pipeline<String> pipeline = Pipeline.builder(registry, "counted", String.class)
                .retry(retry -> retry.maxAttempts(2).delay(Duration.ofMillis(1)).recordCalls(true).recordAttempts(true))
                .build();
        assertThat(pipeline.execute(() -> attempts.incrementAndGet() == 1 ? fail() : "second")).isEqualTo("second");

        CallStats calls = registry.retry("counted").callStats();
        assertThat(calls).isNotNull();
        assertThat(calls.outcomes().stream().mapToLong(calls::count).sum()).isEqualTo(1);
        assertThat(calls.timed()).isFalse();
        assertThat(registry.retry("counted").attemptStats()).isNotNull()
                .satisfies(stats -> {
                    assertThat(stats.count("1", "failure")).isEqualTo(1);
                    assertThat(stats.count("2", "success")).isEqualTo(1);
                });
    }

    private static String fail() {
        throw new IllegalStateException("first attempt fails");
    }
}
