package dev.resilience4cata.micrometer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.resilience4cata.Pipeline;
import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.testkit.ManualClock;
import dev.resilience4cata.testkit.ResilienceTesting;
import io.micrometer.core.instrument.FunctionCounter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.time.Duration;
import org.junit.jupiter.api.Test;

/** {@code r4c.<policy>.calls} and {@code r4c.<policy>.calls.duration}: only for instances that record their calls. */
class CallMetricsTest {

    private final ManualClock clock = new ManualClock();
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final MicrometerMetrics metrics = MicrometerMetrics.create(meters);
    private final ResilienceRegistry registry = ResilienceTesting.registry(clock).build();

    @Test
    void countsAndDurationsByOutcomeWithRecordLatency() throws Exception {
        metrics.bindTo(registry);
        Pipeline<String> pipeline = Pipeline.builder(registry, "accounts", String.class)
                .retry(r -> r.maxAttempts(2).delay(Duration.ZERO).recordLatency(true))
                .circuitBreaker(cb -> cb.recordLatency(true))
                .timeout(t -> t.timeout(Duration.ofSeconds(1)).recordLatency(true))
                .build();

        pipeline.execute(() -> {
            clock.sleep(Duration.ofMillis(300));
            return "a";
        });
        int[] attempts = {0};
        pipeline.execute(() -> {
            clock.sleep(Duration.ofMillis(100));
            if (attempts[0]++ == 0) {
                throw new IOException("down");
            }
            return "b";
        });

        assertThat(count("r4c.retry.calls", "success_without_retry")).isEqualTo(1);
        assertThat(count("r4c.retry.calls", "success_with_retry")).isEqualTo(1);
        assertThat(count("r4c.retry.calls.duration", "success_with_retry")).isEqualTo(0.2);
        assertThat(count("r4c.circuitbreaker.calls", "success")).isEqualTo(2);
        assertThat(count("r4c.circuitbreaker.calls", "failure")).isEqualTo(1);
        assertThat(count("r4c.circuitbreaker.calls.duration", "success")).isEqualTo(0.4);
        assertThat(count("r4c.timeout.calls", "success")).isEqualTo(2);
        assertThat(count("r4c.timeout.calls.duration", "failure")).isEqualTo(0.1);
        assertThat(meters.get("r4c.retry.calls.duration").functionCounter().getId().getBaseUnit()).isEqualTo("seconds");
    }

    @Test
    void recordCallsCountsWithoutDurations() {
        metrics.bindTo(registry);
        Pipeline<String> pipeline = Pipeline.builder(registry, "accounts", String.class)
                .retry(r -> r.recordCalls(true)).build();

        pipeline.execute(() -> "a");

        assertThat(count("r4c.retry.calls", "success_without_retry")).isEqualTo(1);
        assertThat(meters.find("r4c.retry.calls.duration").meters()).isEmpty();
    }

    @Test
    void instancesThatDoNotRecordTheirCallsExportNothingNew() {
        metrics.bindTo(registry);
        Pipeline.builder(registry, "accounts", String.class).retry().circuitBreaker()
                .timeout(t -> t.timeout(Duration.ofSeconds(1))).build().execute(() -> "a");

        assertThat(meters.getMeters()).noneMatch(m -> m.getId().getName().endsWith(".calls")
                || m.getId().getName().endsWith(".calls.duration"));
    }

    @Test
    void callSitesThatShareATimeoutsNameAreReportedTogether() {
        metrics.bindTo(registry);
        Pipeline<String> first = Pipeline.builder(registry, "shared", String.class)
                .timeout(t -> t.timeout(Duration.ofSeconds(1)).recordCalls(true)).build();
        Pipeline<String> second = Pipeline.builder(registry, "shared", String.class)
                .timeout(t -> t.timeout(Duration.ofSeconds(2))).build(); // counted as the first one decides

        first.execute(() -> "a");
        assertThatThrownBy(() -> second.execute(() -> {
            throw new IOException("down");
        })).isInstanceOf(IOException.class);

        assertThat(count("r4c.timeout.calls", "shared", "success")).isEqualTo(1);
        assertThat(count("r4c.timeout.calls", "shared", "failure")).isEqualTo(1);
    }

    @Test
    void closeRemovesTheCallCounters() {
        metrics.bindTo(registry);
        Pipeline.builder(registry, "accounts", String.class).retry(r -> r.recordLatency(true)).build().execute(() -> "a");
        assertThat(meters.find("r4c.retry.calls").meters()).hasSize(4);

        metrics.close();

        assertThat(meters.getMeters()).isEmpty();
    }

    private double count(String name, String outcome) {
        return count(name, "accounts", outcome);
    }

    private double count(String name, String instance, String outcome) {
        FunctionCounter counter = meters.get(name).tag("name", instance).tag("outcome", outcome).functionCounter();
        return Math.round(counter.count() * 1e6) / 1e6;
    }
}
