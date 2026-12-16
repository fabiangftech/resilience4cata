package dev.resilience4cata.opentelemetry;

import static org.assertj.core.api.Assertions.assertThat;

import dev.resilience4cata.Pipeline;
import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.testkit.ManualClock;
import dev.resilience4cata.testkit.ResilienceTesting;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.sdk.metrics.SdkMeterProvider;
import io.opentelemetry.sdk.metrics.data.LongPointData;
import io.opentelemetry.sdk.metrics.data.MetricData;
import io.opentelemetry.sdk.testing.exporter.InMemoryMetricReader;
import java.io.IOException;
import java.time.Duration;
import java.util.Collection;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * R2-METRICS-1: an operation fails twice and succeeds on its third attempt, and the metrics show one logical call,
 * three attempts and a success. Since R2-METRICS-2 the three attempts are read directly, with {@code recordAttempts},
 * from {@code r4c.retry.attempts}: attempt 1 and 2 failed, attempt 3 succeeded, with no formula. The other reads
 * ({@code 1 + r4c.retry.retries}, and the breaker inside the retry, which records every attempt) are kept unchanged,
 * which shows that the attempt metric changes no other metric.
 */
class RetryAcceptanceTest {

    private static final AttributeKey<String> NAME = AttributeKey.stringKey("name");
    private static final AttributeKey<String> OUTCOME = AttributeKey.stringKey("outcome");
    private static final AttributeKey<String> ATTEMPT = AttributeKey.stringKey("attempt");

    private final InMemoryMetricReader reader = InMemoryMetricReader.create();
    private final SdkMeterProvider provider = SdkMeterProvider.builder().registerMetricReader(reader).build();
    private final OpenTelemetryMetrics metrics = OpenTelemetryMetrics.create(provider);
    private final ManualClock clock = new ManualClock();
    private final ResilienceRegistry registry = metrics.register(ResilienceTesting.registry(clock)).build();

    @AfterEach
    void close() {
        metrics.close();
        provider.close();
    }

    @Test
    void twoFailuresThenASuccessAreOneCallThreeAttemptsAndASuccess() throws Exception {
        metrics.bindTo(registry);
        Pipeline<String> pipeline = Pipeline.builder(registry, "quotes", String.class)
                .retry(r -> r.maxAttempts(3).delay(Duration.ofMillis(100)).recordCalls(true).recordAttempts(true))
                .circuitBreaker(cb -> cb.recordCalls(true))
                .build();
        int[] attempts = {0};

        String quote = pipeline.execute(() -> {
            if (++attempts[0] < 3) {
                throw new IOException("down");
            }
            return "42.10";
        });

        assertThat(quote).isEqualTo("42.10");
        assertThat(attempts[0]).isEqualTo(3);
        Collection<MetricData> collected = reader.collectAllMetrics();
        // one logical call, and it succeeded
        assertThat(sum(collected, "r4c.retry.calls", outcome("success_with_retry"))).isEqualTo(1);
        assertThat(sum(collected, "r4c.retry.calls", outcome("success_without_retry"))).isZero();
        assertThat(sum(collected, "r4c.retry.calls", outcome("failure_with_retry"))).isZero();
        assertThat(sum(collected, "r4c.retry.calls", outcome("failure_without_retry"))).isZero();
        assertThat(collected).noneMatch(m -> m.getName().equals("r4c.retry.gave.up")
                && m.getLongSumData().getPoints().stream().anyMatch(p -> p.getValue() > 0));
        // three attempts: the first, and one per retry
        assertThat(1 + sum(collected, "r4c.retry.retries", Attributes.of(NAME, "quotes"))).isEqualTo(3);
        // the breaker inside the retry sees each attempt: two failures, then the success
        assertThat(sum(collected, "r4c.circuitbreaker.calls", outcome("failure"))).isEqualTo(2);
        assertThat(sum(collected, "r4c.circuitbreaker.calls", outcome("success"))).isEqualTo(1);
        // the attempts themselves, by number: read directly
        assertThat(sum(collected, "r4c.retry.attempts", attempt("1", "failure"))).isEqualTo(1);
        assertThat(sum(collected, "r4c.retry.attempts", attempt("2", "failure"))).isEqualTo(1);
        assertThat(sum(collected, "r4c.retry.attempts", attempt("3", "success"))).isEqualTo(1);
        assertThat(collected.stream().filter(m -> m.getName().equals("r4c.retry.attempts"))
                .flatMap(m -> m.getLongSumData().getPoints().stream()).mapToLong(LongPointData::getValue).sum())
                .as("nothing else").isEqualTo(3);
    }

    private static Attributes attempt(String attempt, String outcome) {
        return Attributes.of(NAME, "quotes", ATTEMPT, attempt, OUTCOME, outcome);
    }

    private static Attributes outcome(String outcome) {
        return Attributes.of(NAME, "quotes", OUTCOME, outcome);
    }

    private static long sum(Collection<MetricData> collected, String name, Attributes attributes) {
        return collected.stream().filter(m -> m.getName().equals(name))
                .flatMap(m -> m.getLongSumData().getPoints().stream())
                .filter(p -> p.getAttributes().equals(attributes)).mapToLong(LongPointData::getValue).sum();
    }
}
