package dev.resilience4cata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicInteger;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * A pipeline's {@code timeout(t -> t.total(...))}: the deadline it opens around every other policy, inside the
 * fallback, for {@link Pipeline#execute} and {@link Pipeline#executeAsync}. Every clock is the registry's manual
 * ticker, so a timeout fires, and a retry stops at the total, when the test moves it and on the test's thread.
 */
class PipelineTotalTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(5);
    private static final Duration TOTAL = Duration.ofSeconds(10);

    private final ManualTestTicker ticker = new ManualTestTicker();
    private final ResilienceRegistry registry = ResilienceRegistry.builder().ticker(ticker)
            .retryDefaults(r -> r.maxAttempts(3).delay(Duration.ZERO).jitter(RetryConfig.Jitter.NONE))
            .build();

    @AfterEach
    void noDeadlineLeftBehind() {
        assertThat(Deadline.current()).as("every total closed after its call").isNull();
        assertThat(Thread.interrupted()).as("no interrupt left behind").isFalse();
    }

    private Pipeline.Builder<String> totalled(String id) {
        return Pipeline.builder(registry, id, String.class).timeout(t -> t.timeout(TIMEOUT).total(TOTAL));
    }

    /** What {@link Deadline#current()} has left, as text, or null without one. */
    private static @Nullable String remaining() {
        Deadline current = Deadline.current();
        return current == null ? null : current.remaining().toString();
    }

    // ---- execute

    @Test
    void aCallRunsInsideTheTotalWhichIsClosedAfterIt() throws IOException {
        Pipeline<String> pipeline = totalled("sync-success").build();
        List<@Nullable String> seen = new ArrayList<>();

        assertThat(pipeline.execute(() -> {
            seen.add(remaining());
            return "ok";
        })).isEqualTo("ok");

        assertThat(seen).containsExactly(TOTAL.toString());
    }

    @Test
    void theNearerOfTheTotalAndTheCallersDeadlineApplies() {
        Pipeline<String> pipeline = totalled("sync-nearer").build();
        Deadline near = Deadline.after(Duration.ofSeconds(2), ticker);
        Deadline far = Deadline.after(Duration.ofMinutes(1), ticker);

        assertThat(near.call(() -> pipeline.execute(PipelineTotalTest::remaining))).isEqualTo("PT2S");
        assertThat(far.call(() -> pipeline.execute(PipelineTotalTest::remaining))).isEqualTo(TOTAL.toString());
        assertThat(far.call(() -> {
            pipeline.execute(() -> "ok");
            return Deadline.current();
        })).as("the caller's deadline applies again after the call").isSameAs(far);
    }

    @Test
    void aFailureWithoutAFallbackLeavesTheTotalAndIsThrown() {
        Pipeline<String> pipeline = totalled("sync-failure").build();
        IOException down = new IOException("down");

        assertThatThrownBy(() -> pipeline.execute(() -> {
            throw down;
        })).isSameAs(down);
    }

    @Test
    void theFallbackRunsOutsideTheTotal() throws IOException {
        List<@Nullable String> inFallback = new ArrayList<>();
        List<FallbackContext> contexts = new ArrayList<>();
        Pipeline<String> pipeline = totalled("sync-fallback").retry()
                .fallbackHandler(context -> {
                    contexts.add(context);
                    inFallback.add(remaining());
                    return "fallback";
                })
                .build();
        AtomicInteger calls = new AtomicInteger();

        assertThat(pipeline.execute(() -> {
            throw new IOException("down " + calls.incrementAndGet());
        })).isEqualTo("fallback");

        assertThat(calls).as("the retry inside the total").hasValue(3);
        assertThat(inFallback).containsExactly((String) null);
        assertThat(contexts).singleElement().satisfies(context -> {
            assertThat(context.attempts()).as("the fallback is around the total, not fused with the retry").isOne();
            assertThat(context.failure()).hasMessage("down 3");
        });
    }

    @Test
    void aFailureTheFallbackSkipsIsThrown() {
        Pipeline<String> pipeline = totalled("sync-skipped").fallback(failure -> "fallback")
                .fallbackSkipOn(List.of(IOException.class)).build();
        IOException down = new IOException("down");

        assertThatThrownBy(() -> pipeline.execute(() -> {
            throw down;
        })).isSameAs(down);
        assertThat(pipeline.execute(() -> {
            throw new IllegalStateException("handled");
        })).isEqualTo("fallback");
    }

    @Test
    void aCallerWhoseDeadlineHasPassedGoesToTheFallbackWithoutCallingAnything() {
        List<FallbackContext> contexts = new ArrayList<>();
        Pipeline<String> pipeline = totalled("sync-passed").retry()
                .fallbackHandler(context -> {
                    contexts.add(context);
                    return "fallback";
                })
                .build();
        AtomicInteger calls = new AtomicInteger();
        Deadline passed = Deadline.after(Duration.ZERO, ticker);

        assertThat(passed.call(() -> pipeline.execute(() -> "called " + calls.incrementAndGet()))).isEqualTo("fallback");

        assertThat(calls).hasValue(0);
        assertThat(contexts).singleElement().satisfies(context -> {
            assertThat(context.failure()).isInstanceOf(DeadlineExceededException.class);
            assertThat(context.attempts()).isOne();
        });
    }

    @Test
    void aCallerWhoseDeadlineHasPassedGetsTheRejectionWithoutAFallbackOrWhenItIsSkipped() {
        Pipeline<String> bare = totalled("sync-passed-bare").build();
        Pipeline<String> skipping = totalled("sync-passed-skipping").fallback(failure -> "fallback")
                .fallbackSkipOn(List.of(DeadlineExceededException.class)).build();
        AtomicInteger calls = new AtomicInteger();
        Deadline passed = Deadline.after(Duration.ZERO, ticker);

        assertThatThrownBy(() -> passed.call(() -> bare.execute(() -> "called " + calls.incrementAndGet())))
                .isInstanceOf(DeadlineExceededException.class);
        assertThatThrownBy(() -> passed.call(() -> skipping.execute(() -> "called " + calls.incrementAndGet())))
                .isInstanceOf(DeadlineExceededException.class);
        assertThat(calls).hasValue(0);
    }

    @Test
    void theRetryStopsWhenItsNextDelayWouldEndPastTheTotal() {
        Pipeline<String> pipeline = totalled("sync-retry-stops")
                .retry(r -> r.maxAttempts(10).delay(Duration.ofSeconds(4)).backoff(RetryConfig.Backoff.FIXED)).build();
        AtomicInteger calls = new AtomicInteger();

        assertThatThrownBy(() -> pipeline.execute(() -> {
            throw new IOException("down " + calls.incrementAndGet());
        })).hasMessage("down 3");

        assertThat(calls).as("at 0 s, 4 s and 8 s: a fourth at 12 s would end past the total of 10 s").hasValue(3);
    }

    @Test
    void aSynchronousTimeoutIsCutToWhatTheTotalLeaves() {
        Pipeline<String> pipeline = Pipeline.builder(registry, "sync-cut", String.class)
                .timeout(t -> t.timeout(TIMEOUT).total(Duration.ofSeconds(2))).build();

        assertThatThrownBy(() -> pipeline.execute(() -> {
            ticker.advance(Duration.ofSeconds(2));
            return "late";
        })).isInstanceOfSatisfying(CallTimeoutException.class, timedOut -> {
            assertThat(timedOut.cutByDeadline()).isTrue();
            assertThat(timedOut.timeout()).isEqualTo(Duration.ofSeconds(2));
        });
    }

    @Test
    void aSynchronousTimeoutShorterThanTheTotalIsNotCut() {
        Pipeline<String> pipeline = totalled("sync-not-cut").build();

        assertThatThrownBy(() -> pipeline.execute(() -> {
            ticker.advance(TIMEOUT);
            return "late";
        })).isInstanceOfSatisfying(CallTimeoutException.class, timedOut -> {
            assertThat(timedOut.cutByDeadline()).isFalse();
            assertThat(timedOut.timeout()).isEqualTo(TIMEOUT);
        });
    }

    @Test
    void aZeroTotalOrADisabledTimeoutOpensNothing() throws IOException {
        Pipeline<String> zero = Pipeline.builder(registry, "no-total", String.class)
                .timeout(t -> t.timeout(TIMEOUT)).build();
        Pipeline<String> disabled = Pipeline.builder(registry, "disabled-total", String.class)
                .timeout(t -> t.enabled(false).total(TOTAL)).build();

        assertThat(zero.execute(PipelineTotalTest::remaining)).isNull();
        assertThat(disabled.execute(PipelineTotalTest::remaining)).isNull();
        assertThat(ticker.settle(zero.executeAsync(() -> CompletableFuture.completedFuture(remaining()))).join()).isNull();
    }

    // ---- executeAsync

    @Test
    void anAsyncCallStartsInsideTheTotalWhichIsClosedWhenItReturns() {
        Pipeline<String> pipeline = totalled("async-success").build();
        List<@Nullable String> seen = new ArrayList<>();
        CompletableFuture<String> stage = new CompletableFuture<>();

        CompletableFuture<String> result = pipeline.executeAsync(() -> {
            seen.add(remaining());
            return stage;
        });
        assertThat(Deadline.current()).as("closed while the call is still running").isNull();
        stage.complete("ok");

        assertThat(ticker.settle(result).join()).isEqualTo("ok");
        assertThat(seen).containsExactly(TOTAL.toString());
    }

    @Test
    void anAsyncFailureWithoutAFallbackFailsTheResult() {
        Pipeline<String> pipeline = totalled("async-failure").build();
        IOException down = new IOException("down");

        assertThatThrownBy(ticker.settle(pipeline.executeAsync(() -> CompletableFuture.failedFuture(down)))::join)
                .isInstanceOf(CompletionException.class).cause().isSameAs(down);
        assertThatThrownBy(ticker.settle(pipeline.executeAsync(() -> {
            throw down;
        }))::join).cause().as("a call that throws instead of returning a stage").isSameAs(down);
    }

    @Test
    void anAsyncFallbackRunsOutsideTheTotal() {
        List<@Nullable String> inFallback = new ArrayList<>();
        Pipeline<String> pipeline = totalled("async-fallback").retry()
                .fallbackHandler(context -> {
                    inFallback.add(remaining());
                    return "fallback after " + context.attempts();
                })
                .build();
        AtomicInteger calls = new AtomicInteger();

        assertThat(ticker.settle(pipeline.executeAsync(
                () -> CompletableFuture.failedFuture(new IOException("down " + calls.incrementAndGet())))).join())
                .isEqualTo("fallback after 1");

        assertThat(calls).hasValue(3);
        assertThat(inFallback).containsExactly((String) null);
    }

    @Test
    void anAsyncCallerWhoseDeadlineHasPassedGetsTheFallbackOrTheRejection() {
        List<@Nullable Throwable> failures = new ArrayList<>();
        Pipeline<String> withFallback = totalled("async-passed").fallback(failure -> {
            failures.add(failure);
            return "fallback";
        }).build();
        Pipeline<String> bare = totalled("async-passed-bare").build();
        AtomicInteger calls = new AtomicInteger();
        Deadline passed = Deadline.after(Duration.ZERO, ticker);

        assertThat(ticker.settle(passed.call(() -> withFallback.executeAsync(
                () -> CompletableFuture.completedFuture("called " + calls.incrementAndGet())))).join())
                .isEqualTo("fallback");
        CompletableFuture<String> rejected = passed.call(() -> bare.executeAsync(
                () -> CompletableFuture.completedFuture("called " + calls.incrementAndGet())));

        assertThat(calls).hasValue(0);
        assertThat(failures).singleElement().isInstanceOf(DeadlineExceededException.class);
        assertThatThrownBy(ticker.settle(rejected)::join).cause().isInstanceOf(DeadlineExceededException.class);
    }

    @Test
    void anAsyncTimeoutIsCutToWhatTheTotalLeaves() {
        Pipeline<String> pipeline = Pipeline.builder(registry, "async-cut", String.class)
                .timeout(t -> t.timeout(TIMEOUT).total(Duration.ofSeconds(2)).recordCalls(true)).build();
        CompletableFuture<String> never = new CompletableFuture<>();

        CompletableFuture<String> result = pipeline.executeAsync(() -> never);
        ticker.advance(Duration.ofSeconds(2).minusNanos(1));
        assertThat(result).isNotDone();
        ticker.advance(1);

        assertThatThrownBy(ticker.settle(result)::join).cause().isInstanceOfSatisfying(CallTimeoutException.class, timedOut -> {
            assertThat(timedOut.cutByDeadline()).isTrue();
            assertThat(timedOut.timeout()).isEqualTo(Duration.ofSeconds(2));
        });
        assertThat(never).as("the call is cancelled").isCancelled();
        assertThat(registry.timeout("async-cut").callStats().count("timeout")).isOne();
    }

    @Test
    void anAsyncCallThatEndsInsideTheTotalKeepsItsOutcomeAndLeavesNoTimer() {
        Pipeline<String> pipeline = Pipeline.builder(registry, "async-in-time", String.class)
                .timeout(t -> t.timeout(TIMEOUT).total(TOTAL).recordCalls(true)).build();
        CompletableFuture<String> later = new CompletableFuture<>();
        IllegalStateException failed = new IllegalStateException("failed");

        assertThat(ticker.settle(pipeline.executeAsync(() -> CompletableFuture.completedFuture("now"))).join())
                .isEqualTo("now");
        assertThatThrownBy(ticker.settle(pipeline.executeAsync(() -> CompletableFuture.failedFuture(failed)))::join).cause()
                .isSameAs(failed);
        CompletableFuture<String> result = pipeline.executeAsync(() -> later);
        assertThat(ticker.pendingTasks()).as("a timer for the call still running").isOne();
        later.complete("later");

        assertThat(ticker.settle(result).join()).isEqualTo("later");
        assertThat(ticker.pendingTasks()).as("its timer cancelled").isZero();
        CallStats stats = registry.timeout("async-in-time").callStats();
        assertThat(stats.count("success")).isEqualTo(2);
        assertThat(stats.count("failure")).isOne();
        assertThat(stats.count("timeout")).isZero();
    }
}
