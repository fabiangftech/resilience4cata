package dev.resilience4cata.micrometer;

import static org.assertj.core.api.Assertions.assertThat;

import dev.resilience4cata.Pipeline;
import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.testkit.ManualClock;
import dev.resilience4cata.testkit.ResilienceTesting;
import io.micrometer.core.instrument.FunctionCounter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.time.Duration;
import org.junit.jupiter.api.Test;

/**
 * R2-METRICS-1: an operation fails twice and succeeds on its third attempt, and the metrics show one logical call,
 * three attempts and a success. Since R2-METRICS-2 the three attempts are read directly, with {@code recordAttempts},
 * from {@code r4c.retry.attempts}: attempt 1 and 2 failed, attempt 3 succeeded, with no formula. The other reads
 * ({@code 1 + r4c.retry.retries}, and the breaker inside the retry, which records every attempt) are kept unchanged,
 * which shows that the attempt metric changes no other metric.
 */
class RetryAcceptanceTest {

    private final ManualClock clock = new ManualClock();
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final MicrometerMetrics metrics = MicrometerMetrics.create(meters);
    private final ResilienceRegistry registry = metrics.register(ResilienceTesting.registry(clock)).build();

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
        // one logical call, and it succeeded
        assertThat(calls("r4c.retry.calls", "success_with_retry")).isEqualTo(1);
        assertThat(calls("r4c.retry.calls", "success_without_retry")).isZero();
        assertThat(calls("r4c.retry.calls", "failure_with_retry")).isZero();
        assertThat(calls("r4c.retry.calls", "failure_without_retry")).isZero();
        assertThat(meters.find("r4c.retry.gave.up").counters()).allSatisfy(c -> assertThat(c.count()).isZero());
        // three attempts: the first, and one per retry
        double retries = meters.get("r4c.retry.retries").tag("name", "quotes").counter().count();
        assertThat(1 + retries).isEqualTo(3);
        // the breaker inside the retry sees each attempt: two failures, then the success
        assertThat(calls("r4c.circuitbreaker.calls", "failure")).isEqualTo(2);
        assertThat(calls("r4c.circuitbreaker.calls", "success")).isEqualTo(1);
        // the attempts themselves, by number: read directly
        assertThat(attempts("1", "failure")).isEqualTo(1);
        assertThat(attempts("2", "failure")).isEqualTo(1);
        assertThat(attempts("3", "success")).isEqualTo(1);
        assertThat(meters.find("r4c.retry.attempts").functionCounters()).as("nothing else").hasSize(9)
                .filteredOn(c -> c.count() > 0).hasSize(3);
    }

    private double attempts(String attempt, String outcome) {
        return meters.get("r4c.retry.attempts").tag("name", "quotes").tag("attempt", attempt).tag("outcome", outcome)
                .functionCounter().count();
    }

    private double calls(String name, String outcome) {
        FunctionCounter counter = meters.get(name).tag("name", "quotes").tag("outcome", outcome).functionCounter();
        return counter.count();
    }
}
