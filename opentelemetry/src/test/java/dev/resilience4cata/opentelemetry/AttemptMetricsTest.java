package dev.resilience4cata.opentelemetry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.resilience4cata.CallNotPermittedException;
import dev.resilience4cata.Pipeline;
import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.testkit.ManualClock;
import dev.resilience4cata.testkit.ResilienceTesting;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.sdk.metrics.SdkMeterProvider;
import io.opentelemetry.sdk.metrics.data.DoublePointData;
import io.opentelemetry.sdk.metrics.data.LongPointData;
import io.opentelemetry.sdk.metrics.data.MetricData;
import io.opentelemetry.sdk.testing.exporter.InMemoryMetricReader;
import java.io.IOException;
import java.time.Duration;
import java.util.Collection;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** {@code r4c.retry.attempts} and {@code r4c.retry.attempts.duration}: only for retries with {@code recordAttempts}. */
class AttemptMetricsTest {

    private final InMemoryMetricReader reader = InMemoryMetricReader.create();
    private final SdkMeterProvider provider = SdkMeterProvider.builder().registerMetricReader(reader).build();
    private final OpenTelemetryMetrics metrics = OpenTelemetryMetrics.create(provider);
    private final ManualClock clock = new ManualClock();
    private final ResilienceRegistry registry = ResilienceTesting.registry(clock).build();
    private Collection<MetricData> collected = List.of();

    @AfterEach
    void close() {
        metrics.close();
        provider.close();
    }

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

        collected = reader.collectAllMetrics();
        assertThat(count("1", "failure")).isEqualTo(1);
        assertThat(count("2", "success")).isEqualTo(1);
        assertThat(metric(OpenTelemetryMetrics.RETRY_ATTEMPTS).getLongSumData().getPoints())
                .as("2 attempt labels, 3 outcomes").hasSize(6);
        assertThat(metric(OpenTelemetryMetrics.RETRY_ATTEMPTS).getUnit()).isEqualTo("{attempt}");
        assertThat(metric(OpenTelemetryMetrics.RETRY_ATTEMPTS).getLongSumData().isMonotonic()).isTrue();
        assertThat(names()).as("recordCalls and recordLatency are off")
                .doesNotContain("r4c.retry.calls", "r4c.retry.attempts.duration");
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

        collected = reader.collectAllMetrics();
        assertThat(duration("1", "failure")).isEqualTo(0.1);
        assertThat(duration("3", "failure")).isEqualTo(0.3);
        assertThat(count("4+", "failure")).as("the fourth attempt").isEqualTo(1);
        assertThat(count("4+", "success")).as("the fifth").isEqualTo(1);
        assertThat(duration("4+", "success")).isEqualTo(0.5);
        assertThat(metric("r4c.retry.attempts.duration").getUnit()).isEqualTo("s");
        assertThat(metric("r4c.retry.attempts.duration").getDoubleSumData().isMonotonic()).isTrue();
    }

    @Test
    void anAttemptThatABreakerInsideRejectsIsRejected() {
        metrics.bindTo(registry);
        Pipeline<String> pipeline = Pipeline.builder(registry, "accounts", String.class)
                .retry(r -> r.recordAttempts(true)).circuitBreaker().build();
        registry.circuitBreaker("accounts").forceOpen();

        assertThatThrownBy(() -> pipeline.execute(() -> "a")).isInstanceOf(CallNotPermittedException.class);

        collected = reader.collectAllMetrics();
        assertThat(count("1", "rejected")).isEqualTo(1);
    }

    @Test
    void retriesWithoutRecordAttemptsExportNoAttempts() {
        metrics.bindTo(registry);
        Pipeline.builder(registry, "accounts", String.class).retry(r -> r.recordLatency(true)).build()
                .execute(() -> "a");

        collected = reader.collectAllMetrics();
        assertThat(names()).doesNotContain("r4c.retry.attempts", "r4c.retry.attempts.duration");
    }

    private List<String> names() {
        return collected.stream().map(MetricData::getName).toList();
    }

    private MetricData metric(String name) {
        return collected.stream().filter(m -> m.getName().equals(name)).findFirst()
                .orElseThrow(() -> new AssertionError("no metric " + name + " in " + names()));
    }

    private long count(String attempt, String outcome) {
        return metric("r4c.retry.attempts").getLongSumData().getPoints().stream()
                .filter(p -> p.getAttributes().equals(attributes(attempt, outcome)))
                .mapToLong(LongPointData::getValue).findFirst().orElseThrow();
    }

    private double duration(String attempt, String outcome) {
        double seconds = metric("r4c.retry.attempts.duration").getDoubleSumData().getPoints().stream()
                .filter(p -> p.getAttributes().equals(attributes(attempt, outcome))).mapToDouble(DoublePointData::getValue)
                .findFirst().orElseThrow();
        return Math.round(seconds * 1e6) / 1e6;
    }

    private static Attributes attributes(String attempt, String outcome) {
        return Attributes.of(AttributeKey.stringKey("name"), "accounts", AttributeKey.stringKey("attempt"), attempt,
                AttributeKey.stringKey("outcome"), outcome);
    }
}
