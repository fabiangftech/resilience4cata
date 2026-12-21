package dev.resilience4cata;

import static dev.resilience4cata.Pipeline.Layer.ADAPTIVE_LIMIT;
import static dev.resilience4cata.Pipeline.Layer.BULKHEAD;
import static dev.resilience4cata.Pipeline.Layer.CIRCUIT_BREAKER;
import static dev.resilience4cata.Pipeline.Layer.RATE_LIMITER;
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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * Each layer of a pipeline whose {@link Pipeline.Builder#order} changed the default nesting, synchronously and
 * asynchronously: what it records on success, failure, rejection and timeout, and where the fallback runs. Every
 * clock is the registry's manual ticker, so a timeout fires when the test moves it, on the test's thread.
 */
class PipelineOrderLayersTest {

    private static final Duration FIVE_SECONDS = Duration.ofSeconds(5);

    private final ManualTestTicker ticker = new ManualTestTicker();
    private final ResilienceRegistry registry = ResilienceRegistry.builder().ticker(ticker)
            .retryDefaults(r -> r.maxAttempts(3).delay(Duration.ZERO).jitter(RetryConfig.Jitter.NONE))
            .circuitBreakerDefaults(cb -> cb.windowSize(10).minimumCalls(10).waitInOpen(Duration.ofHours(1)))
            .build();

    @AfterEach
    void noInterruptLeftBehind() {
        assertThat(Thread.interrupted()).isFalse();
    }

    /** Fails with an {@link IOException} the first {@code failures} times, then returns {@code "ok"}. */
    private static PipelineCall<String, IOException> failing(AtomicInteger calls, int failures) {
        return () -> {
            if (calls.incrementAndGet() <= failures) {
                throw new IOException("down " + calls.get());
            }
            return "ok";
        };
    }

    private CircuitBreakerSnapshot breaker(String id) {
        return registry.circuitBreaker(id).snapshot();
    }

    /** Every layer but the hedge, innermost first: the reverse of the default order. */
    private Pipeline<String> reversed(String id) {
        return Pipeline.builder(registry, id, String.class)
                .retry().circuitBreaker().rateLimiter(rl -> rl.permits(100).period(Duration.ofHours(1)))
                .adaptiveLimit().timeout(t -> t.timeout(FIVE_SECONDS).recordCalls(true)).bulkhead()
                .order(BULKHEAD, TIMEOUT, ADAPTIVE_LIMIT, RATE_LIMITER, CIRCUIT_BREAKER, RETRY)
                .build();
    }

    // ---- execute

    @Test
    void everyLayerReversedHoldsItsPermitAroundTheRetryAndReleasesIt() throws IOException {
        Pipeline<String> pipeline = reversed("reversed");
        AtomicInteger calls = new AtomicInteger();
        List<Integer> held = new ArrayList<>();

        assertThat(pipeline.execute(() -> {
            held.add(registry.bulkhead("reversed").concurrentCalls());
            held.add(registry.adaptiveLimit("reversed").concurrentCalls());
            return failing(calls, 2).call();
        })).isEqualTo("ok");

        assertThat(calls).hasValue(3);
        assertThat(held).as("the bulkhead and the adaptive limit held once around every attempt")
                .containsOnly(1).hasSize(6);
        assertThat(registry.bulkhead("reversed").concurrentCalls()).isZero();
        assertThat(registry.adaptiveLimit("reversed").concurrentCalls()).isZero();
        assertThat(registry.rateLimiter("reversed").availablePermits()).as("one permit for the call").isEqualTo(99);
        assertThat(breaker("reversed").bufferedCalls()).as("one outcome for the call").isOne();
        assertThat(breaker("reversed").failedCalls()).isZero();
        assertThat(registry.timeout("reversed").callStats().count("success")).isOne();
    }

    @Test
    void everyLayerReversedRecordsOneFailureForTheCallAndReleasesItsPermits() {
        Pipeline<String> pipeline = reversed("reversed-failure");
        AtomicInteger calls = new AtomicInteger();

        assertThatThrownBy(() -> pipeline.execute(failing(calls, 100))).hasMessage("down 3");

        assertThat(registry.bulkhead("reversed-failure").concurrentCalls()).isZero();
        assertThat(registry.adaptiveLimit("reversed-failure").concurrentCalls()).isZero();
        assertThat(breaker("reversed-failure").failedCalls()).isOne();
        assertThat(registry.timeout("reversed-failure").callStats().count("failure")).isOne();
    }

    @Test
    void aTimeoutOutsideTheRetryEndsTheCallOnceItReturns() {
        Pipeline<String> pipeline = reversed("reversed-timeout");
        AtomicInteger calls = new AtomicInteger();

        assertThatThrownBy(() -> pipeline.execute(() -> {
            calls.incrementAndGet();
            ticker.advance(FIVE_SECONDS);
            return "late";
        })).isInstanceOfSatisfying(CallTimeoutException.class,
                timedOut -> assertThat(timedOut.cutByDeadline()).isFalse());

        assertThat(calls).as("the attempt returned normally, so the retry inside the timeout did not retry it")
                .hasValue(1);
        assertThat(registry.timeout("reversed-timeout").callStats().count("timeout")).isOne();
        assertThat(registry.bulkhead("reversed-timeout").concurrentCalls()).isZero();
    }

    @Test
    void aBulkheadOutsideTheRetryRejectsANestedCallAndFreesItsSlot() throws IOException {
        Pipeline<String> pipeline = Pipeline.builder(registry, "bulkhead-outside", String.class)
                .retry().bulkhead(b -> b.maxConcurrent(1)).order(BULKHEAD, RETRY).build();
        AtomicInteger calls = new AtomicInteger();

        assertThatThrownBy(() -> pipeline.execute(() -> pipeline.execute(failing(calls, 0))))
                .isInstanceOf(BulkheadFullException.class);
        assertThat(calls).as("the nested call rejected before it ran").hasValue(0);
        assertThat(registry.bulkhead("bulkhead-outside").concurrentCalls()).isZero();
        assertThat(pipeline.execute(failing(calls, 0))).isEqualTo("ok");
    }

    @Test
    void aBreakerMovedInwardsRecordsSuccessesFailuresAndRejects() throws IOException {
        Pipeline<String> pipeline = Pipeline.builder(registry, "breaker-inwards", String.class)
                .circuitBreaker().timeout(t -> t.timeout(FIVE_SECONDS)).order(TIMEOUT, CIRCUIT_BREAKER).build();

        assertThat(pipeline.execute(() -> "ok")).isEqualTo("ok");
        assertThatThrownBy(() -> pipeline.execute(failing(new AtomicInteger(), 1))).hasMessage("down 1");
        assertThat(breaker("breaker-inwards").bufferedCalls()).isEqualTo(2);
        assertThat(breaker("breaker-inwards").failedCalls()).isOne();

        registry.circuitBreaker("breaker-inwards").forceOpen();
        AtomicInteger calls = new AtomicInteger();
        assertThatThrownBy(() -> pipeline.execute(failing(calls, 0))).isInstanceOf(CallNotPermittedException.class);
        assertThat(calls).hasValue(0);
    }

    @Test
    void aClassifiedBreakerMovedInwardsRecordsTheVerdicts() throws IOException {
        Pipeline<String> pipeline = Pipeline.builder(registry, "classified-inwards", String.class)
                .circuitBreaker().timeout(t -> t.timeout(FIVE_SECONDS)).order(TIMEOUT, CIRCUIT_BREAKER)
                .circuitBreakerClassifier((result, failure) -> {
                    if (failure instanceof IllegalStateException) {
                        return Classifier.Outcome.IGNORE;
                    }
                    return failure != null || "busy".equals(result) ? Classifier.Outcome.FAILURE
                            : Classifier.Outcome.SUCCESS;
                })
                .build();

        assertThat(pipeline.execute(() -> "ok")).isEqualTo("ok");
        assertThat(pipeline.execute(() -> "busy")).as("a rejected result is still returned").isEqualTo("busy");
        assertThatThrownBy(() -> pipeline.execute(failing(new AtomicInteger(), 1))).hasMessage("down 1");
        assertThatThrownBy(() -> pipeline.execute(() -> {
            throw new IllegalStateException("ignored");
        })).hasMessage("ignored");

        assertThat(breaker("classified-inwards").bufferedCalls()).as("the ignored failure not counted").isEqualTo(3);
        assertThat(breaker("classified-inwards").failedCalls()).isEqualTo(2);
    }

    @Test
    void aThrowingBreakerClassifierWithoutARetryOutsideIsThrownAsIsAndRecordedAsAFailure() {
        IllegalArgumentException broken = new IllegalArgumentException("classifier");
        Pipeline<String> pipeline = Pipeline.builder(registry, "breaker-classifier-throws", String.class)
                .circuitBreaker().timeout(t -> t.timeout(FIVE_SECONDS)).order(TIMEOUT, CIRCUIT_BREAKER)
                .circuitBreakerClassifier((result, failure) -> {
                    throw broken;
                })
                .build();

        assertThatThrownBy(() -> pipeline.execute(() -> "ok")).isSameAs(broken);
        assertThatThrownBy(() -> pipeline.execute(failing(new AtomicInteger(), 1))).isSameAs(broken);
        assertThat(breaker("breaker-classifier-throws").failedCalls()).isEqualTo(2);
    }

    @Test
    void aThrowingBreakerClassifierInsideAMovedRetryEndsTheRetriesAtOnce() throws IOException {
        IllegalArgumentException broken = new IllegalArgumentException("classifier");
        List<FallbackContext> contexts = new ArrayList<>();
        Pipeline<String> pipeline = Pipeline.builder(registry, "breaker-classifier-in-retry", String.class)
                .retry(r -> r.recordCalls(true)).circuitBreaker().timeout(t -> t.timeout(FIVE_SECONDS))
                .order(TIMEOUT, RETRY) // TIMEOUT, RETRY, CIRCUIT_BREAKER: the breaker inside the retry
                .circuitBreakerClassifier((result, failure) -> {
                    throw broken;
                })
                .fallbackHandler(context -> {
                    contexts.add(context);
                    return "fallback";
                })
                .build();
        AtomicInteger calls = new AtomicInteger();

        assertThat(pipeline.execute(failing(calls, 0))).isEqualTo("fallback");

        assertThat(calls).as("not retried").hasValue(1);
        assertThat(contexts).singleElement().satisfies(context -> {
            assertThat(context.failure()).as("unwrapped").isSameAs(broken);
            assertThat(context.attempts()).as("the fallback around every layer").isOne();
        });
        assertThat(registry.retry("breaker-classifier-in-retry").callStats().count("failure_without_retry")).isOne();
    }

    @Test
    void aMovedRetryWithAClassifierRetriesOnlyWhatItRejects() throws IOException {
        Pipeline<String> pipeline = Pipeline.builder(registry, "classified-retry", String.class)
                .retry(r -> r.recordCalls(true)).timeout(t -> t.timeout(FIVE_SECONDS)).order(TIMEOUT, RETRY)
                .retryClassifier((result, failure) -> failure instanceof IllegalStateException
                        || "busy".equals(result) ? Classifier.Outcome.FAILURE : Classifier.Outcome.SUCCESS)
                .build();
        AtomicInteger calls = new AtomicInteger();

        assertThatThrownBy(() -> pipeline.execute(failing(calls, 100))).hasMessage("down 1");
        assertThat(calls).as("an IOException the classifier accepts is not retried").hasValue(1);

        calls.set(0);
        assertThat(pipeline.execute(() -> {
            if (calls.incrementAndGet() < 3) {
                throw new IllegalStateException("retried");
            }
            return "ok";
        })).isEqualTo("ok");
        assertThat(calls).hasValue(3);
        assertThat(registry.retry("classified-retry").callStats().count("success_with_retry")).isOne();

        calls.set(0);
        assertThat(pipeline.execute(() -> {
            calls.incrementAndGet();
            return "busy";
        })).as("the last rejected result, with onExhaustedResult(RETURN)").isEqualTo("busy");
        assertThat(calls).hasValue(3);
    }

    @Test
    void aThrowingRetryClassifierEndsAMovedRetryWithItsException() {
        IllegalArgumentException onFailure = new IllegalArgumentException("on failure");
        IllegalArgumentException onResult = new IllegalArgumentException("on result");
        Pipeline<String> pipeline = Pipeline.builder(registry, "retry-classifier-throws", String.class)
                .retry(r -> r.recordCalls(true)).timeout(t -> t.timeout(FIVE_SECONDS)).order(TIMEOUT, RETRY)
                .retryClassifier((result, failure) -> {
                    throw failure != null ? onFailure : onResult;
                })
                .build();
        AtomicInteger calls = new AtomicInteger();

        assertThatThrownBy(() -> pipeline.execute(failing(calls, 1))).isSameAs(onFailure);
        assertThatThrownBy(() -> pipeline.execute(() -> "ok")).isSameAs(onResult);
        assertThat(calls).hasValue(1);
        assertThat(registry.retry("retry-classifier-throws").callStats().count("failure_without_retry"))
                .isEqualTo(2);
    }

    @Test
    void aRetryStillOutermostRunsTheFallbackWithTheClassifiersExceptionOrTheRejectedResult() {
        IllegalArgumentException broken = new IllegalArgumentException("classifier");
        List<FallbackContext> contexts = new ArrayList<>();
        // RETRY, BULKHEAD, CIRCUIT_BREAKER: the order changed, the retry still outermost
        Pipeline<String> throwing = Pipeline.builder(registry, "fused-classifier-throws", String.class)
                .retry().circuitBreaker().bulkhead().order(BULKHEAD, CIRCUIT_BREAKER)
                .retryClassifier((result, failure) -> {
                    throw broken;
                })
                .fallbackHandler(context -> {
                    contexts.add(context);
                    return "fallback";
                })
                .build();
        Pipeline<String> rejecting = Pipeline.builder(registry, "fused-rejected", String.class)
                .retry().circuitBreaker().bulkhead().order(BULKHEAD, CIRCUIT_BREAKER)
                .retryClassifier((result, failure) -> Classifier.Outcome.FAILURE)
                .onExhaustedResult(Pipeline.ExhaustedResult.THROW)
                .fallbackHandler(context -> {
                    contexts.add(context);
                    return "fallback";
                })
                .build();

        assertThat(throwing.execute(() -> "ok")).isEqualTo("fallback");
        assertThat(rejecting.execute(() -> "busy")).isEqualTo("fallback");

        assertThat(contexts).hasSize(2);
        assertThat(contexts.get(0).failure()).isSameAs(broken);
        assertThat(contexts.get(0).attempts()).isOne();
        assertThat(contexts.get(1).failure()).isInstanceOf(ResultRejectedException.class);
        assertThat(contexts.get(1).attempts()).as("the retry's attempts").isEqualTo(3);
    }

    // ---- executeAsync

    @Test
    void everyLayerReversedAsynchronously() {
        Pipeline<String> pipeline = reversed("async-reversed");
        AtomicInteger calls = new AtomicInteger();
        List<Integer> held = new ArrayList<>();

        CompletableFuture<String> result = pipeline.executeAsync(() -> {
            held.add(registry.bulkhead("async-reversed").concurrentCalls());
            held.add(registry.adaptiveLimit("async-reversed").concurrentCalls());
            return calls.incrementAndGet() < 3 ? CompletableFuture.failedFuture(new IOException("down"))
                    : CompletableFuture.completedFuture("ok");
        });

        assertThat(ticker.settle(result).join()).isEqualTo("ok");
        assertThat(held).containsOnly(1).hasSize(6);
        assertThat(registry.bulkhead("async-reversed").concurrentCalls()).isZero();
        assertThat(registry.adaptiveLimit("async-reversed").concurrentCalls()).isZero();
        assertThat(registry.rateLimiter("async-reversed").availablePermits()).isEqualTo(99);
        assertThat(breaker("async-reversed").bufferedCalls()).isOne();
        assertThat(registry.timeout("async-reversed").callStats().count("success")).isOne();
    }

    @Test
    void anAsyncTimeoutOutsideTheRetryEndsEveryAttemptAndCancellingReachesTheCall() {
        Pipeline<String> pipeline = reversed("async-reversed-timeout");
        List<CompletableFuture<String>> stages = new ArrayList<>();

        CompletableFuture<String> timedOut = pipeline.executeAsync(() -> {
            CompletableFuture<String> stage = new CompletableFuture<>();
            stages.add(stage);
            return stage;
        });
        ticker.advance(FIVE_SECONDS);

        assertThatThrownBy(ticker.settle(timedOut)::join).cause().isInstanceOf(CallTimeoutException.class);
        assertThat(stages).singleElement().satisfies(stage -> assertThat(stage).isCancelled());

        CompletableFuture<String> cancelled = pipeline.executeAsync(() -> {
            CompletableFuture<String> stage = new CompletableFuture<>();
            stages.add(stage);
            return stage;
        });
        cancelled.cancel(true);
        assertThat(stages).hasSize(2).last().satisfies(stage -> assertThat(stage).isCancelled());
        assertThat(registry.bulkhead("async-reversed-timeout").concurrentCalls()).isZero();
    }

    @Test
    void anAsyncBreakerClassifierInsideAMovedRetryEndsTheRetriesAtOnce() {
        IllegalArgumentException broken = new IllegalArgumentException("classifier");
        Pipeline<String> inside = Pipeline.builder(registry, "async-breaker-in-retry", String.class)
                .retry().circuitBreaker().timeout(t -> t.timeout(FIVE_SECONDS)).order(TIMEOUT, RETRY)
                .circuitBreakerClassifier((result, failure) -> {
                    throw broken;
                })
                .build();
        AtomicInteger calls = new AtomicInteger();

        assertThatThrownBy(ticker.settle(inside.executeAsync(() -> {
            calls.incrementAndGet();
            return CompletableFuture.completedFuture("ok");
        }))::join).cause().isSameAs(broken);
        assertThat(calls).hasValue(1);
    }

    @Test
    void anAsyncBreakerClassifierOutsideAMovedRetryLetsTheRetryRetry() {
        IllegalArgumentException broken = new IllegalArgumentException("classifier");
        Pipeline<String> outside = Pipeline.builder(registry, "async-breaker-outside-retry", String.class)
                .retry().circuitBreaker().order(CIRCUIT_BREAKER, RETRY)
                .circuitBreakerClassifier((result, failure) -> {
                    throw broken;
                })
                .build();
        AtomicInteger calls = new AtomicInteger();

        assertThatThrownBy(ticker.settle(outside.executeAsync(() -> CompletableFuture.failedFuture(
                new IOException("down " + calls.incrementAndGet()))))::join).cause().isSameAs(broken);
        assertThat(calls).as("the retry inside the breaker retried before the classifier ran").hasValue(3);
    }

    @Test
    void anAsyncMovedRetryWithAClassifierRunsTheFallbackAroundEveryLayer() {
        List<FallbackContext> contexts = new ArrayList<>();
        Pipeline<String> pipeline = Pipeline.builder(registry, "async-classified-retry", String.class)
                .retry().timeout(t -> t.timeout(FIVE_SECONDS)).order(TIMEOUT, RETRY)
                .retryClassifier((result, failure) -> Classifier.Outcome.FAILURE)
                .onExhaustedResult(Pipeline.ExhaustedResult.THROW)
                .fallbackHandler(context -> {
                    contexts.add(context);
                    return "fallback";
                })
                .build();
        AtomicInteger calls = new AtomicInteger();

        assertThat(ticker.settle(pipeline.executeAsync(
                () -> CompletableFuture.completedFuture("busy " + calls.incrementAndGet()))).join()).isEqualTo("fallback");

        assertThat(calls).hasValue(3);
        assertThat(contexts).singleElement().satisfies(context -> {
            assertThat(context.failure()).isInstanceOf(ResultRejectedException.class);
            assertThat(context.attempts()).isOne();
        });
    }

    @Test
    void anAsyncMovedOrderWithoutAFallbackFailsWithTheLastFailure() {
        Pipeline<String> pipeline = Pipeline.builder(registry, "async-unfused-bare", String.class)
                .retry().circuitBreaker().order(CIRCUIT_BREAKER, RETRY).build();
        AtomicInteger calls = new AtomicInteger();

        assertThatThrownBy(ticker.settle(pipeline.executeAsync(() -> CompletableFuture.failedFuture(
                new IOException("down " + calls.incrementAndGet()))))::join).cause().hasMessage("down 3");
        assertThat(breaker("async-unfused-bare").failedCalls()).isOne();
    }

    @Test
    void anAsyncHedgeStillOutermostRunsTheFallback() {
        Pipeline<String> pipeline = Pipeline.builder(registry, "async-fused-hedge", String.class)
                .hedge(h -> h.delay(Duration.ofHours(1))).timeout(t -> t.timeout(FIVE_SECONDS)).bulkhead()
                .order(BULKHEAD, TIMEOUT)
                .fallbackHandler(context -> "fallback after " + context.attempts())
                .build();
        AtomicInteger calls = new AtomicInteger();

        assertThat(ticker.settle(pipeline.executeAsync(() -> CompletableFuture.failedFuture(
                new IOException("down " + calls.incrementAndGet())))).join())
                .as("the hedge's attempts, as when it runs the fallback in the default order").isEqualTo("fallback after 2");
        assertThat(calls).hasValue(2);
        assertThat(ticker.settle(pipeline.executeAsync(() -> CompletableFuture.completedFuture("ok"))).join())
                .isEqualTo("ok");
    }
}
