package dev.resilience4cata.examples;

import static org.assertj.core.api.Assertions.assertThat;

import dev.resilience4cata.CallTimeoutException;
import dev.resilience4cata.Deadline;
import dev.resilience4cata.Pipeline;
import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.Resilient;
import dev.resilience4cata.RetryConfig;
import dev.resilience4cata.testkit.ManualClock;
import dev.resilience4cata.testkit.ResilienceTesting;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * {@code @Timeout(total = ...)} in generated code and {@code .timeout(t -> t.total(...))} in a pipeline end every
 * call the same way, on two manual clocks: the same timeline, the same attempts, the same failure, and the same
 * fallback, which runs outside the total with the caller's deadline. Twins of {@link TimeoutTotalEndToEndTest}.
 */
class PipelineTotalEquivalenceTest {

    @AfterEach
    void clearInterrupt() {
        Thread.interrupted();
    }

    /** One side of a twin: its clock, the calls it made, and what its fallback saw. */
    private static final class Side {
        final ManualClock clock = new ManualClock();
        final ResilienceRegistry registry = ResilienceTesting.registry(clock).build();
        final AtomicInteger calls = new AtomicInteger();
        final List<String> seen = new ArrayList<>();

        String hang() {
            calls.incrementAndGet();
            try {
                while (true) {
                    clock.sleep(Duration.ofMillis(1));
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrupted", e);
            }
        }

        String fallback(Throwable failure) {
            seen.add(failure.getClass().getSimpleName() + (Deadline.current() == null ? "" : " in a deadline"));
            return "cached";
        }

        Pipeline<String> pipeline(String id, boolean withFallback) {
            Pipeline.Builder<String> builder = Pipeline.builder(registry, id, String.class)
                    .retry(r -> r.maxAttempts(3).delay(Duration.ofMillis(150)).backoff(RetryConfig.Backoff.FIXED)
                            .jitter(RetryConfig.Jitter.NONE))
                    .timeout(t -> t.timeout(Duration.ofMillis(200)).total(Duration.ofMillis(500)));
            return withFallback ? builder.fallback(this::fallback).build() : builder.build();
        }

        TimeoutTotalClient generated() {
            return Resilient.of(TimeoutTotalClient.class, new TimeoutTotalClient() {
                @Override
                public String quote(String sku) {
                    return hang();
                }

                @Override
                public CompletableFuture<String> quoteAsync(String sku) {
                    calls.incrementAndGet();
                    return new CompletableFuture<>();
                }

                @Override
                public String withFallback(String sku) {
                    return hang();
                }

                @Override
                public CompletableFuture<String> withFallbackAsync(String sku) {
                    calls.incrementAndGet();
                    return new CompletableFuture<>();
                }

                @Override
                public String totalOnly(String sku) {
                    return hang();
                }

                @Override
                public String outer(String sku) {
                    return hang();
                }

                @Override
                public String cached(String sku, Throwable failure) {
                    return fallback(failure);
                }

                @Override
                public String cachedAsync(String sku, Throwable failure) {
                    return fallback(failure);
                }
            }, registry);
        }
    }

    private static String outcome(Side side, Step step) {
        try {
            return step.run() + " at " + side.clock.elapsed().toMillis() + " ms after " + side.calls + " calls";
        } catch (CallTimeoutException e) {
            return "timeout of " + e.timeout().toMillis() + " ms" + (e.cutByDeadline() ? " (cut)" : "") + " at "
                    + side.clock.elapsed().toMillis() + " ms after " + side.calls + " calls";
        } catch (Exception e) {
            return e.getClass().getSimpleName() + " after " + side.calls + " calls";
        }
    }

    private interface Step {
        String run() throws Exception;
    }

    @Test
    void theTotalCutsTheSameAttempt() {
        Side generated = new Side();
        Side pipeline = new Side();
        TimeoutTotalClient client = generated.generated();
        Pipeline<String> twin = pipeline.pipeline("total", false);

        String expected = outcome(generated, () -> client.quote("sku"));
        String actual = outcome(pipeline, () -> twin.execute(pipeline::hang));

        assertThat(actual).isEqualTo(expected).isEqualTo("timeout of 150 ms (cut) at 500 ms after 2 calls");
    }

    @Test
    void theFallbackRunsOutsideTheTotal() {
        Side generated = new Side();
        Side pipeline = new Side();
        TimeoutTotalClient client = generated.generated();
        Pipeline<String> twin = pipeline.pipeline("total-fallback", true);

        String expected = outcome(generated, () -> client.withFallback("sku"));
        String actual = outcome(pipeline, () -> twin.execute(pipeline::hang));

        assertThat(actual).isEqualTo(expected).isEqualTo("cached at 500 ms after 2 calls");
        assertThat(pipeline.seen).isEqualTo(generated.seen).containsExactly("CallTimeoutException");
    }

    @Test
    void aCallTooLateGoesToTheFallbackWithoutACall() {
        Side generated = new Side();
        Side pipeline = new Side();
        TimeoutTotalClient client = generated.generated();
        Pipeline<String> twin = pipeline.pipeline("total-late", true);

        String expected = outcome(generated,
                () -> Deadline.after(Duration.ZERO, generated.clock).call(() -> client.withFallback("sku")));
        String actual = outcome(pipeline,
                () -> Deadline.after(Duration.ZERO, pipeline.clock).call(() -> twin.execute(pipeline::hang)));

        assertThat(actual).isEqualTo(expected).isEqualTo("cached at 0 ms after 0 calls");
        assertThat(pipeline.seen).isEqualTo(generated.seen)
                .containsExactly("DeadlineExceededException in a deadline");
    }

    @Test
    void anAsynchronousCallEndsTheSameWay() {
        Side generated = new Side();
        Side pipeline = new Side();
        TimeoutTotalClient client = generated.generated();
        Pipeline<String> twin = pipeline.pipeline("total-async", true);

        CompletableFuture<String> fromGenerated = client.withFallbackAsync("sku");
        CompletableFuture<String> fromPipeline = twin.executeAsync(() -> {
            pipeline.calls.incrementAndGet();
            return new CompletableFuture<>();
        });
        generated.clock.advanceUntilIdle();
        pipeline.clock.advanceUntilIdle();

        String expected = outcome(generated, fromGenerated::join);
        String actual = outcome(pipeline, fromPipeline::join);
        assertThat(actual).isEqualTo(expected).isEqualTo("cached at 500 ms after 2 calls");
        assertThat(pipeline.seen).isEqualTo(generated.seen).containsExactly("CallTimeoutException");
    }

    @Test
    void anAsynchronousCallTooLateGoesToTheFallback() {
        Side generated = new Side();
        Side pipeline = new Side();
        TimeoutTotalClient client = generated.generated();
        Pipeline<String> twin = pipeline.pipeline("total-async-late", true);

        CompletableFuture<String> fromGenerated = Deadline.after(Duration.ZERO, generated.clock)
                .call(() -> client.withFallbackAsync("sku"));
        CompletableFuture<String> fromPipeline = Deadline.after(Duration.ZERO, pipeline.clock)
                .call(() -> twin.executeAsync(() -> {
                    pipeline.calls.incrementAndGet();
                    return new CompletableFuture<>();
                }));

        assertThat(outcome(pipeline, fromPipeline::join)).isEqualTo(outcome(generated, fromGenerated::join))
                .isEqualTo("cached at 0 ms after 0 calls");
        assertThat(pipeline.seen).isEqualTo(generated.seen);
    }
}
