package dev.resilience4cata.generated;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.resilience4cata.BulkheadConfig;
import dev.resilience4cata.CallTimeoutException;
import dev.resilience4cata.ContextPropagator;
import dev.resilience4cata.Deadline;
import dev.resilience4cata.DeadlineExceededException;
import dev.resilience4cata.HedgeConfig;
import dev.resilience4cata.RateLimitExceededException;
import dev.resilience4cata.RateLimiterConfig;
import dev.resilience4cata.RetryConfig;
import dev.resilience4cata.TimeoutConfig;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * The policies honor a {@link Deadline} on the production timers too (the end-to-end tests use a manual clock), and
 * the deadline travels with a call's captured context, with or without propagators. Every wait here ends on a
 * future or a latch; the deadlines are short and the timeouts long, so a test fails rather than hangs if a deadline
 * is ignored.
 */
class DeadlinePoliciesTest {

    private static final ThreadLocal<String> TRACE = new ThreadLocal<>();

    @AfterEach
    void clear() {
        TRACE.remove();
        Thread.interrupted();
    }

    private static TimeoutPolicy timeout(Duration value) {
        return new TimeoutPolicy("t", TimeoutConfig.builder().timeout(value).build(), PolicyEnvironment.DEFAULT);
    }

    @Test
    void aSynchronousTimeoutEndsAtTheDeadlineWhenThatComesFirst() {
        TimeoutPolicy timeout = timeout(Duration.ofMinutes(5));

        assertThatThrownBy(() -> Deadline.after(Duration.ofMillis(50)).run(() -> {
            TimeoutPolicy.Scope scope = timeout.enter();
            try {
                Thread.sleep(Duration.ofMinutes(5));
            } catch (InterruptedException e) {
                timeout.failed(scope, e);
            }
            timeout.succeeded(scope);
        })).isInstanceOfSatisfying(CallTimeoutException.class, failure -> {
            assertThat(failure.cutByDeadline()).isTrue();
            assertThat(failure.timeout()).isLessThanOrEqualTo(Duration.ofMillis(50));
        });
        assertThat(Thread.currentThread().isInterrupted()).isFalse();
    }

    @Test
    void aSynchronousTimeoutWithMoreTimeLeftThanItsValueIsNotCut() {
        TimeoutPolicy timeout = timeout(Duration.ofMillis(20));

        assertThatThrownBy(() -> Deadline.after(Duration.ofMinutes(5)).run(() -> {
            TimeoutPolicy.Scope scope = timeout.enter();
            try {
                Thread.sleep(Duration.ofMinutes(5));
            } catch (InterruptedException e) {
                timeout.failed(scope, e);
            }
        })).isInstanceOfSatisfying(CallTimeoutException.class, failure -> {
            assertThat(failure.cutByDeadline()).isFalse();
            assertThat(failure.timeout()).isEqualTo(Duration.ofMillis(20));
        });
    }

    @Test
    void aDisabledTimeoutIgnoresTheDeadline() {
        TimeoutPolicy disabled = new TimeoutPolicy("t", TimeoutConfig.builder().enabled(false).build(),
                PolicyEnvironment.DEFAULT);

        Deadline.after(Duration.ZERO).run(() -> assertThat(disabled.enter()).isNull());
        CompletableFuture<String> result = Deadline.after(Duration.ZERO)
                .call(() -> disabled.executeAsync(() -> CompletableFuture.completedFuture("ran")));
        assertThat(result.join()).isEqualTo("ran");
    }

    @Test
    void aSynchronousCallAfterTheDeadlineIsRejectedBeforeAnyScopeIsPushed() {
        TimeoutPolicy timeout = timeout(Duration.ofMinutes(5));

        assertThatThrownBy(() -> Deadline.after(Duration.ZERO).run(timeout::enter))
                .isSameAs(timeout.deadlineExceeded());

        TimeoutPolicy.Scope scope = timeout.enter(); // the thread's scopes are still in order
        timeout.succeeded(scope);
    }

    @Test
    void anAsyncTimeoutEndsAtTheDeadlineOnTheLibrarysTimer() throws Exception {
        TimeoutPolicy timeout = timeout(Duration.ofMinutes(5));
        CompletableFuture<String> never = new CompletableFuture<>();

        CompletableFuture<String> result = Deadline.after(Duration.ofMillis(30)).call(() -> timeout.executeAsync(() -> never));

        assertThatThrownBy(() -> result.get(30, TimeUnit.SECONDS)).isInstanceOf(ExecutionException.class)
                .cause().isInstanceOfSatisfying(CallTimeoutException.class,
                        failure -> assertThat(failure.cutByDeadline()).isTrue());
        // The timer fails the result and then cancels the stage (as since 1.3): wait for the cancel, not race it
        assertThatThrownBy(() -> never.get(30, TimeUnit.SECONDS)).isInstanceOf(CancellationException.class);
    }

    @Test
    void anAsyncCallThatFinishesInTimeKeepsItsResult() throws Exception {
        TimeoutPolicy timeout = timeout(Duration.ofMinutes(5));
        CompletableFuture<String> stage = new CompletableFuture<>();
        CompletableFuture<String> done = CompletableFuture.completedFuture("now");
        CompletableFuture<String> failed = CompletableFuture.failedFuture(new IllegalStateException("now"));

        CompletableFuture<String> later = Deadline.after(Duration.ofMinutes(1)).call(() -> timeout.executeAsync(() -> stage));
        stage.complete("later");

        assertThat(later.get(30, TimeUnit.SECONDS)).isEqualTo("later");
        assertThat(Deadline.after(Duration.ofMinutes(1)).call(() -> timeout.executeAsync(() -> done)).join())
                .isEqualTo("now");
        assertThatThrownBy(Deadline.after(Duration.ofMinutes(1)).call(() -> timeout.executeAsync(() -> failed))::join)
                .cause().isInstanceOf(IllegalStateException.class);
    }

    @Test
    void anAsyncCallAfterTheDeadlineFailsWithTheRejection() {
        TimeoutPolicy timeout = timeout(Duration.ofMinutes(5));

        CompletableFuture<String> result = Deadline.after(Duration.ZERO)
                .call(() -> timeout.executeAsync(() -> CompletableFuture.completedFuture("ran")));

        assertThatThrownBy(result::join).cause().isInstanceOf(DeadlineExceededException.class);
    }

    @Test
    void aSynchronousBulkheadWaitEndsAtTheDeadline() throws Exception {
        BulkheadPolicy bulkhead = new BulkheadPolicy("b", BulkheadConfig.builder().maxConcurrent(1)
                .maxWait(Duration.ofMinutes(5)).build(), PolicyEnvironment.DEFAULT);
        assertThat(bulkhead.tryEnter()).isTrue();
        try {
            boolean entered = Deadline.after(Duration.ofMillis(30)).call(bulkhead::tryEnter);
            assertThat(entered).isFalse();
            assertThat(Deadline.after(Duration.ZERO).call(bulkhead::tryEnter)).isFalse();
        } finally {
            bulkhead.exit();
        }
    }

    @Test
    void aQueuedAsyncBulkheadCallIsRejectedAtTheDeadline() throws Exception {
        BulkheadPolicy bulkhead = new BulkheadPolicy("b", BulkheadConfig.builder().maxConcurrent(1)
                .maxWait(Duration.ofMinutes(5)).build(), PolicyEnvironment.DEFAULT);
        CompletableFuture<String> holding = new CompletableFuture<>();
        bulkhead.executeAsync(() -> holding);

        CompletableFuture<String> queued = Deadline.after(Duration.ofMillis(30))
                .call(() -> bulkhead.executeAsync(() -> CompletableFuture.completedFuture("ran")));

        assertThatThrownBy(() -> queued.get(30, TimeUnit.SECONDS)).cause().isSameAs(bulkhead.rejection());
        holding.complete("done");
    }

    @Test
    void aRateLimiterRejectsAWaitPastTheDeadlineAndKeepsOneWithin() throws Exception {
        RateLimiterPolicy limiter = new RateLimiterPolicy("l", RateLimiterConfig.builder().permits(1)
                .period(Duration.ofMillis(200)).maxWait(Duration.ofMinutes(1)).build(), PolicyEnvironment.DEFAULT);
        assertThat(limiter.tryAcquire()).isTrue();

        assertThat(Deadline.after(Duration.ofMillis(5)).call(limiter::tryAcquire)).isFalse();
        CompletableFuture<String> rejected = Deadline.after(Duration.ofMillis(5))
                .call(() -> limiter.executeAsync(() -> CompletableFuture.completedFuture("ran")));
        assertThatThrownBy(rejected::join).cause().isInstanceOf(RateLimitExceededException.class);

        CompletableFuture<String> delayed = Deadline.after(Duration.ofMinutes(1))
                .call(() -> limiter.executeAsync(() -> CompletableFuture.completedFuture("ran")));
        assertThat(delayed.get(30, TimeUnit.SECONDS)).isEqualTo("ran");
    }

    @Test
    void aRetryDecidesWithTheDeadlineOfTheThreadOrOfTheCall() {
        RetryPolicy retry = new RetryPolicy("r", RetryConfig.builder().maxAttempts(5).delay(Duration.ofMillis(100))
                .backoff(RetryConfig.Backoff.FIXED).jitter(RetryConfig.Jitter.NONE).build(), PolicyEnvironment.DEFAULT);
        IllegalStateException failure = new IllegalStateException("failed");

        assertThat(retry.onFailure(1, failure, retry.start())).isEqualTo(Duration.ofMillis(100).toNanos());
        assertThat(Deadline.after(Duration.ofMillis(50)).call(() -> retry.onFailure(1, failure, retry.start())))
                .isEqualTo(RetryPolicy.NO_RETRY);
        assertThat(Deadline.after(Duration.ofMinutes(1)).call(() -> retry.onFailure(1, failure, retry.start())))
                .isEqualTo(Duration.ofMillis(100).toNanos());
        assertThat(Deadline.after(Duration.ofMillis(50)).call(() -> retry.onFailedResult(1, retry.start())))
                .isEqualTo(RetryPolicy.NO_RETRY);
        assertThat(Deadline.after(Duration.ofMillis(50)).call(() -> retry.onFailure(1, failure, retry.start(),
                dev.resilience4cata.Classifier.Outcome.FAILURE))).isEqualTo(RetryPolicy.NO_RETRY);
    }

    @Test
    void theDeadlineTravelsWithTheCapturedContextAlongsideThePropagatorsSnapshot() throws Exception {
        ContextPropagator trace = () -> {
            String captured = TRACE.get();
            return () -> {
                String previous = TRACE.get();
                TRACE.set(captured);
                return () -> TRACE.set(previous);
            };
        };
        PolicyEnvironment environment = PolicyEnvironment.DEFAULT.withPropagators(List.of(trace));
        Deadline deadline = Deadline.after(Duration.ofMinutes(1));
        AtomicReference<String> seen = new AtomicReference<>();
        CountDownLatch ran = new CountDownLatch(1);

        TRACE.set("request-1");
        Object context = deadline.call(environment::capture);
        TRACE.remove();
        Threads.startVirtual("test", context, () -> {
            seen.set(TRACE.get() + " until " + (Deadline.current() == deadline));
            ran.countDown();
        });

        assertThat(ran.await(30, TimeUnit.SECONDS)).isTrue();
        assertThat(seen.get()).isEqualTo("request-1 until true");
        assertThat(CallContext.deadline(context)).isNotNull();
    }

    @Test
    void withoutADeadlineOrAPropagatorTheContextIsTheClassLoaderAlone() {
        Object context = PolicyEnvironment.DEFAULT.capture();

        assertThat(context).isSameAs(Thread.currentThread().getContextClassLoader());
        assertThat(CallContext.deadline(context)).isNull();
        assertThat(CallContext.deadline(Deadline.after(Duration.ofMinutes(1)).call(PolicyEnvironment.DEFAULT::capture)))
                .isNotNull();
    }

    @Test
    void aTaskRunInACapturedDeadlinePutsBackTheDeadlineOfTheThreadThatRanIt() {
        Deadline caller = Deadline.after(Duration.ofMinutes(1));
        Deadline runner = Deadline.after(Duration.ofMinutes(2));
        Object context = caller.call(PolicyEnvironment.DEFAULT::capture);
        AtomicReference<Deadline> inside = new AtomicReference<>();

        runner.run(() -> {
            CallContext.around(context, () -> inside.set(Deadline.current())).run();
            assertThat(Deadline.current()).isSameAs(runner);
        });
        CallContext.around(context, () -> { }).run();

        assertThat(inside.get()).isSameAs(caller);
        assertThat(Deadline.current()).isNull();
    }

    /** A policy's {@code executeAsync} with a fallback fused into it, as generated code calls it. */
    @FunctionalInterface
    private interface FusedFallback {
        CompletableFuture<String> execute(AsyncCall<String> call, FallbackPolicy fallback, Recovery<String> recovery);
    }

    @Test
    void theFallbackOfAnAsyncRetryRunsWithTheCallersDeadline() {
        RetryPolicy retry = new RetryPolicy("r", RetryConfig.builder().maxAttempts(1).build(), PolicyEnvironment.DEFAULT);

        assertFallbackSeesTheCallersDeadline((call, fallback, recovery) -> retry.executeAsync(call, fallback, recovery));
    }

    @Test
    void theFallbackOfAHedgeRunsWithTheCallersDeadline() {
        HedgePolicy hedge = new HedgePolicy("h", HedgeConfig.builder().delay(Duration.ofMinutes(5))
                .abortOn(List.of(IllegalStateException.class)).build(), PolicyEnvironment.DEFAULT);
        HedgePolicy disabled = new HedgePolicy("d", HedgeConfig.builder().enabled(false).build(),
                PolicyEnvironment.DEFAULT);

        assertFallbackSeesTheCallersDeadline((call, fallback, recovery) -> hedge.executeAsync(call, fallback, recovery));
        assertFallbackSeesTheCallersDeadline((call, fallback, recovery) -> disabled.executeAsync(call, fallback, recovery));
    }

    /** The attempt fails on a thread that has another call's deadline, as an HTTP client's I/O thread may. */
    private static void assertFallbackSeesTheCallersDeadline(FusedFallback policy) {
        CompletableFuture<String> attempt = new CompletableFuture<>();
        AtomicReference<Deadline> seen = new AtomicReference<>();
        FallbackPolicy fallback = new FallbackPolicy("f", List.of(Throwable.class), List.of());
        Deadline caller = Deadline.after(Duration.ofMinutes(5));

        CompletableFuture<String> result = caller.call(() -> policy.execute(() -> attempt, fallback, (failure, attempts) -> {
            seen.set(Deadline.current());
            return CompletableFuture.completedFuture("fallback");
        }));
        Deadline.after(Duration.ofMinutes(1))
                .run(() -> attempt.completeExceptionally(new IllegalStateException("failed")));

        assertThat(result).isCompletedWithValue("fallback");
        assertThat(seen.get()).isSameAs(caller);
        assertThat(Deadline.current()).isNull();
    }
}
