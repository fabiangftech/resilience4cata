package dev.resilience4cata.quarkus.deployment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.resilience4cata.CallNotPermittedException;
import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.quarkus.deployment.fixtures.AttemptStock;
import dev.resilience4cata.quarkus.deployment.fixtures.AttemptStock$Resilient;
import dev.resilience4cata.quarkus.deployment.fixtures.TestClock;
import io.micrometer.core.instrument.FunctionCounter;
import io.micrometer.core.instrument.MeterRegistry;
import io.quarkus.test.QuarkusExtensionTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

/**
 * {@code r4c.retry.attempts} and {@code r4c.retry.attempts.duration} end to end in a Quarkus application: the retry's
 * {@code recordAttempts} and {@code record-latency} come from its {@code application.properties}, an annotated bean
 * fails once and then succeeds, and the application's {@link MeterRegistry} has the attempts by number and outcome.
 * The retry {@code prices}, left without the key, exports no attempts. Attempts take time on the {@code ManualClock},
 * so the durations are exact.
 */
class AttemptMetricsTest {

    @RegisterExtension
    static final QuarkusExtensionTest TEST = new QuarkusExtensionTest()
            .withApplicationRoot(jar -> jar.addClasses(AttemptStock.class, AttemptStock$Resilient.class,
                    TestClock.class)
                    .addAsResource("attempt-metrics.properties", "application.properties"));

    @Inject
    AttemptStock stock;

    @Inject
    ResilienceRegistry registry;

    @Inject
    MeterRegistry meters;

    @Test
    void theKeysExportEachAttemptByNumberAndOutcomeWithItsDuration() throws InterruptedException {
        assertThat(stock.level("A1")).isEqualTo("A1:7");
        registry.circuitBreaker("stock").forceOpen();
        assertThatThrownBy(() -> stock.level("A1")).isInstanceOf(CallNotPermittedException.class);
        assertThat(stock.price("A1")).isEqualTo("A1:9.99");

        assertThat(count("r4c.retry.attempts", "1", "failure")).isEqualTo(1);
        assertThat(count("r4c.retry.attempts", "2", "success")).isEqualTo(1);
        assertThat(count("r4c.retry.attempts", "1", "rejected")).as("the forced-open breaker").isEqualTo(1);
        assertThat(count("r4c.retry.attempts", "2", "failure")).isZero();
        assertThat(count("r4c.retry.attempts", "3", "success")).isZero();
        assertThat(meters.find("r4c.retry.attempts").tag("name", "stock").functionCounters())
                .as("attempts 1 to 3 (maxAttempts), 3 outcomes").hasSize(9);

        assertThat(count("r4c.retry.attempts.duration", "1", "failure")).isEqualTo(0.02);
        assertThat(count("r4c.retry.attempts.duration", "2", "success")).isEqualTo(0.03);
        assertThat(meters.find("r4c.retry.attempts.duration").tag("name", "stock").functionCounters()).hasSize(9)
                .allSatisfy(c -> assertThat(c.getId().getBaseUnit()).isEqualTo("seconds"));

        assertThat(meters.find("r4c.retry.attempts").tag("name", "prices").meters()).as("a retry without the key")
                .isEmpty();
        assertThat(meters.find("r4c.retry.attempts.duration").tag("name", "prices").meters()).isEmpty();
        assertThat(registry.retry("prices").attemptStats()).isNull();
    }

    private double count(String name, String attempt, String outcome) {
        FunctionCounter counter = meters.get(name).tag("name", "stock").tag("attempt", attempt).tag("outcome", outcome)
                .functionCounter();
        return Math.round(counter.count() * 1e6) / 1e6;
    }
}
