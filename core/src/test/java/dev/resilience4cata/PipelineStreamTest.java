package dev.resilience4cata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.resilience4cata.generated.AttemptLayers;
import dev.resilience4cata.generated.ElementListener;
import dev.resilience4cata.generated.StreamAttempt;
import dev.resilience4cata.generated.StreamCall;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * {@link Pipeline#executeStreamAsync}, which the reactor module's {@code Flux} operator uses: what a pipeline that a
 * stream cannot use says, and each policy's layer around the attempts of a stream that fails before its first element
 * or ends without one.
 */
class PipelineStreamTest {

    private final ManualTestTicker ticker = new ManualTestTicker();
    private final ResilienceRegistry registry = ResilienceRegistry.builder().ticker(ticker)
            .retryDefaults(r -> r.maxAttempts(3).delay(Duration.ZERO).jitter(RetryConfig.Jitter.NONE))
            .build();

    /** A stream whose first {@code failures} attempts fail before any element, and whose later ones end at once. */
    private static final class Stream implements StreamCall<String> {
        final int failures;
        final List<Integer> heldByBulkhead = new ArrayList<>();
        final List<Integer> heldByAdaptiveLimit = new ArrayList<>();
        @Nullable CompletableFuture<Void> never;
        final List<@Nullable String> recovered = new ArrayList<>();
        final ResilienceRegistry registry;
        final String id;
        int attempts;

        Stream(ResilienceRegistry registry, String id, int failures) {
            this.registry = registry;
            this.id = id;
            this.failures = failures;
        }

        @Override
        public CompletionStage<Void> attempt(AttemptLayers layers) {
            try {
                return layers.start(new Attempt());
            } catch (Throwable failure) {
                return CompletableFuture.failedFuture(failure);
            }
        }

        @Override
        public CompletionStage<Void> recover(@Nullable String value) {
            recovered.add(value);
            return CompletableFuture.completedFuture(null);
        }

        private final class Attempt implements StreamAttempt {
            @Override
            public void listen(ElementListener listener, boolean everyElement) {
                // no element is ever emitted
            }

            @Override
            public CompletionStage<Void> subscribe() {
                try {
                    heldByBulkhead.add(registry.bulkhead(id).concurrentCalls());
                } catch (IllegalArgumentException noBulkhead) {
                    // a pipeline without one
                }
                try {
                    heldByAdaptiveLimit.add(registry.adaptiveLimit(id).concurrentCalls());
                } catch (IllegalArgumentException noAdaptiveLimit) {
                    // a pipeline without one
                }
                if (failures < 0) {
                    never = new CompletableFuture<>();
                    return never;
                }
                return ++attempts <= failures ? CompletableFuture.failedFuture(new IOException("down " + attempts))
                        : CompletableFuture.completedFuture(null);
            }
        }
    }

    private Pipeline.Builder<String> everyPolicy(String id) {
        return Pipeline.builder(registry, id, String.class)
                .retry().circuitBreaker().rateLimiter(rl -> rl.permits(100).period(Duration.ofHours(1)))
                .adaptiveLimit().timeout(t -> t.timeout(Duration.ofSeconds(5))).bulkhead();
    }

    @Test
    void aHedgeOrAClassifierOfEitherPolicyIsRefusedWithItsOwnAdvice() {
        Pipeline<String> hedged = Pipeline.builder(registry, "hedged", String.class).hedge().build();
        Pipeline<String> retryClassified = Pipeline.builder(registry, "retry-classified", String.class).retry()
                .retryClassifier((result, failure) -> Classifier.Outcome.SUCCESS).build();
        Pipeline<String> breakerClassified = Pipeline.builder(registry, "breaker-classified", String.class)
                .circuitBreaker().circuitBreakerClassifier((result, failure) -> Classifier.Outcome.SUCCESS).build();
        Stream stream = new Stream(registry, "none", 0);

        assertThatIllegalStateException().isThrownBy(() -> hedged.executeStreamAsync(stream))
                .withMessageStartingWith("[R4C-RT-020] Pipeline 'hedged' has a hedge, which a Flux cannot use")
                .withMessageContaining("Remove .hedge(...), or use");
        assertThatIllegalStateException().isThrownBy(() -> retryClassified.executeStreamAsync(stream))
                .withMessageStartingWith("[R4C-RT-020] Pipeline 'retry-classified' has a classifier, which")
                .withMessageContaining("Remove the classifier, or use");
        assertThatIllegalStateException().isThrownBy(() -> breakerClassified.executeStreamAsync(stream))
                .withMessageStartingWith("[R4C-RT-020] Pipeline 'breaker-classified' has a classifier, which");
        assertThat(stream.attempts).isZero();
    }

    @Test
    void everyPolicyWrapsEachAttemptAndTheRetryRetriesAFailureBeforeTheFirstElement() {
        Pipeline<String> pipeline = everyPolicy("every").build();
        Stream stream = new Stream(registry, "every", 2);

        assertThat(ticker.settle(pipeline.executeStreamAsync(stream))).isCompleted();

        assertThat(stream.attempts).isEqualTo(3);
        assertThat(stream.heldByBulkhead).as("each attempt inside the bulkhead").containsExactly(1, 1, 1);
        assertThat(stream.heldByAdaptiveLimit).as("and inside the adaptive limit").containsExactly(1, 1, 1);
        assertThat(registry.bulkhead("every").concurrentCalls()).isZero();
        assertThat(registry.adaptiveLimit("every").concurrentCalls()).isZero();
        assertThat(registry.rateLimiter("every").availablePermits()).as("one permit per attempt").isEqualTo(97);
        assertThat(registry.circuitBreaker("every").snapshot().failedCalls()).as("each failed attempt").isEqualTo(2);
        assertThat(stream.recovered).isEmpty();
    }

    @Test
    void theFallbacksValueBecomesTheStreamWhenTheRetriesGiveUp() {
        Pipeline<String> pipeline = everyPolicy("every-fallback").fallback(failure -> "fallback " + failure.getMessage())
                .build();
        Stream stream = new Stream(registry, "every-fallback", 100);

        assertThat(ticker.settle(pipeline.executeStreamAsync(stream))).isCompleted();

        assertThat(stream.attempts).isEqualTo(3);
        assertThat(stream.recovered).containsExactly("fallback down 3");
    }

    @Test
    void aFallbackWithoutARetryRecoversTheOnlyAttempt() {
        Pipeline<String> pipeline = Pipeline.builder(registry, "fallback-only", String.class)
                .fallback(failure -> "fallback").build();
        Stream stream = new Stream(registry, "fallback-only", 1);

        assertThat(pipeline.executeStreamAsync(stream)).isCompleted();

        assertThat(stream.attempts).isOne();
        assertThat(stream.recovered).containsExactly("fallback");
    }

    @Test
    void withoutARetryOrAFallbackTheAttemptsFailureEndsTheStream() {
        Pipeline<String> pipeline = Pipeline.builder(registry, "bare", String.class)
                .bulkhead().build();
        Stream failing = new Stream(registry, "bare", 1);
        Stream ending = new Stream(registry, "bare", 0);

        assertThatThrownBy(ticker.settle(pipeline.executeStreamAsync(failing))::join).cause().hasMessage("down 1");
        assertThat(pipeline.executeStreamAsync(ending)).isCompleted();
        assertThat(failing.heldByBulkhead).containsExactly(1);
        assertThat(registry.bulkhead("bare").concurrentCalls()).isZero();
    }

    @Test
    void theTimeoutEndsAnAttemptWithoutAnElement() {
        Pipeline<String> pipeline = Pipeline.builder(registry, "timed", String.class)
                .timeout(t -> t.timeout(Duration.ofSeconds(5))).build();
        Stream silent = new Stream(registry, "timed", -1);

        CompletableFuture<Void> result = pipeline.executeStreamAsync(silent);
        ticker.advance(Duration.ofSeconds(5));

        assertThatThrownBy(ticker.settle(result)::join).cause().isInstanceOf(CallTimeoutException.class);
        assertThat(silent.never).isCancelled();
    }
}
