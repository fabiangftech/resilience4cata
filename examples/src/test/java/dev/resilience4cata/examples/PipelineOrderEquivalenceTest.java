package dev.resilience4cata.examples;

import static org.assertj.core.api.Assertions.assertThat;

import dev.resilience4cata.Pipeline;
import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.Resilient;
import dev.resilience4cata.RetryConfig;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.IntPredicate;
import org.junit.jupiter.api.Test;

/**
 * Runs the same scripted failures through generated code with {@code @PolicyOrder} and through a pipeline with the
 * same configuration and {@code order(...)}, and checks that every call ends the same way.
 */
class PipelineOrderEquivalenceTest {

    private static final String PREFIX = PipelineOrderEquivalentClient.class.getName() + "#";

    private final ResilienceRegistry registry = ResilienceRegistry.builder().build();

    private static PipelineOrderEquivalentClient generated(PipelineLegacyGateway gateway, ResilienceRegistry registry) {
        return Resilient.of(PipelineOrderEquivalentClient.class, new PipelineOrderEquivalentClient() {
            @Override
            public String breakerOutside(String order) throws IOException {
                return gateway.charge(order);
            }

            @Override
            public CompletableFuture<String> breakerOutsideAsync(String order) {
                return gateway.chargeAsync(order);
            }

            @Override
            public String limitedOutside(String order) throws IOException {
                return gateway.charge(order);
            }
        }, registry);
    }

    private interface Step {
        String run() throws Exception;
    }

    /** Runs {@code count} calls and records how each one ended. */
    private static List<String> trace(int count, Step step) {
        List<String> outcomes = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            try {
                outcomes.add(step.run());
            } catch (Exception e) {
                outcomes.add(e.getClass().getSimpleName());
            }
        }
        return outcomes;
    }

    private static Pipeline<String> breakerOutsidePipeline(ResilienceRegistry registry, String id) {
        return Pipeline.builder(registry, id, String.class)
                .retry(r -> r.maxAttempts(3).delay(Duration.ZERO).jitter(RetryConfig.Jitter.NONE))
                .circuitBreaker(cb -> cb.windowSize(4).minimumCalls(4).failureRateThreshold(50)
                        .waitInOpen(Duration.ofHours(1)))
                .classifier(new PipelineEquivalentClient.Busy())
                .order(Pipeline.Layer.CIRCUIT_BREAKER, Pipeline.Layer.RETRY)
                .fallbackHandler(new PipelineEquivalentClient.Pending())
                .build();
    }

    @Test
    void aBreakerOutsideTheRetryEndsEveryCallTheSameWaySyncAndAsync() {
        IntPredicate fails = call -> call % 4 != 0;
        IntPredicate busy = call -> call % 7 == 0;
        PipelineLegacyGateway forGenerated = new PipelineLegacyGateway(fails, busy);
        PipelineLegacyGateway forPipeline = new PipelineLegacyGateway(fails, busy);
        PipelineOrderEquivalentClient client = generated(forGenerated, registry);
        Pipeline<String> pipeline = breakerOutsidePipeline(registry, "breaker-outside");

        List<String> expected = trace(8, () -> client.breakerOutside("o"));
        List<String> actual = trace(8, () -> pipeline.execute(() -> forPipeline.charge("o")));

        assertThat(actual).isEqualTo(expected);
        assertThat(expected).as("the fallback around the breaker sees one attempt, then the open breaker")
                .contains("pending after 1: IOException", "pending after 1: CallNotPermittedException");
        assertThat(forPipeline.calls()).isEqualTo(forGenerated.calls());
        assertThat(registry.circuitBreaker("breaker-outside").state())
                .isEqualTo(registry.circuitBreaker(PREFIX + "breakerOutside(java.lang.String)").state());

        ResilienceRegistry asyncRegistry = ResilienceRegistry.builder().build();
        PipelineLegacyGateway asyncForGenerated = new PipelineLegacyGateway(fails, busy);
        PipelineLegacyGateway asyncForPipeline = new PipelineLegacyGateway(fails, busy);
        PipelineOrderEquivalentClient asyncClient = generated(asyncForGenerated, asyncRegistry);
        Pipeline<String> asyncPipeline = breakerOutsidePipeline(asyncRegistry, "breaker-outside");
        List<String> expectedAsync = trace(8, () -> asyncClient.breakerOutsideAsync("o").get(5, TimeUnit.SECONDS));
        List<String> actualAsync = trace(8, () -> asyncPipeline
                .executeAsync(() -> asyncForPipeline.chargeAsync("o")).get(5, TimeUnit.SECONDS));

        assertThat(actualAsync).isEqualTo(expectedAsync).isEqualTo(expected);
        assertThat(asyncForPipeline.calls()).isEqualTo(asyncForGenerated.calls()).isEqualTo(forGenerated.calls());
    }

    @Test
    void aRateLimiterOutsideTheRetryRejectsTheSameCalls() {
        IntPredicate script = call -> call % 3 != 0; // two failures, then a success
        PipelineLegacyGateway forGenerated = new PipelineLegacyGateway(script);
        PipelineLegacyGateway forPipeline = new PipelineLegacyGateway(script);
        PipelineOrderEquivalentClient client = generated(forGenerated, registry);
        Pipeline<String> pipeline = Pipeline.builder(registry, "limited-outside", String.class)
                .retry(r -> r.maxAttempts(3).delay(Duration.ZERO).jitter(RetryConfig.Jitter.NONE))
                .rateLimiter(rl -> rl.permits(2).period(Duration.ofHours(1)))
                .timeout(t -> t.timeout(Duration.ofSeconds(1)))
                .order(Pipeline.Layer.RATE_LIMITER, Pipeline.Layer.RETRY)
                .build();

        List<String> expected = trace(3, () -> client.limitedOutside("o"));
        List<String> actual = trace(3, () -> pipeline.execute(() -> forPipeline.charge("o")));

        assertThat(actual).isEqualTo(expected)
                .containsExactly("receipt o (call 3)", "receipt o (call 6)", "RateLimitExceededException");
        assertThat(forPipeline.calls()).isEqualTo(forGenerated.calls());
    }
}
