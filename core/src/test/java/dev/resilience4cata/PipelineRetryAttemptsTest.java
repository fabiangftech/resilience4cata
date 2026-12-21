package dev.resilience4cata;

import static dev.resilience4cata.Pipeline.Layer.BULKHEAD;
import static dev.resilience4cata.Pipeline.Layer.CIRCUIT_BREAKER;
import static dev.resilience4cata.Pipeline.Layer.RETRY;
import static dev.resilience4cata.Pipeline.Layer.TIMEOUT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * The attempts a pipeline's synchronous retry counts and hands to the fallback, in the default order (where the retry
 * runs the fallback when it gives up) and in a changed order that keeps the retry outermost (the same, through the
 * ordered layers): a classifier that throws, one that rejects every failure, an interrupted pause, a success after
 * retries. Every clock is the registry's manual ticker, so a pause moves it instead of waiting.
 */
class PipelineRetryAttemptsTest {

    private final ManualTestTicker ticker = new ManualTestTicker();
    private final ResilienceRegistry registry = ResilienceRegistry.builder().ticker(ticker)
            .retryDefaults(r -> r.maxAttempts(3).delay(Duration.ZERO).jitter(RetryConfig.Jitter.NONE))
            .build();
    private final List<FallbackContext> contexts = new ArrayList<>();

    @AfterEach
    void noInterruptLeftBehind() {
        assertThat(Thread.interrupted()).isFalse();
    }

    /** The default order: retry, circuit breaker, bulkhead. */
    private Pipeline<String> standard(String id, UnaryOperator<Pipeline.Builder<String>> more) {
        return more.apply(Pipeline.builder(registry, id, String.class).retry().circuitBreaker().bulkhead()
                .fallbackHandler(this::fallback)).build();
    }

    /** Retry, bulkhead, circuit breaker: a changed order with the retry still outermost. */
    private Pipeline<String> moved(String id, UnaryOperator<Pipeline.Builder<String>> more) {
        return more.apply(Pipeline.builder(registry, id, String.class).retry().circuitBreaker().bulkhead()
                .order(BULKHEAD, CIRCUIT_BREAKER).fallbackHandler(this::fallback)).build();
    }

    private String fallback(FallbackContext context) {
        contexts.add(context);
        return "fallback";
    }

    private static PipelineCall<String, IOException> alwaysFailing(AtomicInteger calls) {
        return () -> {
            throw new IOException("down " + calls.incrementAndGet());
        };
    }

    @Test
    void aRetryClassifierThatThrowsOnAFailureEndsTheRetriesAfterOneAttempt() throws IOException {
        IllegalArgumentException broken = new IllegalArgumentException("classifier");
        UnaryOperator<Pipeline.Builder<String>> throwing = builder -> builder.retryClassifier((result, failure) -> {
            throw broken;
        });
        AtomicInteger calls = new AtomicInteger();

        assertThat(standard("standard-throws", throwing).execute(alwaysFailing(calls))).isEqualTo("fallback");
        assertThat(moved("moved-throws", throwing).execute(alwaysFailing(calls))).isEqualTo("fallback");

        assertThat(calls).hasValue(2);
        assertThat(contexts).hasSize(2).allSatisfy(context -> {
            assertThat(context.failure()).isSameAs(broken);
            assertThat(context.attempts()).isOne();
        });
    }

    @Test
    void aBreakerClassifierThatThrowsInsideTheRetryEndsTheRetriesAfterOneAttempt() throws IOException {
        IllegalArgumentException broken = new IllegalArgumentException("classifier");
        UnaryOperator<Pipeline.Builder<String>> throwing = builder -> builder.circuitBreakerClassifier(
                (result, failure) -> {
                    throw broken;
                });
        UnaryOperator<Pipeline.Builder<String>> throwingWithRetryClassifier = builder -> throwing.apply(builder)
                .retryClassifier((result, failure) -> Classifier.Outcome.FAILURE);
        AtomicInteger calls = new AtomicInteger();

        assertThat(standard("standard-breaker-throws", throwing).execute(alwaysFailing(calls))).isEqualTo("fallback");
        assertThat(standard("standard-breaker-throws-classified", throwingWithRetryClassifier)
                .execute(alwaysFailing(calls))).isEqualTo("fallback");
        assertThat(moved("moved-breaker-throws", throwing).execute(alwaysFailing(calls))).isEqualTo("fallback");

        assertThat(calls).as("not retried").hasValue(3);
        assertThat(contexts).hasSize(3).allSatisfy(context -> {
            assertThat(context.failure()).as("unwrapped").isSameAs(broken);
            assertThat(context.attempts()).isOne();
        });
    }

    @Test
    void aRetryClassifierThatRejectsEveryFailureRetriesUntilMaxAttempts() throws IOException {
        UnaryOperator<Pipeline.Builder<String>> rejecting = builder -> builder.retryClassifier(
                (result, failure) -> failure != null ? Classifier.Outcome.FAILURE : Classifier.Outcome.SUCCESS);
        AtomicInteger standardCalls = new AtomicInteger();
        AtomicInteger movedCalls = new AtomicInteger();

        assertThat(standard("standard-rejects", rejecting).execute(alwaysFailing(standardCalls))).isEqualTo("fallback");
        assertThat(moved("moved-rejects", rejecting).execute(alwaysFailing(movedCalls))).isEqualTo("fallback");

        assertThat(standardCalls).hasValue(3);
        assertThat(movedCalls).hasValue(3);
        assertThat(contexts).hasSize(2).allSatisfy(context -> {
            assertThat(context.failure()).hasMessage("down 3");
            assertThat(context.attempts()).isEqualTo(3);
        });
    }

    @Test
    void aSuccessAfterRetriesIsCountedAndRecordedByTheBreakerInside() throws IOException {
        Pipeline<String> plain = Pipeline.builder(registry, "counted", String.class)
                .retry(r -> r.recordCalls(true)).circuitBreaker().build();
        Pipeline<String> classified = Pipeline.builder(registry, "counted-classified", String.class)
                .retry(r -> r.recordCalls(true)).circuitBreaker()
                .retryClassifier((result, failure) -> failure != null ? Classifier.Outcome.FAILURE
                        : Classifier.Outcome.SUCCESS)
                .build();

        for (Pipeline<String> pipeline : List.of(plain, classified)) {
            AtomicInteger calls = new AtomicInteger();
            assertThat(pipeline.execute(() -> {
                if (calls.incrementAndGet() < 3) {
                    throw new IOException("down");
                }
                return "ok";
            })).isEqualTo("ok");
            assertThat(registry.retry(pipeline.id()).callStats().count("success_with_retry")).isOne();
            CircuitBreakerSnapshot breaker = registry.circuitBreaker(pipeline.id()).snapshot();
            assertThat(breaker.bufferedCalls()).as("every attempt").isEqualTo(3);
            assertThat(breaker.failedCalls()).isEqualTo(2);
        }
    }

    @Test
    void aPauseInterruptedWhileItWaitsEndsTheRetriesWithTheLastFailureOrResult() throws IOException {
        Pipeline<String> standardClassified = Pipeline.builder(registry, "interrupted-standard", String.class)
                .retry(r -> r.delay(Duration.ofSeconds(1)))
                .retryClassifier((result, failure) -> Classifier.Outcome.FAILURE).build();
        Pipeline<String> movedClassified = Pipeline.builder(registry, "interrupted-moved", String.class)
                .retry(r -> r.delay(Duration.ofSeconds(1))).timeout().order(TIMEOUT, RETRY)
                .retryClassifier((result, failure) -> Classifier.Outcome.FAILURE).build();
        AtomicInteger calls = new AtomicInteger();

        ticker.interruptNextSleep();
        assertThatThrownBy(() -> standardClassified.execute(alwaysFailing(calls))).hasMessage("down 1");
        assertThat(Thread.interrupted()).as("the interrupt kept for the caller").isTrue();

        ticker.interruptNextSleep();
        assertThatThrownBy(() -> movedClassified.execute(alwaysFailing(calls))).hasMessage("down 2");
        assertThat(Thread.interrupted()).isTrue();

        ticker.interruptNextSleep();
        assertThat(movedClassified.execute(() -> "busy " + calls.incrementAndGet()))
                .as("the last rejected result").isEqualTo("busy 3");
        assertThat(Thread.interrupted()).isTrue();
        assertThat(calls).as("no attempt after an interrupted pause").hasValue(3);
    }

    @Test
    void aFallbackRunsOnceWhereverItIsAndOnlyForWhatItHandles() {
        AtomicInteger fallbacks = new AtomicInteger();
        IllegalStateException fromFallback = new IllegalStateException("from the fallback");
        Pipeline<String> movedFused = Pipeline.builder(registry, "fallback-once", String.class)
                .retry().circuitBreaker().bulkhead().order(BULKHEAD, CIRCUIT_BREAKER)
                .fallbackHandler(context -> {
                    fallbacks.incrementAndGet();
                    throw fromFallback;
                })
                .build();
        Pipeline<String> movedUnfused = Pipeline.builder(registry, "fallback-skips", String.class)
                .retry().circuitBreaker().order(CIRCUIT_BREAKER, RETRY)
                .fallbackHandler(context -> {
                    fallbacks.incrementAndGet();
                    return "fallback";
                })
                .fallbackSkipOn(List.of(IOException.class))
                .build();
        AtomicInteger calls = new AtomicInteger();

        assertThatThrownBy(() -> movedFused.execute(alwaysFailing(calls))).isSameAs(fromFallback);
        assertThat(fallbacks).as("the fallback the retry ran is not run again around it").hasValue(1);
        assertThatThrownBy(() -> movedUnfused.execute(alwaysFailing(calls))).hasMessage("down 6");
        assertThat(fallbacks).as("a failure the fallback skips").hasValue(1);
    }

    @Test
    void anAsyncBreakerClassifierThatThrowsInsideTheRetryInTheDefaultOrderEndsTheRetries() {
        IllegalArgumentException broken = new IllegalArgumentException("classifier");
        Pipeline<String> pipeline = Pipeline.builder(registry, "async-standard-breaker-throws", String.class)
                .retry().circuitBreaker()
                .circuitBreakerClassifier((result, failure) -> {
                    throw broken;
                })
                .build();
        AtomicInteger calls = new AtomicInteger();

        assertThatThrownBy(ticker.settle(pipeline.executeAsync(() -> CompletableFuture.failedFuture(
                new IOException("down " + calls.incrementAndGet()))))::join).cause().isSameAs(broken);
        assertThat(calls).hasValue(1);
    }
}
