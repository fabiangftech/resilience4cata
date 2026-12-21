package dev.resilience4cata.spring.attempts;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.resilience4cata.CallNotPermittedException;
import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.spring.Runners;
import dev.resilience4cata.spring.otel.OpenTelemetrySetup;
import io.micrometer.core.instrument.FunctionCounter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.metrics.MeterProvider;
import io.opentelemetry.api.trace.TracerProvider;
import io.opentelemetry.context.propagation.ContextPropagators;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.metrics.SdkMeterProvider;
import io.opentelemetry.sdk.metrics.data.DoublePointData;
import io.opentelemetry.sdk.metrics.data.LongPointData;
import io.opentelemetry.sdk.metrics.data.MetricData;
import io.opentelemetry.sdk.testing.exporter.InMemoryMetricReader;
import java.util.Collection;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationContext;

/**
 * {@code r4c.retry.attempts} and {@code r4c.retry.attempts.duration} end to end in a Spring context: the retry's
 * {@code record-attempts} and {@code record-latency} come from {@code attempts.yml}, an annotated bean fails once and
 * then succeeds, and the application's {@link MeterRegistry} (and its OpenTelemetry, wired as the guide does) has
 * the attempts by number and outcome. Retries left without the key export no attempts. Attempts take time on the
 * {@code ManualClock}, so the durations are exact.
 */
class AttemptMetricsTest {

    private static final AttributeKey<String> NAME = AttributeKey.stringKey("name");
    private static final AttributeKey<String> ATTEMPT = AttributeKey.stringKey("attempt");
    private static final AttributeKey<String> OUTCOME = AttributeKey.stringKey("outcome");

    private final InMemoryMetricReader reader = InMemoryMetricReader.create();
    private final OpenTelemetrySdk sdk = OpenTelemetrySdk.builder()
            .setMeterProvider(SdkMeterProvider.builder().registerMetricReader(reader).build()).build();
    /** The SDK as an application's bean, minus close(): the context must not shut the SDK down before the check. */
    private final OpenTelemetry openTelemetry = new OpenTelemetry() {
        @Override
        public TracerProvider getTracerProvider() {
            return sdk.getTracerProvider();
        }

        @Override
        public MeterProvider getMeterProvider() {
            return sdk.getMeterProvider();
        }

        @Override
        public ContextPropagators getPropagators() {
            return sdk.getPropagators();
        }
    };

    private final ApplicationContextRunner runner = Runners.runner()
            .withBean(SimpleMeterRegistry.class, SimpleMeterRegistry::new)
            .withBean(Stock.class);

    @AfterEach
    void close() {
        sdk.close();
    }

    @Test
    void theYamlKeysExportEachAttemptByNumberAndOutcomeWithItsDuration() {
        runner.withInitializer(new ConfigDataApplicationContextInitializer())
                .withPropertyValues("spring.config.name=attempts").run(context -> {
                    callFailingOnceThenRejected(context);
                    MeterRegistry meters = context.getBean(MeterRegistry.class);

                    assertThat(count(meters, "r4c.retry.attempts", "1", "failure")).isEqualTo(1);
                    assertThat(count(meters, "r4c.retry.attempts", "2", "success")).isEqualTo(1);
                    assertThat(count(meters, "r4c.retry.attempts", "1", "rejected")).as("the forced-open breaker")
                            .isEqualTo(1);
                    assertThat(count(meters, "r4c.retry.attempts", "2", "failure")).isZero();
                    assertThat(count(meters, "r4c.retry.attempts", "3", "success")).isZero();
                    assertThat(meters.find("r4c.retry.attempts").tag("name", "stock").functionCounters())
                            .as("attempts 1 to 3 (maxAttempts), 3 outcomes").hasSize(9);

                    assertThat(count(meters, "r4c.retry.attempts.duration", "1", "failure")).isEqualTo(0.02);
                    assertThat(count(meters, "r4c.retry.attempts.duration", "2", "success")).isEqualTo(0.03);
                    assertThat(meters.find("r4c.retry.attempts.duration").tag("name", "stock").functionCounters())
                            .hasSize(9).allSatisfy(c -> assertThat(c.getId().getBaseUnit()).isEqualTo("seconds"));

                    assertThat(meters.find("r4c.retry.attempts").tag("name", "prices").meters())
                            .as("a retry without the key").isEmpty();
                    assertThat(meters.find("r4c.retry.attempts.duration").tag("name", "prices").meters()).isEmpty();
                });
    }

    @Test
    void theCamelCaseDefaultsKeyCountsEveryRetryWithoutTimingIt() {
        runner.withPropertyValues("resilience4cata.defaults.retry.recordAttempts=true").run(context -> {
            callFailingOnceThenRejected(context);
            context.getBean(Stock.class).price("A1");
            MeterRegistry meters = context.getBean(MeterRegistry.class);

            assertThat(count(meters, "r4c.retry.attempts", "1", "failure")).isEqualTo(1);
            assertThat(count(meters, "r4c.retry.attempts", "2", "success")).isEqualTo(1);
            assertThat(count(meters, "r4c.retry.attempts", "1", "rejected")).isEqualTo(1);
            assertThat(meters.get("r4c.retry.attempts").tag("name", "prices").tag("attempt", "1")
                    .tag("outcome", "success").functionCounter().count()).isEqualTo(1);
            assertThat(meters.find("r4c.retry.attempts").tag("name", "prices").functionCounters())
                    .as("attempts 1 and 2, 3 outcomes").hasSize(6);
            assertThat(meters.find("r4c.retry.attempts.duration").meters()).as("record-latency is off").isEmpty();
        });
    }

    @Test
    void withoutTheKeyNoRetryExportsAttempts() {
        runner.run(context -> {
            callFailingOnceThenRejected(context);
            context.getBean(Stock.class).price("A1");
            MeterRegistry meters = context.getBean(MeterRegistry.class);

            assertThat(meters.find("r4c.retry.retries").tag("name", "stock").counter()).as("the retry is measured")
                    .isNotNull();
            assertThat(meters.find("r4c.retry.attempts").meters()).isEmpty();
            assertThat(meters.find("r4c.retry.attempts.duration").meters()).isEmpty();
        });
    }

    @Test
    void theAttemptsReachTheApplicationsOpenTelemetry() {
        runner.withUserConfiguration(OpenTelemetrySetup.class)
                .withBean(OpenTelemetry.class, () -> openTelemetry)
                .withInitializer(new ConfigDataApplicationContextInitializer())
                .withPropertyValues("spring.config.name=attempts").run(context -> {
                    callFailingOnceThenRejected(context);
                    Collection<MetricData> metrics = reader.collectAllMetrics();

                    List<LongPointData> attempts = metric(metrics, "r4c.retry.attempts").getLongSumData().getPoints()
                            .stream().filter(p -> "stock".equals(p.getAttributes().get(NAME))).toList();
                    assertThat(attempts).as("attempts 1 to 3, 3 outcomes").hasSize(9);
                    assertThat(value(attempts, "1", "failure")).isEqualTo(1);
                    assertThat(value(attempts, "2", "success")).isEqualTo(1);
                    assertThat(value(attempts, "1", "rejected")).isEqualTo(1);
                    assertThat(value(attempts, "3", "failure")).isZero();

                    List<DoublePointData> durations = metric(metrics, "r4c.retry.attempts.duration").getDoubleSumData()
                            .getPoints().stream().filter(p -> "stock".equals(p.getAttributes().get(NAME))).toList();
                    assertThat(durations.stream().filter(p -> matches(p.getAttributes(), "2", "success")))
                            .singleElement().satisfies(p -> assertThat(p.getValue()).isEqualTo(0.03, within()));
                    assertThat(metrics.stream().filter(m -> m.getName().startsWith("r4c.retry.attempts"))
                            .flatMap(m -> m.getData().getPoints().stream())
                            .filter(p -> "prices".equals(p.getAttributes().get(NAME)))).as("a retry without the key")
                            .isEmpty();
                });
    }

    /** {@code stock}: a call that fails once and then succeeds, and a call that the forced-open breaker rejects. */
    private static void callFailingOnceThenRejected(ApplicationContext context) throws InterruptedException {
        Stock stock = context.getBean(Stock.class);
        assertThat(stock.level("A1")).isEqualTo("A1:7");
        context.getBean(ResilienceRegistry.class).circuitBreaker("stock").forceOpen();
        assertThatThrownBy(() -> stock.level("A1")).isInstanceOf(CallNotPermittedException.class);
    }

    private static double count(MeterRegistry meters, String name, String attempt, String outcome) {
        FunctionCounter counter = meters.get(name).tag("name", "stock").tag("attempt", attempt).tag("outcome", outcome)
                .functionCounter();
        return Math.round(counter.count() * 1e6) / 1e6;
    }

    private static MetricData metric(Collection<MetricData> metrics, String name) {
        return metrics.stream().filter(m -> m.getName().equals(name)).findFirst()
                .orElseThrow(() -> new AssertionError("no metric " + name));
    }

    private static long value(List<LongPointData> points, String attempt, String outcome) {
        return points.stream().filter(p -> matches(p.getAttributes(), attempt, outcome))
                .mapToLong(LongPointData::getValue).sum();
    }

    private static boolean matches(Attributes attributes, String attempt, String outcome) {
        return attempt.equals(attributes.get(ATTEMPT)) && outcome.equals(attributes.get(OUTCOME));
    }

    private static org.assertj.core.data.Offset<Double> within() {
        return org.assertj.core.data.Offset.offset(1e-9);
    }
}
