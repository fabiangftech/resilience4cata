package dev.resilience4cata.examples;

import static org.assertj.core.api.Assertions.assertThat;

import dev.resilience4cata.Pipeline;
import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.RetryConfig;
import dev.resilience4cata.Ticker;
import dev.resilience4cata.testkit.ManualClock;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The metrics only a call inside a {@code Deadline} produces: {@code r4c.retry.gave.up} and {@code r4c.hedge.skipped}
 * with {@code reason=deadline}. {@link MetricsParityTest#produceEveryMetric} runs them, so {@link ContractTest} checks
 * those lines with every other one.
 *
 * <p>{@code Deadline} is reached by reflection: in {@code -Pr4c.generatedBy=baseline} the test sources compile against
 * the last release, which has no {@code Deadline}, but they run on this build's core, which has it. So the baseline
 * run still produces, and checks, the whole metrics contract, and the parity and contract tests need no exclusion.
 * Call {@code Deadline} directly once {@code r4c.apiBaseline} is 1.4.0 or later.
 */
final class DeadlineMetricScenarios {

    private DeadlineMetricScenarios() {
    }

    static void produce(ResilienceRegistry registry, ManualClock clock) throws Exception {
        // A retry whose second attempt would start after the deadline: it gives up for the deadline.
        Pipeline<String> late = Pipeline.builder(registry, "retry-deadline", String.class)
                .retry(r -> r.delay(Duration.ofSeconds(1)).jitter(RetryConfig.Jitter.NONE)).build();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        within(Duration.ofMillis(500), clock, () -> {
            try {
                late.execute(() -> {
                    throw new IOException("down");
                });
            } catch (Throwable thrown) {
                failure.set(thrown);
            }
        });
        assertThat(failure.get()).isInstanceOf(IOException.class);

        // A hedge that would start after the deadline: it is skipped for the deadline.
        Pipeline<String> deadlined = Pipeline.builder(registry, "hedge-deadline", String.class)
                .hedge(h -> h.delay(Duration.ofMillis(10)).budgetPercent(100)).build();
        CompletableFuture<String> pending = new CompletableFuture<>();
        AtomicReference<CompletableFuture<String>> tooLate = new AtomicReference<>();
        within(Duration.ofMillis(5), clock, () -> tooLate.set(deadlined.executeAsync(() -> pending)));
        clock.advance(Duration.ofMillis(10));
        tooLate.get().cancel(true);
    }

    /** {@code Deadline.after(timeout, clock).run(task)}. */
    private static void within(Duration timeout, Ticker clock, Runnable task) throws Exception {
        Class<?> deadline = Class.forName("dev.resilience4cata.Deadline");
        Object opened = deadline.getMethod("after", Duration.class, Ticker.class).invoke(null, timeout, clock);
        try {
            deadline.getMethod("run", Runnable.class).invoke(opened, task);
        } catch (InvocationTargetException e) {
            if (e.getCause() instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw e;
        }
    }
}
