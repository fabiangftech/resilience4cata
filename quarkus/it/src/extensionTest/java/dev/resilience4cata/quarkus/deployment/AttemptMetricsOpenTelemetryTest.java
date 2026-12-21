package dev.resilience4cata.quarkus.deployment;

import static dev.resilience4cata.quarkus.deployment.MetricsAssertions.name;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.resilience4cata.CallNotPermittedException;
import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.quarkus.deployment.fixtures.AttemptStock;
import dev.resilience4cata.quarkus.deployment.fixtures.AttemptStock$Resilient;
import dev.resilience4cata.quarkus.deployment.fixtures.InMemoryMetrics;
import dev.resilience4cata.quarkus.deployment.fixtures.TestClock;
import dev.resilience4cata.quarkus.runtime.OpenTelemetryBinding;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.sdk.metrics.data.LongPointData;
import io.opentelemetry.sdk.metrics.data.MetricData;
import io.opentelemetry.sdk.metrics.data.PointData;
import io.opentelemetry.sdk.testing.exporter.InMemoryMetricExporter;
import io.quarkus.test.QuarkusExtensionTest;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;
import org.assertj.core.data.Offset;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

/**
 * The attempts of {@link AttemptMetricsTest} through the OpenTelemetry binding (no Micrometer): with
 * {@code record-attempts} and {@code recordLatency} in {@code application.properties}, the application's exporter
 * gets {@code r4c.retry.attempts} and {@code r4c.retry.attempts.duration} with the attributes {@code name},
 * {@code attempt} and {@code outcome}; the retry {@code prices}, left without the key, none.
 */
class AttemptMetricsOpenTelemetryTest {

    private static final AttributeKey<String> ATTEMPT = AttributeKey.stringKey("attempt");
    private static final AttributeKey<String> OUTCOME = AttributeKey.stringKey("outcome");

    @RegisterExtension
    static final QuarkusExtensionTest TEST = new QuarkusExtensionTest()
            .withApplicationRoot(jar -> jar.addClasses(AttemptStock.class, AttemptStock$Resilient.class,
                    TestClock.class, InMemoryMetrics.class, MetricsAssertions.class)
                    .addAsResource("attempt-metrics-opentelemetry.properties", "application.properties"));

    @Inject
    Instance<OpenTelemetryBinding> openTelemetry;

    @Inject
    InMemoryMetricExporter exporter;

    @Inject
    ResilienceRegistry registry;

    @Inject
    AttemptStock stock;

    @Test
    void theAttemptsReachTheExporter() throws InterruptedException {
        assertThat(openTelemetry.isResolvable()).isTrue();
        assertThat(stock.level("A1")).isEqualTo("A1:7");
        registry.circuitBreaker("stock").forceOpen();
        assertThatThrownBy(() -> stock.level("A1")).isInstanceOf(CallNotPermittedException.class);
        assertThat(stock.price("A1")).isEqualTo("A1:9.99");

        // Counters are cumulative: wait for an export that has the rejected attempt, the last one made.
        MetricData attempts = awaitExported("r4c.retry.attempts",
                p -> matches(p.getAttributes(), "1", "rejected") && ((LongPointData) p).getValue() == 1);
        List<LongPointData> points = attempts.getLongSumData().getPoints().stream()
                .filter(p -> "stock".equals(name(p))).toList();
        assertThat(points).as("attempts 1 to 3, 3 outcomes").hasSize(9);
        assertThat(value(points, "1", "failure")).isEqualTo(1);
        assertThat(value(points, "2", "success")).isEqualTo(1);
        assertThat(value(points, "1", "rejected")).isEqualTo(1);
        assertThat(value(points, "3", "failure")).isZero();
        assertThat(attempts.getLongSumData().getPoints()).as("a retry without the key")
                .noneMatch(p -> "prices".equals(name(p)));

        MetricData durations = awaitExported("r4c.retry.attempts.duration",
                p -> matches(p.getAttributes(), "2", "success"));
        assertThat(durations.getDoubleSumData().getPoints().stream()
                .filter(p -> "stock".equals(name(p)) && matches(p.getAttributes(), "2", "success")))
                .singleElement().satisfies(p -> assertThat(p.getValue()).isEqualTo(0.03, Offset.offset(1e-9)));
        assertThat(durations.getDoubleSumData().getPoints()).noneMatch(p -> "prices".equals(name(p)));
    }

    /** The latest export of that metric with a point of {@code stock} that matches, waiting for the 100 ms export. */
    private MetricData awaitExported(String metric, Predicate<PointData> point) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (System.nanoTime() - deadline < 0) {
            Optional<MetricData> found = latest(metric, point);
            if (found.isPresent()) {
                return found.get();
            }
            Thread.sleep(20);
        }
        throw new AssertionError(metric + " was never exported with the expected point");
    }

    private Optional<MetricData> latest(String metric, Predicate<PointData> point) {
        List<MetricData> items = exporter.getFinishedMetricItems();
        for (int i = items.size() - 1; i >= 0; i--) {
            MetricData data = items.get(i);
            if (data.getName().equals(metric)
                    && data.getData().getPoints().stream().anyMatch(p -> "stock".equals(name(p)) && point.test(p))) {
                return Optional.of(data);
            }
        }
        return Optional.empty();
    }

    private static long value(List<LongPointData> points, String attempt, String outcome) {
        return points.stream().filter(p -> matches(p.getAttributes(), attempt, outcome))
                .mapToLong(LongPointData::getValue).sum();
    }

    private static boolean matches(Attributes attributes, String attempt, String outcome) {
        return attempt.equals(attributes.get(ATTEMPT)) && outcome.equals(attributes.get(OUTCOME));
    }
}
