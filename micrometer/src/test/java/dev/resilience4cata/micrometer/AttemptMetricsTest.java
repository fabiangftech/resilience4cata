package dev.resilience4cata.micrometer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.resilience4cata.CallNotPermittedException;
import dev.resilience4cata.Pipeline;
import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.testkit.ManualClock;
import dev.resilience4cata.testkit.ResilienceTesting;
import io.micrometer.core.instrument.FunctionCounter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.time.Duration;
import org.junit.jupiter.api.Test;

/** {@code r4c.retry.attempts} and {@code r4c.retry.attempts.duration}: only for retries with {@code recordAttempts}. */
class AttemptMetricsTest {

    private final ManualClock clock = new ManualClock();
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final MicrometerMetrics metrics = MicrometerMetrics.create(meters);
    private final ResilienceRegistry registry = ResilienceTesting.registry(clock).build();

    @Test
    void recordAttemptsAloneExportsTheAttemptsAndNoCalls() throws Exception {
        metrics.bindTo(registry);
        Pipeline<String> pipeline = Pipeline.builder(registry, "accounts", String.class)
                .retry(r -> r.maxAttempts(2).delay(Duration.ZERO).recordAttempts(true)).build();
        int[] attempts = {0};

        pipeline.execute(() -> {
            if (attempts[0]++ == 0) {
                throw new IOException("down");
            }
            return "b";
        });

        assertThat(count("r4c.retry.attempts", "1", "failure")).isEqualTo(1);
        assertThat(count("r4c.retry.attempts", "2", "success")).isEqualTo(1);
        assertThat(meters.find("r4c.retry.attempts").functionCounters()).as("2 attempt labels, 3 outcomes").hasSize(6);
        assertThat(meters.find("r4c.retry.calls").meters()).as("recordCalls is off").isEmpty();
        assertThat(meters.find("r4c.retry.attempts.duration").meters()).as("recordLatency is off").isEmpty();
    }

    @Test
    void withRecordLatencyEachAttemptIsTimedWithoutTheBackoff() throws Exception {
        metrics.bindTo(registry);
        Pipeline<String> pipeline = Pipeline.builder(registry, "accounts", String.class)
                .retry(r -> r.maxAttempts(6).delay(Duration.ofSeconds(1)).recordAttempts(true).recordLatency(true))
                .build();
        int[] attempts = {0};

        pipeline.execute(() -> {
            clock.sleep(Duration.ofMillis(100L * (attempts[0] + 1)));
            if (++attempts[0] < 5) {
                throw new IOException("down");
            }
            return "e";
        });

        assertThat(count("r4c.retry.attempts.duration", "1", "failure")).isEqualTo(0.1);
        assertThat(count("r4c.retry.attempts.duration", "3", "failure")).isEqualTo(0.3);
        assertThat(count("r4c.retry.attempts", "4+", "failure")).as("the fourth attempt").isEqualTo(1);
        assertThat(count("r4c.retry.attempts", "4+", "success")).as("the fifth").isEqualTo(1);
        assertThat(count("r4c.retry.attempts.duration", "4+", "success")).isEqualTo(0.5);
        assertThat(meters.get("r4c.retry.attempts.duration").functionCounter().getId().getBaseUnit())
                .isEqualTo("seconds");
        assertThat(meters.find("r4c.retry.calls").meters()).as("recordLatency counts the calls too").hasSize(4);
    }

    @Test
    void anAttemptThatABreakerInsideRejectsIsRejected() {
        metrics.bindTo(registry);
        Pipeline<String> pipeline = Pipeline.builder(registry, "accounts", String.class)
                .retry(r -> r.recordAttempts(true)).circuitBreaker().build();
        registry.circuitBreaker("accounts").forceOpen();

        assertThatThrownBy(() -> pipeline.execute(() -> "a")).isInstanceOf(CallNotPermittedException.class);

        assertThat(count("r4c.retry.attempts", "1", "rejected")).isEqualTo(1);
    }

    @Test
    void retriesWithoutRecordAttemptsExportNoAttempts() {
        metrics.bindTo(registry);
        Pipeline.builder(registry, "accounts", String.class).retry(r -> r.recordLatency(true)).build()
                .execute(() -> "a");

        assertThat(meters.find("r4c.retry.attempts").meters()).isEmpty();
        assertThat(meters.find("r4c.retry.attempts.duration").meters()).isEmpty();
    }

    @Test
    void closeRemovesTheAttemptCounters() {
        metrics.bindTo(registry);
        Pipeline.builder(registry, "accounts", String.class).retry(r -> r.recordAttempts(true)).build()
                .execute(() -> "a");
        assertThat(meters.find("r4c.retry.attempts").meters()).hasSize(9);

        metrics.close();

        assertThat(meters.getMeters()).isEmpty();
    }

    private double count(String name, String attempt, String outcome) {
        FunctionCounter counter = meters.get(name).tag("name", "accounts").tag("attempt", attempt)
                .tag("outcome", outcome).functionCounter();
        return Math.round(counter.count() * 1e6) / 1e6;
    }
}
