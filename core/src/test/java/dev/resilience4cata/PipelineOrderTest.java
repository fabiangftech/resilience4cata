package dev.resilience4cata;

import static dev.resilience4cata.Pipeline.Layer.ADAPTIVE_LIMIT;
import static dev.resilience4cata.Pipeline.Layer.BULKHEAD;
import static dev.resilience4cata.Pipeline.Layer.CIRCUIT_BREAKER;
import static dev.resilience4cata.Pipeline.Layer.HEDGE;
import static dev.resilience4cata.Pipeline.Layer.RATE_LIMITER;
import static dev.resilience4cata.Pipeline.Layer.RETRY;
import static dev.resilience4cata.Pipeline.Layer.TIMEOUT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.resilience4cata.generated.AttemptLayers;
import dev.resilience4cata.generated.StreamCall;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/** {@link Pipeline.Builder#order}: the same nesting as {@code @PolicyOrder} in generated code. */
class PipelineOrderTest {

    private final ResilienceRegistry registry = ResilienceRegistry.builder()
            .retryDefaults(r -> r.maxAttempts(3).delay(Duration.ZERO).jitter(RetryConfig.Jitter.NONE))
            .circuitBreakerDefaults(cb -> cb.windowSize(2).minimumCalls(2).failureRateThreshold(50)
                    .waitInOpen(Duration.ofHours(1)))
            .build();

    /** Fails with an {@link IOException} the first {@code failures} times, then returns {@code "ok"}. */
    private static PipelineCall<String, IOException> failing(AtomicInteger calls, int failures) {
        return () -> {
            if (calls.incrementAndGet() <= failures) {
                throw new IOException("down " + calls.get());
            }
            return "ok";
        };
    }

    @Test
    void theListedLayersMoveTogetherToTheOutermostOfTheirPlaces() {
        assertThat(Pipeline.reorder(List.of(RETRY, CIRCUIT_BREAKER, TIMEOUT), List.of(TIMEOUT, RETRY)))
                .containsExactly(TIMEOUT, RETRY, CIRCUIT_BREAKER);
        assertThat(Pipeline.reorder(List.of(RETRY, RATE_LIMITER, TIMEOUT, BULKHEAD), List.of(BULKHEAD, RETRY)))
                .as("the layers not listed keep their default order around the moved ones")
                .containsExactly(BULKHEAD, RETRY, RATE_LIMITER, TIMEOUT);
        assertThat(Pipeline.reorder(List.of(HEDGE, CIRCUIT_BREAKER, ADAPTIVE_LIMIT), List.of(ADAPTIVE_LIMIT, HEDGE)))
                .containsExactly(ADAPTIVE_LIMIT, HEDGE, CIRCUIT_BREAKER);
    }

    @Test
    void anOrderThatChangesNothingKeepsTheDefaultCodePath() {
        assertThat(Pipeline.reorder(List.of(RETRY, CIRCUIT_BREAKER, TIMEOUT), List.of(RETRY, CIRCUIT_BREAKER))).isNull();
        assertThat(Pipeline.reorder(List.of(RETRY, CIRCUIT_BREAKER), List.of(TIMEOUT, RETRY)))
                .as("layers the pipeline does not have are ignored").isNull();
        assertThat(Pipeline.reorder(List.of(RETRY, CIRCUIT_BREAKER), List.of())).isNull();
    }

    @Test
    void aBreakerOutsideTheRetryRecordsOneOutcomePerCall() {
        Pipeline<String> outside = Pipeline.builder(registry, "outside", String.class)
                .retry().circuitBreaker().order(CIRCUIT_BREAKER, RETRY).build();
        Pipeline<String> inside = Pipeline.builder(registry, "inside", String.class).retry().circuitBreaker().build();

        assertThatThrownBy(() -> outside.execute(failing(new AtomicInteger(), 100))).isInstanceOf(IOException.class);
        assertThatThrownBy(() -> inside.execute(failing(new AtomicInteger(), 100)))
                .isInstanceOf(CallNotPermittedException.class);

        assertThat(registry.circuitBreaker("outside").state()).as("one failure in a window of two")
                .isEqualTo(CircuitBreakerState.CLOSED);
        assertThat(registry.circuitBreaker("inside").state()).isEqualTo(CircuitBreakerState.OPEN);
    }

    @Test
    void aRateLimiterOutsideTheRetryTakesOnePermitPerCall() throws IOException {
        Pipeline<String> pipeline = Pipeline.builder(registry, "limited", String.class)
                .retry().rateLimiter(rl -> rl.permits(1).period(Duration.ofHours(1)))
                .order(RATE_LIMITER, RETRY).build();
        AtomicInteger calls = new AtomicInteger();

        assertThat(pipeline.execute(failing(calls, 2))).isEqualTo("ok");
        assertThat(calls).hasValue(3);
        assertThatThrownBy(() -> pipeline.execute(failing(calls, 0))).isInstanceOf(RateLimitExceededException.class);
    }

    @Test
    void theFallbackAroundEveryLayerSeesOneAttemptWhenTheRetryIsNotOutermost() throws IOException {
        List<FallbackContext> contexts = new ArrayList<>();
        Pipeline<String> pipeline = Pipeline.builder(registry, "unfused", String.class)
                .retry().circuitBreaker().order(CIRCUIT_BREAKER, RETRY)
                .fallbackHandler(context -> {
                    contexts.add(context);
                    return "fallback";
                })
                .build();
        AtomicInteger calls = new AtomicInteger();

        assertThat(pipeline.execute(failing(calls, 100))).isEqualTo("fallback");
        assertThat(calls).hasValue(3);
        assertThat(contexts).singleElement().satisfies(context -> {
            assertThat(context.attempts()).isEqualTo(1);
            assertThat(context.failure()).isInstanceOf(IOException.class).hasMessage("down 3");
        });
    }

    @Test
    void theFallbackStaysWithTheRetryWhenTheRetryIsStillOutermost() throws IOException {
        List<Integer> attempts = new ArrayList<>();
        Pipeline<String> pipeline = Pipeline.builder(registry, "fused", String.class)
                .retry().timeout(t -> t.timeout(Duration.ofSeconds(5))).bulkhead().order(BULKHEAD, TIMEOUT)
                .fallbackHandler(context -> {
                    attempts.add(context.attempts());
                    return "fallback";
                })
                .build();

        assertThat(pipeline.execute(failing(new AtomicInteger(), 100))).isEqualTo("fallback");
        assertThat(attempts).containsExactly(3);
    }

    @Test
    void aClassifiedBreakerOutsideTheRetryThrowsItsClassifiersExceptionAsIs() {
        IllegalArgumentException broken = new IllegalArgumentException("classifier");
        Pipeline<String> pipeline = Pipeline.builder(registry, "classified-outside", String.class)
                .retry().circuitBreaker().order(CIRCUIT_BREAKER, RETRY)
                .circuitBreakerClassifier((result, failure) -> {
                    throw broken;
                })
                .build();

        assertThatThrownBy(() -> pipeline.execute(() -> "ok")).isSameAs(broken);
        assertThatThrownBy(() -> pipeline.execute(() -> "ok")).isSameAs(broken);
        assertThat(registry.circuitBreaker("classified-outside").state()).as("each call recorded as a failure")
                .isEqualTo(CircuitBreakerState.OPEN);
    }

    @Test
    void aRejectedResultGoesToTheFallbackAroundTheBreaker() throws IOException {
        List<FallbackContext> contexts = new ArrayList<>();
        Pipeline<String> pipeline = Pipeline.builder(registry, "rejected", String.class)
                .retry().circuitBreaker().order(CIRCUIT_BREAKER, RETRY)
                .retryClassifier((result, failure) -> "busy".equals(result) ? Classifier.Outcome.FAILURE
                        : Classifier.Outcome.SUCCESS)
                .onExhaustedResult(Pipeline.ExhaustedResult.THROW)
                .fallbackHandler(context -> {
                    contexts.add(context);
                    return "fallback";
                })
                .build();
        AtomicInteger calls = new AtomicInteger();

        assertThat(pipeline.execute(() -> {
            calls.incrementAndGet();
            return "busy";
        })).isEqualTo("fallback");
        assertThat(calls).hasValue(3);
        assertThat(contexts).singleElement().satisfies(context -> {
            assertThat(context.attempts()).isEqualTo(1);
            assertThat(context.failure()).isInstanceOf(ResultRejectedException.class);
        });
    }

    @Test
    void runAndExecuteAsyncUseTheSameOrder() throws Exception {
        Pipeline<String> pipeline = Pipeline.builder(registry, "async", String.class)
                .retry().circuitBreaker().order(CIRCUIT_BREAKER, RETRY)
                .fallbackHandler(context -> "fallback after " + context.attempts())
                .build();
        AtomicInteger calls = new AtomicInteger();

        CompletableFuture<String> result = pipeline.executeAsync(
                () -> CompletableFuture.failedFuture(new IOException("down " + calls.incrementAndGet())));

        assertThat(result.get(5, TimeUnit.SECONDS)).isEqualTo("fallback after 1");
        assertThat(calls).hasValue(3);
        assertThat(registry.circuitBreaker("async").state()).isEqualTo(CircuitBreakerState.CLOSED);

        AtomicInteger runs = new AtomicInteger();
        pipeline.run(() -> {
            if (runs.incrementAndGet() < 3) {
                throw new IOException("down");
            }
        });
        assertThat(runs).hasValue(3);
    }

    @Test
    void anAsyncRetryOutermostStillRunsTheFallbackWithItsAttempts() throws Exception {
        Pipeline<String> pipeline = Pipeline.builder(registry, "async-fused", String.class)
                .retry().timeout(t -> t.timeout(Duration.ofSeconds(5))).bulkhead().order(BULKHEAD, TIMEOUT)
                .fallbackHandler(context -> "fallback after " + context.attempts())
                .build();

        CompletableFuture<String> result = pipeline.executeAsync(
                () -> CompletableFuture.failedFuture(new IOException("down")));

        assertThat(result.get(5, TimeUnit.SECONDS)).isEqualTo("fallback after 3");
    }

    @Test
    void aHedgeCanMoveInsideTheBreaker() throws Exception {
        Pipeline<String> pipeline = Pipeline.builder(registry, "hedged", String.class)
                .hedge(h -> h.delay(Duration.ofHours(1))).circuitBreaker().order(CIRCUIT_BREAKER, HEDGE)
                .fallbackHandler(context -> "fallback after " + context.attempts())
                .build();

        assertThat(pipeline.executeAsync(() -> CompletableFuture.completedFuture("ok")).get(5, TimeUnit.SECONDS))
                .isEqualTo("ok");
        assertThat(pipeline.executeAsync(() -> CompletableFuture.failedFuture(new IOException("down")))
                .get(5, TimeUnit.SECONDS)).isEqualTo("fallback after 1");
        assertThatIllegalStateException().isThrownBy(() -> pipeline.execute(() -> "sync"))
                .withMessageStartingWith("[R4C-RT-018]");
    }

    @Test
    void aLayerListedTwiceFailsTheBuild() {
        Pipeline.Builder<String> builder = Pipeline.builder(registry, "twice", String.class).retry().timeout()
                .order(TIMEOUT, RETRY, TIMEOUT);

        assertThatIllegalStateException().isThrownBy(builder::build)
                .withMessage("[R4C-RT-022] Pipeline 'twice' lists TIMEOUT twice in its order: [TIMEOUT, RETRY, TIMEOUT]."
                        + " List each layer once, outermost first.");
    }

    @Test
    void theOrderIsSetOnceAndCopied() {
        Pipeline.Layer[] layers = {TIMEOUT, RETRY};
        Pipeline.Builder<String> builder = Pipeline.builder(registry, "copied", String.class).retry().timeout()
                .order(layers);
        layers[1] = TIMEOUT;

        assertThat(builder.build()).isNotNull();
        assertThatIllegalStateException().isThrownBy(() -> builder.order(RETRY))
                .withMessageStartingWith("[R4C-RT-012] The order of pipeline 'copied' is set twice.");
        assertThatThrownBy(() -> Pipeline.builder(registry, "nulls").order(RETRY, null))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void aFluxCannotUseAChangedOrder() {
        Pipeline<String> changed = Pipeline.builder(registry, "streamed", String.class)
                .retry().circuitBreaker().order(CIRCUIT_BREAKER, RETRY).build();
        Pipeline<String> unchanged = Pipeline.builder(registry, "streamed-default", String.class)
                .retry().circuitBreaker().order(RETRY, CIRCUIT_BREAKER).build();

        assertThatIllegalStateException().isThrownBy(() -> changed.executeStreamAsync(new Ended()))
                .withMessageStartingWith("[R4C-RT-020] Pipeline 'streamed' changes the order of its policies");
        assertThat(unchanged.executeStreamAsync(new Ended())).isCompleted();
    }

    /** A stream that ends at once. */
    @Test
    void aChangedOrderRunsInsideTheTotal() throws Exception {
        List<@Nullable Deadline> seen = new ArrayList<>();
        Pipeline<String> pipeline = Pipeline.builder(registry, "ordered-total", String.class)
                .retry().circuitBreaker().timeout(t -> t.timeout(Duration.ofSeconds(5)).total(Duration.ofSeconds(10)))
                .order(CIRCUIT_BREAKER, RETRY).build();
        AtomicInteger calls = new AtomicInteger();
        PipelineCall<String, IOException> call = failing(calls, 100);

        assertThatThrownBy(() -> pipeline.execute(() -> {
            seen.add(Deadline.current());
            return call.call();
        })).isInstanceOf(IOException.class);
        assertThat(calls).as("three attempts").hasValue(3);
        assertThat(seen).as("each attempt inside the total").doesNotContainNull();
        assertThat(registry.circuitBreaker("ordered-total").state()).as("the breaker outside the retry: one outcome")
                .isEqualTo(CircuitBreakerState.CLOSED);
        assertThat(Deadline.current()).as("closed after the call").isNull();

        seen.clear();
        assertThat(pipeline.executeAsync(() -> {
            seen.add(Deadline.current());
            return CompletableFuture.completedFuture("ok");
        }).get(5, TimeUnit.SECONDS)).isEqualTo("ok");
        assertThat(seen).hasSize(1).doesNotContainNull();
    }

    private static final class Ended implements StreamCall<String> {
        @Override
        public CompletionStage<Void> attempt(AttemptLayers layers) {
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public CompletionStage<Void> recover(@Nullable String value) {
            return CompletableFuture.completedFuture(null);
        }
    }
}
