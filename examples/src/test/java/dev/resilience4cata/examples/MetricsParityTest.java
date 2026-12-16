package dev.resilience4cata.examples;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.resilience4cata.BulkheadFullException;
import dev.resilience4cata.CircuitBreakerHandle;
import dev.resilience4cata.Pipeline;
import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.config.ResilienceConfig;
import dev.resilience4cata.micrometer.MicrometerMetrics;
import dev.resilience4cata.opentelemetry.OpenTelemetryMetrics;
import dev.resilience4cata.testkit.ManualClock;
import dev.resilience4cata.testkit.ResilienceTesting;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.opentelemetry.sdk.metrics.SdkMeterProvider;
import io.opentelemetry.sdk.metrics.data.MetricData;
import io.opentelemetry.sdk.testing.exporter.InMemoryMetricReader;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;

/**
 * The Micrometer and OpenTelemetry modules report the same metrics with the same help text, so that a
 * dashboard or an alert written for one reads the same with the other. Both modules watch one registry
 * here, and every metric of the specification is produced at least once.
 */
public class MetricsParityTest {

    private final ManualClock clock = new ManualClock();
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final InMemoryMetricReader reader = InMemoryMetricReader.create();
    private final SdkMeterProvider provider = SdkMeterProvider.builder().registerMetricReader(reader).build();

    @Test
    void bothModulesReportTheSameMetricsWithTheSameDescriptions() throws Exception {
        MicrometerMetrics micrometer = MicrometerMetrics.create(meters);
        OpenTelemetryMetrics openTelemetry = OpenTelemetryMetrics.create(provider);
        ResilienceRegistry registry = micrometer.register(openTelemetry.register(
                withCallMetrics(ResilienceTesting.registry(clock)))).build();
        micrometer.bindTo(registry);
        openTelemetry.bindTo(registry);

        produceEveryMetric(registry, clock);

        Map<String, String> fromMicrometer = new TreeMap<>();
        for (Meter meter : meters.getMeters()) {
            fromMicrometer.put(meter.getId().getName(), meter.getId().getDescription());
        }
        Map<String, String> fromOpenTelemetry = new TreeMap<>();
        for (MetricData metric : reader.collectAllMetrics()) {
            fromOpenTelemetry.put(metric.getName(), metric.getDescription());
        }

        assertThat(fromMicrometer).as("every metric of the specification").hasSize(28);
        assertThat(fromOpenTelemetry).isEqualTo(fromMicrometer);
        provider.close();
    }

    /** Produces every metric of the specification at least once; {@link ContractTest} reuses it. */
    static void produceEveryMetric(ResilienceRegistry registry, ManualClock clock) throws Exception {
        // Retries and give-ups.
        Pipeline<String> retried = Pipeline.builder(registry, "payments", String.class)
                .retry(r -> r.maxAttempts(2).delay(Duration.ZERO)).build();
        assertThatThrownBy(() -> retried.execute(() -> {
            throw new IOException("down");
        })).isInstanceOf(IOException.class);

        // Every other reason a retry gives up (R2-METRICS-3).
        Pipeline<String> aborted = Pipeline.builder(registry, "retry-not-retryable", String.class)
                .retry(r -> r.abortOn(List.of(IllegalStateException.class))).build();
        assertThatThrownBy(() -> aborted.execute(() -> {
            throw new IllegalStateException("bad request");
        })).isInstanceOf(IllegalStateException.class);
        Pipeline<String> bounded = Pipeline.builder(registry, "retry-max-duration", String.class)
                .retry(r -> r.maxAttempts(5).delay(Duration.ofSeconds(2)).maxDuration(Duration.ofSeconds(1))).build();
        assertThatThrownBy(() -> bounded.execute(() -> {
            throw new IOException("down");
        })).isInstanceOf(IOException.class);
        Pipeline<String> interrupted = Pipeline.builder(registry, "retry-interrupted", String.class).retry().build();
        assertThatThrownBy(() -> interrupted.execute(() -> {
            throw new InterruptedException("stopped");
        })).isInstanceOf(InterruptedException.class);
        Thread.interrupted();
        Pipeline<String> classified = Pipeline.builder(registry, "retry-classifier-failed", String.class).retry()
                .classifier((result, failure) -> {
                    throw new IllegalArgumentException("classifier failed");
                }).build();
        assertThatThrownBy(() -> classified.execute(() -> "a")).isInstanceOf(IllegalArgumentException.class);
        Pipeline<String> budgeted = Pipeline.builder(registry, "retry-budget", String.class)
                .retry(r -> r.delay(Duration.ZERO).budgetPercent(1).budgetMinRetriesPerSecond(0)).build();
        assertThatThrownBy(() -> budgeted.execute(() -> {
            throw new IOException("down");
        })).isInstanceOf(IOException.class);
        // The reasons only a deadline produces, retry and hedge (see DeadlineMetricScenarios).
        DeadlineMetricScenarios.produce(registry, clock);

        // A breaker through every state: each from and each to of a transition (R2-METRICS-3).
        Pipeline<String> cycled = Pipeline.builder(registry, "ledger", String.class)
                .circuitBreaker(cb -> cb.windowSize(1).minimumCalls(1).waitInOpen(Duration.ofSeconds(1)).halfOpenCalls(1))
                .build();
        failOnce(cycled); // closed -> open
        clock.advance(Duration.ofSeconds(1));
        failOnce(cycled); // open -> half_open, then half_open -> open
        clock.advance(Duration.ofSeconds(1));
        cycled.execute(() -> "ok"); // open -> half_open, then half_open -> closed
        CircuitBreakerHandle ledger = registry.circuitBreaker("ledger");
        ledger.forceOpen(); // closed -> forced_open
        ledger.disable(); // forced_open -> disabled
        ledger.reset(); // disabled -> closed

        // A breaker whose window is full, with slow-call detection: both rates have a value.
        Pipeline<String> measured = Pipeline.builder(registry, "search", String.class)
                .circuitBreaker(cb -> cb.windowSize(2).minimumCalls(2).slowCallDuration(Duration.ofSeconds(1)))
                .build();
        measured.execute(() -> "a");
        measured.execute(() -> "b");

        // A breaker that opens and rejects: transitions, rejections, state.
        Pipeline<String> opened = Pipeline.builder(registry, "inventory", String.class)
                .circuitBreaker(cb -> cb.windowSize(2).minimumCalls(2).failureRateThreshold(50)).build();
        opened.execute(() -> "ok");
        assertThatThrownBy(() -> opened.execute(() -> {
            throw new IOException("down");
        })).isInstanceOf(IOException.class);
        assertThatThrownBy(() -> opened.execute(() -> "ok")).isInstanceOf(dev.resilience4cata.CallNotPermittedException.class);

        // Timeouts and fallbacks.
        Pipeline<String> timed = Pipeline.builder(registry, "catalog", String.class)
                .timeout(t -> t.timeout(Duration.ofSeconds(1))).build();
        assertThatThrownBy(() -> timed.execute(() -> {
            clock.sleep(Duration.ofSeconds(2));
            return "late";
        })).isInstanceOf(dev.resilience4cata.CallTimeoutException.class);
        Pipeline<String> fallback = Pipeline.builder(registry, "prices", String.class).fallback(failure -> "cached").build();
        assertThat(fallback.execute(() -> {
            throw new UncheckedIOException(new IOException("down"));
        })).isEqualTo("cached");

        // Hedges: one that wins after the delay, one where every attempt fails, one skipped by its budget.
        Pipeline<String> hedged = Pipeline.builder(registry, "lookups", String.class)
                .hedge(h -> h.delay(Duration.ofMillis(10)).budgetPercent(0)).build();
        CompletableFuture<String> slow = new CompletableFuture<>();
        int[] calls = {0};
        CompletableFuture<String> won = hedged.executeAsync(() -> calls[0]++ == 0 ? slow : CompletableFuture.completedFuture("fast"));
        clock.advance(Duration.ofMillis(10));
        assertThat(won).isCompletedWithValue("fast");
        CompletableFuture<String> failed = hedged.executeAsync(() -> CompletableFuture.failedFuture(new IOException("down")));
        clock.advance(Duration.ZERO); // the hedge after a failure starts at the next advance of the clock
        assertThat(failed).isCompletedExceptionally();
        Pipeline<String> rare = Pipeline.builder(registry, "rare", String.class)
                .hedge(h -> h.budgetMinHedgesPerSecond(0)).build();
        CompletableFuture<String> skipped = rare.executeAsync(() -> CompletableFuture.failedFuture(new IOException("down")));
        clock.advance(Duration.ZERO); // the budget is asked when the hedge would start
        assertThat(skipped).isCompletedExceptionally();

        // Every other reason a hedge is not started (R2-METRICS-3): a rejected attempt, and an aborting failure.
        Pipeline<String> rejecting = Pipeline.builder(registry, "hedge-rejected", String.class)
                .hedge(h -> h.delay(Duration.ofMillis(10)).budgetPercent(100))
                .circuitBreaker().build();
        registry.circuitBreaker("hedge-rejected").forceOpen();
        CompletableFuture<String> rejected = rejecting.executeAsync(() -> CompletableFuture.completedFuture("never"));
        clock.advance(Duration.ofMillis(10));
        assertThat(rejected).isCompletedExceptionally();
        Pipeline<String> aborting = Pipeline.builder(registry, "hedge-aborted", String.class)
                .hedge(h -> h.delay(Duration.ofMillis(10)).budgetPercent(100).abortOn(List.of(IllegalStateException.class)))
                .build();
        CompletableFuture<String> abortedHedge = aborting.executeAsync(
                () -> CompletableFuture.failedFuture(new IllegalStateException("bad request")));
        clock.advance(Duration.ZERO);
        assertThat(abortedHedge).isCompletedExceptionally();

        // An adaptive limit that rejects and moves its limit: rejections, limit changes, gauges.
        Pipeline<String> adaptive = Pipeline.builder(registry, "orders", String.class)
                .adaptiveLimit(a -> a.algorithm(dev.resilience4cata.AdaptiveLimitConfig.Algorithm.AIMD).initialLimit(1)
                        .minWindowSamples(1))
                .build();
        adaptive.execute(() -> {
            assertThatThrownBy(() -> adaptive.execute(() -> "nested")).isInstanceOf(dev.resilience4cata.AdaptiveLimitFullException.class);
            clock.advance(Duration.ofSeconds(1));
            return "o";
        });

        // Bulkhead and rate limiter gauges.
        Pipeline.builder(registry, "reports", String.class).bulkhead(b -> b.maxConcurrent(1)).build().execute(() -> "r");
        Pipeline.builder(registry, "quotes", String.class)
                .rateLimiter(r -> r.permits(2).period(Duration.ofSeconds(1))).build().execute(() -> "q");

        // Call counts and their durations: recordLatency on a retry, a breaker and a timeout (withCallMetrics).
        Pipeline<String> counted = Pipeline.builder(registry, CALL_METRICS, String.class)
                .retry(r -> r.maxAttempts(2).delay(Duration.ZERO)).circuitBreaker()
                .timeout(t -> t.timeout(Duration.ofSeconds(1))).build();
        counted.execute(() -> "a");

        // Attempts by number and outcome, and their durations: recordAttempts and recordLatency on a retry
        // (withCallMetrics). A Pipeline, whose retry runs in the core, so that the attempts are recorded whatever
        // processor generated the examples (the generated-code check runs this with code from the last release).
        Pipeline<String> attempted = Pipeline.builder(registry, ATTEMPT_METRICS, String.class)
                .retry(r -> r.maxAttempts(4).delay(Duration.ZERO)).build();
        int[] attempt = {0};
        attempted.execute(() -> switch (++attempt[0]) {
            case 1 -> throw new IOException("down"); // attempt 1: failure
            case 2 -> throw new BulkheadFullException(ATTEMPT_METRICS); // attempt 2: rejected
            case 3 -> throw new IOException("down again"); // attempt 3: failure
            default -> "fourth"; // attempt 4+: success
        });
    }

    private static void failOnce(Pipeline<String> pipeline) {
        assertThatThrownBy(() -> pipeline.execute(() -> {
            throw new IOException("down");
        })).isInstanceOf(IOException.class);
    }

    /** The pipeline id whose retry, breaker and timeout record their calls, set by {@link #withCallMetrics}. */
    public static final String CALL_METRICS = "accounts";

    /** The pipeline id whose retry records its attempts, with their durations, set by {@link #withCallMetrics}. */
    public static final String ATTEMPT_METRICS = "attempted";

    /**
     * Turns on {@code recordLatency} for the {@value #CALL_METRICS} instances, and {@code recordAttempts} with
     * {@code recordLatency} for the {@value #ATTEMPT_METRICS} retry, through configuration keys rather than the
     * builders' {@code recordLatency(true)}: these test sources also compile against the last release (the
     * generated-code check), whose builders do not have them.
     */
    public static ResilienceRegistry.Builder withCallMetrics(ResilienceRegistry.Builder registry) {
        Properties keys = new Properties();
        for (String policy : List.of("retry", "circuitBreaker", "timeout")) {
            keys.setProperty("instances." + CALL_METRICS + "." + policy + ".recordLatency", "true");
        }
        keys.setProperty("instances." + ATTEMPT_METRICS + ".retry.recordAttempts", "true");
        keys.setProperty("instances." + ATTEMPT_METRICS + ".retry.recordLatency", "true");
        return ResilienceConfig.builder().properties("call metrics", keys).build().applyTo(registry);
    }
}
