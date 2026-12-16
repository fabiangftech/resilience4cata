package dev.resilience4cata.generated;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.resilience4cata.CallStats;
import dev.resilience4cata.CallTimeoutException;
import dev.resilience4cata.CircuitBreakerConfig;
import dev.resilience4cata.Classifier;
import dev.resilience4cata.RetryConfig;
import dev.resilience4cata.TimeoutConfig;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

/**
 * {@code recordCalls} and {@code recordLatency}: the calls a breaker, a retry and a timeout count, by outcome, and with
 * {@code recordLatency} time on the registry's clock. Every test moves a manual clock, so the durations are exact;
 * counting alone must not read it.
 */
class CallStatsTest {

    private static final long MS = 1_000_000L;

    private final AtomicLong now = new AtomicLong(1_000 * MS);
    private final AtomicInteger clockReads = new AtomicInteger();
    private final PolicyEnvironment environment = PolicyEnvironment.forTest(() -> {
        clockReads.incrementAndGet();
        return now.get();
    }, now::addAndGet);

    private static void assertCounted(CallStats stats, String outcome, long count, long nanos) {
        assertThat(stats.count(outcome)).as("count of %s", outcome).isEqualTo(count);
        assertThat(stats.totalNanos(outcome)).as("total of %s", outcome).isEqualTo(nanos);
    }

    // Circuit breaker

    private CircuitBreakerPolicy breaker(CircuitBreakerConfig.Builder config) {
        return new CircuitBreakerPolicy("cb", config.ignoreOn(List.of(IllegalArgumentException.class)).build(),
                environment);
    }

    private void call(CircuitBreakerPolicy cb, long millis, Throwable failure) {
        long token = cb.acquire();
        long start = cb.startTimer();
        now.addAndGet(millis * MS);
        if (failure == null) {
            cb.onSuccess(token, start);
        } else {
            cb.onFailure(token, start, failure);
        }
    }

    @Test
    void aBreakerCountsSuccessesFailuresAndIgnoredCallsWithTheirDuration() {
        CircuitBreakerPolicy cb = breaker(CircuitBreakerConfig.builder().recordLatency(true));

        call(cb, 10, null);
        call(cb, 20, null);
        call(cb, 30, new IOException("down"));
        call(cb, 40, new IllegalArgumentException("ignored"));

        CallStats stats = cb.callStats();
        assertThat(stats.outcomes()).containsExactly("success", "failure", "ignored");
        assertCounted(stats, "success", 2, 30 * MS);
        assertCounted(stats, "failure", 1, 30 * MS);
        assertCounted(stats, "ignored", 1, 40 * MS);
    }

    @Test
    void aBreakerThatCountsStillGoesQuietAndCountsItsQuietSuccesses() {
        CircuitBreakerPolicy cb = breaker(CircuitBreakerConfig.builder().windowSize(10).minimumCalls(10)
                .recordCalls(true));
        for (int i = 0; i < 50; i++) {
            call(cb, 0, null);
        }

        long token = cb.acquire();
        assertThat(token).isNotNegative();
        assertThat(cb.quietForTest()).as("quiet, with the counting mark").isEqualTo(token | Long.MIN_VALUE);
        cb.onSuccess(token, cb.startTimer());
        assertThat(cb.callStats().count("success")).isEqualTo(51);

        call(cb, 0, new IOException("down"));
        assertThat(cb.quietForTest()).as("a failure clears it").isEqualTo(-1L);
        assertThat(cb.callStats().count("failure")).isOne();
    }

    @Test
    void aBreakerCountsClassifiedResultsByTheirOutcome() {
        CircuitBreakerPolicy cb = breaker(CircuitBreakerConfig.builder().recordLatency(true));
        for (Classifier.Outcome outcome : Classifier.Outcome.values()) {
            long token = cb.acquire();
            long start = cb.startTimer();
            now.addAndGet(5 * MS);
            cb.onResult(token, start, outcome);
        }

        assertCounted(cb.callStats(), "success", 1, 5 * MS);
        assertCounted(cb.callStats(), "failure", 1, 5 * MS);
        assertCounted(cb.callStats(), "ignored", 1, 5 * MS);
    }

    @Test
    void aBreakerDoesNotCountTheCallsItRejects() {
        CircuitBreakerPolicy cb = breaker(CircuitBreakerConfig.builder().recordLatency(true));
        cb.forceOpen();

        assertThat(cb.acquire()).isNegative();
        assertThat(cb.callStats().count("success") + cb.callStats().count("failure")
                + cb.callStats().count("ignored")).isZero();
    }

    @Test
    void aBreakerCountsAsynchronousCalls() {
        CircuitBreakerPolicy cb = breaker(CircuitBreakerConfig.builder().recordLatency(true));
        CompletableFuture<String> slow = new CompletableFuture<>();
        CompletableFuture<String> failing = new CompletableFuture<>();

        cb.executeAsync(() -> slow);
        cb.executeAsync(() -> failing);
        cb.executeAsync(() -> CompletableFuture.completedFuture("at once"));
        now.addAndGet(7 * MS);
        slow.complete("late");
        failing.completeExceptionally(new IOException("down"));

        assertCounted(cb.callStats(), "success", 2, 7 * MS);
        assertCounted(cb.callStats(), "failure", 1, 7 * MS);
    }

    @Test
    void aBreakerWithoutRecordCallsKeepsNothingAndReadsNoClock() {
        CircuitBreakerPolicy cb = breaker(CircuitBreakerConfig.builder());
        int before = clockReads.get();

        call(cb, 10, null);
        call(cb, 10, new IOException("down"));

        assertThat(cb.callStats()).isNull();
        assertThat(clockReads.get()).as("no slow-call detection, no recordCalls: no clock read").isEqualTo(before);
    }

    @Test
    void aBreakerWithoutRecordCallsGoesQuietWithoutTheCountingMark() {
        CircuitBreakerPolicy cb = breaker(CircuitBreakerConfig.builder().windowSize(10).minimumCalls(10));
        for (int i = 0; i < 50; i++) {
            call(cb, 0, null);
        }

        long token = cb.acquire();
        assertThat(cb.quietForTest()).as("the token itself, which onSuccess's fast path matches").isEqualTo(token);
        cb.onSuccess(token, cb.startTimer());
    }

    // Retry

    private RetryPolicy retry(RetryConfig.Builder config) {
        return new RetryPolicy("r", config.delay(Duration.ofMillis(100)).jitter(RetryConfig.Jitter.NONE)
                .backoff(RetryConfig.Backoff.FIXED).build(), environment);
    }

    /** The loop that generated code of level 3 runs: {@code failures} attempts fail, then one succeeds. */
    private String run(RetryPolicy retry, int failures, long millisPerAttempt) throws IOException {
        long start = retry.start();
        long attemptStart = start;
        int attempts = 0;
        while (true) {
            try {
                now.addAndGet(millisPerAttempt * MS);
                if (attempts < failures) {
                    throw new IOException("attempt " + (attempts + 1));
                }
                retry.onSuccess(attempts, start, attemptStart);
                return "ok";
            } catch (IOException e) {
                long delay = retry.onFailure(++attempts, e, start, attemptStart);
                if (delay < 0 || (attemptStart = retry.pause(delay, attempts, start)) == 0L) {
                    throw e;
                }
            }
        }
    }

    @Test
    void aRetryCountsCallsByWhetherTheySucceededAndWhetherTheyWereRetried() throws IOException {
        RetryPolicy retry = retry(RetryConfig.builder().maxAttempts(3).recordLatency(true));

        run(retry, 0, 10);
        run(retry, 1, 10); // 10 + 100 of backoff + 10
        assertThatThrownBy(() -> run(retry, 3, 10)).isInstanceOf(IOException.class); // 3 attempts, 2 waits

        CallStats stats = retry.callStats();
        assertThat(stats.outcomes()).containsExactly("success_without_retry", "success_with_retry",
                "failure_without_retry", "failure_with_retry");
        assertCounted(stats, "success_without_retry", 1, 10 * MS);
        assertCounted(stats, "success_with_retry", 1, 120 * MS);
        assertCounted(stats, "failure_without_retry", 0, 0);
        assertCounted(stats, "failure_with_retry", 1, 230 * MS);
    }

    @Test
    void aFailureThatIsNotRetriedCountsAsAFailureWithoutRetry() {
        RetryPolicy retry = retry(RetryConfig.builder().abortOn(List.of(IOException.class)).recordLatency(true));

        assertThatThrownBy(() -> run(retry, 1, 10)).isInstanceOf(IOException.class);

        assertCounted(retry.callStats(), "failure_without_retry", 1, 10 * MS);
    }

    @Test
    void aRejectedResultAndAThrowingClassifierEndTheCallAsAFailure() {
        RetryPolicy retry = retry(RetryConfig.builder().maxAttempts(2).recordLatency(true));

        long start = retry.start();
        now.addAndGet(5 * MS);
        long delay = retry.onFailedResult(1, start);
        retry.pause(delay, 1, start);
        now.addAndGet(5 * MS);
        assertThat(retry.onFailedResult(2, start)).as("no retries left").isEqualTo(RetryPolicy.NO_RETRY);

        long second = retry.start();
        retry.onClassifierFailure(1, new IllegalStateException("classifier"), second, second);

        assertCounted(retry.callStats(), "failure_with_retry", 1, 110 * MS);
        assertCounted(retry.callStats(), "failure_without_retry", 1, 0);
    }

    @Test
    void anInterruptedBackoffEndsTheCallAsAFailure() {
        RetryPolicy retry = new RetryPolicy("r", RetryConfig.builder().recordLatency(true).build(),
                PolicyEnvironment.forTest(now::get, nanos -> {
                    throw new InterruptedException();
                }));
        try {
            long start = retry.start();
            long delay = retry.onFailure(1, new IOException("down"), start);

            assertThat(retry.pause(delay, 1, start)).as("interrupted").isZero();
            assertThat(retry.callStats().count("failure_without_retry")).isOne();
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void codeGeneratedBeforeLevel3CountsOnlyFailures() {
        RetryPolicy retry = retry(RetryConfig.builder().recordLatency(true));

        long start = retry.start(); // the old loop: no onSuccess, and pause without the start
        long delay = retry.onFailure(1, new IOException("down"), start);
        assertThat(retry.pause(delay)).isTrue(); // the second attempt succeeds, and nothing is told

        assertThat(retry.callStats().count("success_with_retry")).isZero();
    }

    @Test
    void anAsynchronousRetryCountsItsCalls() {
        RetryPolicy retry = retry(RetryConfig.builder().maxAttempts(2).delay(Duration.ZERO).recordLatency(true));
        List<CompletableFuture<String>> attempts = new CopyOnWriteArrayList<>();

        CompletableFuture<String> result = retry.executeAsync(() -> {
            CompletableFuture<String> attempt = new CompletableFuture<>();
            attempts.add(attempt);
            return attempt;
        });
        now.addAndGet(3 * MS);
        attempts.get(0).completeExceptionally(new IOException("down"));
        awaitAttempts(attempts, 2);
        now.addAndGet(4 * MS);
        attempts.get(1).complete("ok");

        // the retry's virtual thread may not have hooked the second attempt yet: it completes the result when it does
        assertThat(result).succeedsWithin(Duration.ofSeconds(5)).isEqualTo("ok");
        assertCounted(retry.callStats(), "success_with_retry", 1, 7 * MS);
    }

    @Test
    void anAsynchronousRetryCountsAFirstAttemptThatHadAlreadySucceeded() {
        RetryPolicy retry = retry(RetryConfig.builder().maxAttempts(2).recordLatency(true));

        CompletableFuture<String> result = retry.executeAsync(() -> {
            now.addAndGet(2 * MS);
            return CompletableFuture.completedFuture("at once");
        });

        assertThat(result).isCompletedWithValue("at once");
        assertCounted(retry.callStats(), "success_without_retry", 1, 2 * MS);
    }

    /** A retry without a delay starts its next attempt on a new virtual thread. */
    private static void awaitAttempts(List<CompletableFuture<String>> attempts, int count) {
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (attempts.size() < count) {
            assertThat(System.nanoTime()).as("attempt %s started", count).isLessThan(deadline);
            Thread.onSpinWait();
        }
    }

    @Test
    void aRetryThatCountsNeverStartsAtZeroSoThatGeneratedCodeCallsOnSuccess() {
        PolicyEnvironment atZero = PolicyEnvironment.forTest(() -> 0L, nanos -> { });

        assertThat(new RetryPolicy("r", RetryConfig.builder().recordCalls(true).build(), atZero).start()).isOne();
        assertThat(new RetryPolicy("r", RetryConfig.builder().recordLatency(true).build(), atZero).start())
                .as("a clock that reads 0").isOne();
        assertThat(new RetryPolicy("r", RetryConfig.builder().maxDuration(Duration.ofSeconds(1)).build(), atZero)
                .start()).as("not counted: the clock as it is").isZero();
    }

    @Test
    void aRetryWithoutRecordCallsReadsNoClock() throws IOException {
        RetryPolicy retry = retry(RetryConfig.builder());
        int before = clockReads.get();

        run(retry, 0, 10);

        assertThat(retry.callStats()).isNull();
        assertThat(retry.start()).isZero();
        assertThat(clockReads.get()).isEqualTo(before);
    }

    // Timeout

    @Test
    void aSynchronousTimeoutCountsSuccessesFailuresAndTimeouts() {
        Watchdog watchdog = new Watchdog(0);
        TimeoutPolicy timeout = new TimeoutPolicy("t", TimeoutConfig.builder().timeout(Duration.ofMillis(100))
                .recordLatency(true).build(), watchdog, null, environment);

        TimeoutPolicy.Scope ok = timeout.enter();
        now.addAndGet(10 * MS);
        timeout.succeeded(ok);
        TimeoutPolicy.Scope failing = timeout.enter();
        now.addAndGet(20 * MS);
        timeout.failed(failing, new IOException("down"));
        TimeoutPolicy.Scope late = timeout.enter();
        now.addAndGet(150 * MS);
        watchdog.tick(100 * MS + watchdog.tick());
        assertThatThrownBy(() -> timeout.succeeded(late)).isInstanceOf(CallTimeoutException.class);

        CallStats stats = timeout.callStats();
        assertThat(stats.outcomes()).containsExactly("success", "failure", "timeout");
        assertCounted(stats, "success", 1, 10 * MS);
        assertCounted(stats, "failure", 1, 20 * MS);
        assertCounted(stats, "timeout", 1, 150 * MS);
    }

    @Test
    void anAsynchronousTimeoutCountsTheOutcomeThatWon() {
        List<Runnable> launched = new ArrayList<>();
        TimeoutTimer timer = new TimeoutTimer(launched::add);
        TimeoutPolicy timeout = new TimeoutPolicy("t", TimeoutConfig.builder().timeout(Duration.ofMillis(100))
                .recordLatency(true).build(), null, timer, environment);
        CompletableFuture<String> inTime = new CompletableFuture<>();
        CompletableFuture<String> failing = new CompletableFuture<>();
        CompletableFuture<String> late = new CompletableFuture<>();

        timeout.executeAsync(() -> inTime);
        timeout.executeAsync(() -> failing);
        timeout.executeAsync(() -> late);
        timeout.executeAsync(() -> CompletableFuture.completedFuture("at once"));
        timer.tick(0);
        now.addAndGet(30 * MS);
        inTime.complete("ok");
        failing.completeExceptionally(new IOException("down"));
        now.addAndGet(100 * MS);
        timer.tick(Duration.ofSeconds(1).toNanos());
        launched.forEach(Runnable::run);
        late.complete("too late"); // the timeout won: not counted again

        assertCounted(timeout.callStats(), "success", 2, 30 * MS);
        assertCounted(timeout.callStats(), "failure", 1, 30 * MS);
        assertCounted(timeout.callStats(), "timeout", 1, 130 * MS);
    }

    @Test
    void aDisabledTimeoutKeepsNothing() {
        TimeoutPolicy timeout = new TimeoutPolicy("t", TimeoutConfig.builder().enabled(false).recordLatency(true).build(),
                environment);

        assertThat(timeout.callStats()).isNull();
    }

    // Counting alone: no clock

    @Test
    void countingAloneReadsNoClockInAnyOfTheThreePolicies() throws IOException {
        CircuitBreakerPolicy cb = breaker(CircuitBreakerConfig.builder().recordCalls(true));
        RetryPolicy retry = retry(RetryConfig.builder().maxAttempts(2).delay(Duration.ZERO).recordCalls(true));
        Watchdog watchdog = new Watchdog(0);
        TimeoutPolicy timeout = new TimeoutPolicy("t", TimeoutConfig.builder().timeout(Duration.ofMillis(100))
                .recordCalls(true).build(), watchdog, null, environment);
        int before = clockReads.get();

        call(cb, 10, null);
        call(cb, 10, new IOException("down"));
        run(retry, 0, 10);
        run(retry, 1, 10);
        TimeoutPolicy.Scope scope = timeout.enter();
        timeout.succeeded(scope);

        assertThat(clockReads.get()).as("no clock read for counting").isEqualTo(before);
        assertThat(cb.callStats().timed()).isFalse();
        assertCounted(cb.callStats(), "success", 1, 0);
        assertCounted(cb.callStats(), "failure", 1, 0);
        assertCounted(retry.callStats(), "success_without_retry", 1, 0);
        assertCounted(retry.callStats(), "success_with_retry", 1, 0);
        assertCounted(timeout.callStats(), "success", 1, 0);
    }

    @Test
    void anAsynchronousTimeoutCountsWithoutTheClock() {
        List<Runnable> launched = new ArrayList<>();
        TimeoutTimer timer = new TimeoutTimer(launched::add);
        TimeoutPolicy timeout = new TimeoutPolicy("t", TimeoutConfig.builder().timeout(Duration.ofMillis(100))
                .recordCalls(true).build(), null, timer, environment);
        CompletableFuture<String> inTime = new CompletableFuture<>();
        int before = clockReads.get();

        timeout.executeAsync(() -> inTime);
        inTime.complete("ok");

        assertThat(clockReads.get()).isEqualTo(before);
        assertCounted(timeout.callStats(), "success", 1, 0);
    }

    @Test
    void recordLatencyCountsTheCallsWhateverRecordCallsSays() {
        CircuitBreakerPolicy cb = breaker(CircuitBreakerConfig.builder().recordCalls(false).recordLatency(true));

        call(cb, 10, null);

        assertThat(cb.callStats().timed()).isTrue();
        assertCounted(cb.callStats(), "success", 1, 10 * MS);
    }

    // The counters

    @Test
    void anUnknownOutcomeIsRejectedAndANegativeDurationCountsAsZero() {
        CallCounters counters = CallCounters.of(false, true, CallCounters.TIMEOUT);
        counters.record(CallCounters.TIMEOUT_SUCCESS, 5, () -> 0L); // a clock that went back

        assertCounted(counters, "success", 1, 0);
        assertThatIllegalArgumentException().isThrownBy(() -> counters.count("ok"))
                .withMessage("Unknown outcome 'ok', expected one of [success, failure, timeout]");
        assertThat(counters).hasToString("CallStats[success=1, failure=0, timeout=0]");
        assertThat(CallCounters.of(false, false, CallCounters.TIMEOUT)).isNull();
    }
}
