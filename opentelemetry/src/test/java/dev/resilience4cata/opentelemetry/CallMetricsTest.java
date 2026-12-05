package dev.resilience4cata.opentelemetry;

import static org.assertj.core.api.Assertions.assertThat;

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

/** {@code r4c.<policy>.calls} and {@code r4c.<policy>.calls.duration}: only for instances that record their calls. */
class CallMetricsTest {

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
    void countsAndDurationsByOutcomeWithRecordLatency() throws Exception {
        metrics.bindTo(registry);
        Pipeline<String> pipeline = Pipeline.builder(registry, "accounts", String.class)
                .retry(r -> r.maxAttempts(2).delay(Duration.ZERO).recordLatency(true))
                .circuitBreaker(cb -> cb.recordLatency(true))
                .timeout(t -> t.timeout(Duration.ofSeconds(1)).recordLatency(true))
                .build();
        int[] attempts = {0};
        pipeline.execute(() -> {
            clock.sleep(Duration.ofMillis(100));
            if (attempts[0]++ == 0) {
                throw new IOException("down");
            }
            return "b";
        });

        collected = reader.collectAllMetrics();
        assertThat(count("r4c.retry.calls", "success_with_retry")).isEqualTo(1);
        assertThat(count("r4c.retry.calls", "success_without_retry")).isZero();
        assertThat(duration("r4c.retry.calls.duration", "success_with_retry")).isEqualTo(0.2);
        assertThat(count("r4c.circuitbreaker.calls", "failure")).isEqualTo(1);
        assertThat(duration("r4c.circuitbreaker.calls.duration", "success")).isEqualTo(0.1);
        assertThat(count("r4c.timeout.calls", "success")).isEqualTo(1);
        assertThat(metric("r4c.retry.calls").getUnit()).isEqualTo("{call}");
        assertThat(metric("r4c.retry.calls").getLongSumData().isMonotonic()).isTrue();
        assertThat(metric("r4c.retry.calls.duration").getUnit()).isEqualTo("s");
        assertThat(metric("r4c.retry.calls.duration").getDoubleSumData().isMonotonic()).isTrue();
    }

    @Test
    void recordCallsCountsWithoutDurations() {
        metrics.bindTo(registry);
        Pipeline.builder(registry, "accounts", String.class).retry(r -> r.recordCalls(true)).build().execute(() -> "a");

        collected = reader.collectAllMetrics();
        assertThat(count("r4c.retry.calls", "success_without_retry")).isEqualTo(1);
        assertThat(names()).doesNotContain("r4c.retry.calls.duration");
    }

    @Test
    void instancesThatDoNotRecordTheirCallsExportNothingNew() {
        metrics.bindTo(registry);
        Pipeline.builder(registry, "accounts", String.class).retry().circuitBreaker()
                .timeout(t -> t.timeout(Duration.ofSeconds(1))).build().execute(() -> "a");

        collected = reader.collectAllMetrics();
        assertThat(names()).noneMatch(n -> n.endsWith(".calls") || n.endsWith(".calls.duration"));
    }

    private List<String> names() {
        return collected.stream().map(MetricData::getName).toList();
    }

    private MetricData metric(String name) {
        return collected.stream().filter(m -> m.getName().equals(name)).findFirst()
                .orElseThrow(() -> new AssertionError("no metric " + name + " in " + names()));
    }

    private long count(String name, String outcome) {
        return metric(name).getLongSumData().getPoints().stream().filter(p -> p.getAttributes().equals(attributes(outcome)))
                .mapToLong(LongPointData::getValue).findFirst().orElseThrow();
    }

    private double duration(String name, String outcome) {
        double seconds = metric(name).getDoubleSumData().getPoints().stream()
                .filter(p -> p.getAttributes().equals(attributes(outcome))).mapToDouble(DoublePointData::getValue)
                .findFirst().orElseThrow();
        return Math.round(seconds * 1e6) / 1e6;
    }

    private static Attributes attributes(String outcome) {
        return Attributes.of(AttributeKey.stringKey("name"), "accounts", AttributeKey.stringKey("outcome"), outcome);
    }
}
