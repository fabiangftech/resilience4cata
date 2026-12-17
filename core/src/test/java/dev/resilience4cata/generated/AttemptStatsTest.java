package dev.resilience4cata.generated;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.resilience4cata.AttemptStats;
import dev.resilience4cata.BulkheadFullException;
import dev.resilience4cata.CallNotPermittedException;
import dev.resilience4cata.CallStats;
import dev.resilience4cata.Classifier;
import dev.resilience4cata.ContextPropagator;
import dev.resilience4cata.DeadlineExceededException;
import dev.resilience4cata.ResultRejectedException;
import dev.resilience4cata.RetryConfig;
import dev.resilience4cata.Ticker;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongConsumer;
import org.junit.jupiter.api.Test;

/**
 * {@code recordAttempts}: every attempt of a retry counted by its number and outcome, and with {@code recordLatency}
 * timed on the registry's clock. A manual ticker drives the time, the backoff and the asynchronous attempts on the test
 * thread, so every duration is exact; counting alone must not read it.
 */
class AttemptStatsTest {

    private static final long MS = 1_000_000L;

    private final StepTicker ticker = new StepTicker(1_000 * MS);
    private final PolicyEnvironment environment = PolicyEnvironment.of(ticker, null);

    private RetryPolicy retry(RetryConfig.Builder config) {
        return retry(config, environment);
    }

    private static RetryPolicy retry(RetryConfig.Builder config, PolicyEnvironment environment) {
        return new RetryPolicy("r", config.delay(Duration.ofMillis(100)).jitter(RetryConfig.Jitter.NONE)
                .backoff(RetryConfig.Backoff.FIXED).build(), environment);
    }

    private static void assertAttempt(AttemptStats stats, String attempt, String outcome, long count, long nanos) {
        assertThat(stats.count(attempt, outcome)).as("count of attempt %s %s", attempt, outcome).isEqualTo(count);
        assertThat(stats.totalNanos(attempt, outcome)).as("total of attempt %s %s", attempt, outcome).isEqualTo(nanos);
    }

    private static long total(AttemptStats stats) {
        long total = 0;
        for (String attempt : stats.attempts()) {
            for (String outcome : stats.outcomes()) {
                total += stats.count(attempt, outcome);
            }
        }
        return total;
    }

    /** What each attempt of {@link #run} does: how long it takes, and what it throws ({@code null}: it succeeds). */
    private record Attempt(long millis, Exception failure) {
        static Attempt ok(long millis) {
            return new Attempt(millis, null);
        }

        static Attempt fails(long millis) {
            return new Attempt(millis, new IOException("down"));
        }
    }

    /** The loop that generated code of level 3 runs, without a classifier. */
    private String run(RetryPolicy retry, Attempt... attempts) throws Exception {
        long start = retry.start();
        long attemptStart = start;
        int made = 0;
        while (true) {
            try {
                Attempt attempt = attempts[made];
                ticker.advance(attempt.millis() * MS);
                if (attempt.failure() != null) {
                    throw attempt.failure();
                }
                if (start != 0L) {
                    retry.onSuccess(made, start, attemptStart);
                }
                return "ok";
            } catch (Exception e) {
                long delay = retry.onFailure(++made, e, start, attemptStart);
                if (delay < 0 || (attemptStart = retry.pause(delay, made, start)) == 0L) {
                    throw e;
                }
            }
        }
    }

    /**
     * The loop that generated code of level 3 runs with a classifier that rejects results equal to {@code "bad"}, for
     * {@code onExhaustedResult = RETURN} or {@code THROW}.
     */
    private String classified(RetryPolicy retry, boolean throwOnExhaustedResult, String... results) {
        long start = retry.start();
        long attemptStart = start;
        int made = 0;
        while (true) {
            String result = results[made];
            ticker.advance(10 * MS);
            if (!result.equals("bad")) {
                retry.onSuccess(made, start, attemptStart);
                return result;
            }
            long wait = retry.onFailedResult(++made, start, attemptStart);
            if (wait < 0 || (attemptStart = retry.pause(wait, made, start)) == 0L) {
                if (throwOnExhaustedResult) {
                    throw retry.rejected(result, made);
                }
                return result;
            }
        }
    }

    // Synchronous

    @Test
    void eachAttemptIsTimedOnItsOwnWithoutTheBackoff() throws Exception {
        RetryPolicy retry = retry(RetryConfig.builder().maxAttempts(3).recordAttempts(true).recordLatency(true));

        assertThat(run(retry, Attempt.fails(10), Attempt.fails(20), Attempt.ok(30))).isEqualTo("ok");

        AttemptStats stats = retry.attemptStats();
        assertThat(stats.attempts()).containsExactly("1", "2", "3");
        assertThat(stats.outcomes()).containsExactly("success", "failure", "rejected");
        assertThat(stats.timed()).isTrue();
        assertAttempt(stats, "1", "failure", 1, 10 * MS);
        assertAttempt(stats, "2", "failure", 1, 20 * MS);
        assertAttempt(stats, "3", "success", 1, 30 * MS);
        assertThat(total(stats)).isEqualTo(3);
        // the call: three attempts and two waits of 100 ms
        assertThat(retry.callStats().totalNanos("success_with_retry")).isEqualTo(260 * MS);
    }

    @Test
    void theLastAttemptOfAFailedCallIsAFailure() {
        RetryPolicy retry = retry(RetryConfig.builder().maxAttempts(3).recordAttempts(true).recordLatency(true));

        assertThatThrownBy(() -> run(retry, Attempt.fails(10), Attempt.fails(20), Attempt.fails(30)))
                .isInstanceOf(IOException.class);

        AttemptStats stats = retry.attemptStats();
        assertAttempt(stats, "1", "failure", 1, 10 * MS);
        assertAttempt(stats, "2", "failure", 1, 20 * MS);
        assertAttempt(stats, "3", "failure", 1, 30 * MS);
        assertThat(retry.callStats().totalNanos("failure_with_retry")).isEqualTo(260 * MS);
    }

    @Test
    void recordAttemptsAloneCountsWithoutTheClockAndWithoutCallStats() throws Exception {
        RetryPolicy retry = retry(RetryConfig.builder().maxAttempts(3).recordAttempts(true));
        int before = ticker.reads();

        run(retry, Attempt.ok(10));
        run(retry, Attempt.fails(10), Attempt.ok(10));

        assertThat(ticker.reads()).as("no clock read for counting").isEqualTo(before);
        assertThat(retry.callStats()).as("recordAttempts does not count calls").isNull();
        AttemptStats stats = retry.attemptStats();
        assertThat(stats.timed()).isFalse();
        assertAttempt(stats, "1", "success", 1, 0);
        assertAttempt(stats, "1", "failure", 1, 0);
        assertAttempt(stats, "2", "success", 1, 0);
    }

    @Test
    void recordLatencyAloneCountsNoAttempts() throws Exception {
        RetryPolicy retry = retry(RetryConfig.builder().recordLatency(true));

        run(retry, Attempt.fails(10), Attempt.ok(10));

        assertThat(retry.attemptStats()).as("recordLatency implies recordCalls, not recordAttempts").isNull();
        assertThat(retry.callStats().count("success_with_retry")).isOne();
    }

    @Test
    void attemptsAfterTheThirdShareOneLabel() {
        RetryPolicy retry = retry(RetryConfig.builder().maxAttempts(6).delay(Duration.ZERO).recordAttempts(true));

        assertThatThrownBy(() -> run(retry, Attempt.fails(1), Attempt.fails(1), Attempt.fails(1), Attempt.fails(1),
                Attempt.fails(1), Attempt.fails(1))).isInstanceOf(IOException.class);

        AttemptStats stats = retry.attemptStats();
        assertThat(stats.attempts()).containsExactly("1", "2", "3", "4+");
        assertThat(stats.count("3", "failure")).isOne();
        assertThat(stats.count("4+", "failure")).as("attempts 4, 5 and 6").isEqualTo(3);
    }

    @Test
    void onlyTheLabelsUpToMaxAttemptsAreListed() {
        assertThat(retry(RetryConfig.builder().maxAttempts(1).recordAttempts(true)).attemptStats().attempts())
                .containsExactly("1");
        assertThat(retry(RetryConfig.builder().maxAttempts(2).recordAttempts(true)).attemptStats().attempts())
                .containsExactly("1", "2");
        assertThat(retry(RetryConfig.builder().maxAttempts(4).recordAttempts(true)).attemptStats().attempts())
                .containsExactly("1", "2", "3", "4+");
        AttemptStats stats = retry(RetryConfig.builder().maxAttempts(2).recordAttempts(true)).attemptStats();
        assertThatIllegalArgumentException().isThrownBy(() -> stats.count("3", "success"))
                .withMessage("Unknown attempt '3', expected one of [1, 2]");
        assertThatIllegalArgumentException().isThrownBy(() -> stats.totalNanos("1", "ok"))
                .withMessage("Unknown outcome 'ok', expected one of [success, failure, rejected]");
        assertThat(stats).hasToString("AttemptStats[1 success=0, 1 failure=0, 1 rejected=0, 2 success=0, 2 failure=0,"
                + " 2 rejected=0]");
    }

    @Test
    void anAttemptThatARejectionEndedIsRejected() throws Exception {
        RetryPolicy retry = retry(RetryConfig.builder().maxAttempts(3).recordAttempts(true).recordLatency(true));

        // a bulkhead inside the retry: retried like any exception, but counted apart
        assertThatThrownBy(() -> run(retry, new Attempt(5, new BulkheadFullException("b")),
                new Attempt(5, new CallNotPermittedException("cb")))).isInstanceOf(CallNotPermittedException.class);
        // a deadline that had passed, here retried (only the deadline layer outside the retry stops it)
        assertThat(run(retry, new Attempt(1, new DeadlineExceededException("total")), Attempt.ok(2))).isEqualTo("ok");

        AttemptStats stats = retry.attemptStats();
        assertAttempt(stats, "1", "rejected", 2, 6 * MS);
        assertAttempt(stats, "2", "rejected", 1, 5 * MS);
        assertAttempt(stats, "2", "success", 1, 2 * MS);
        assertThat(stats.count("1", "failure") + stats.count("2", "failure")).isZero();
    }

    @Test
    void aRejectedResultIsAFailedAttemptWithReturnAndWithThrow() {
        RetryPolicy retry = retry(RetryConfig.builder().maxAttempts(2).recordAttempts(true).recordLatency(true));

        assertThat(classified(retry, false, "bad", "bad")).as("RETURN: the last result").isEqualTo("bad");
        assertThatThrownBy(() -> classified(retry, true, "bad", "bad")).isInstanceOf(ResultRejectedException.class);
        assertThat(classified(retry, false, "bad", "good")).isEqualTo("good");

        AttemptStats stats = retry.attemptStats();
        assertAttempt(stats, "1", "failure", 3, 30 * MS);
        assertAttempt(stats, "2", "failure", 2, 20 * MS);
        assertAttempt(stats, "2", "success", 1, 10 * MS);
    }

    @Test
    void aThrowingClassifierEndsTheCallWithAFailedAttempt() {
        RetryPolicy retry = retry(RetryConfig.builder().maxAttempts(3).recordAttempts(true).recordLatency(true));
        long start = retry.start();
        ticker.advance(10 * MS);
        long next = retry.pause(retry.onFailedResult(1, start, start), 1, start);
        ticker.advance(7 * MS);

        retry.onClassifierFailure(2, new IllegalStateException("classifier"), start, next);

        assertAttempt(retry.attemptStats(), "1", "failure", 1, 10 * MS);
        assertAttempt(retry.attemptStats(), "2", "failure", 1, 7 * MS);
        assertThat(retry.callStats().count("failure_with_retry")).isOne();
    }

    @Test
    void anInterruptedBackoffCountsTheFailedAttemptAndStartsNoOther() {
        RetryPolicy retry = retry(RetryConfig.builder().maxAttempts(3).recordAttempts(true).recordLatency(true));
        ticker.interruptSleeps();
        try {
            long start = retry.start();
            ticker.advance(10 * MS);
            long delay = retry.onFailure(1, new IOException("down"), start, start);

            assertThat(retry.pause(delay, 1, start)).as("interrupted").isZero();
        } finally {
            Thread.interrupted();
        }
        assertAttempt(retry.attemptStats(), "1", "failure", 1, 10 * MS);
        assertThat(total(retry.attemptStats())).isOne();
        assertThat(retry.callStats().count("failure_without_retry")).isOne();
    }

    @Test
    void aDisabledRetryCountsItsOnlyAttemptAsItCountsTheCall() throws Exception {
        RetryPolicy retry = retry(RetryConfig.builder().enabled(false).recordAttempts(true).recordLatency(true));

        run(retry, Attempt.ok(10));
        assertThatThrownBy(() -> run(retry, Attempt.fails(20))).isInstanceOf(IOException.class);

        assertAttempt(retry.attemptStats(), "1", "success", 1, 10 * MS);
        assertAttempt(retry.attemptStats(), "1", "failure", 1, 20 * MS);
        assertThat(total(retry.attemptStats())).isEqualTo(2);
    }

    @Test
    void codeGeneratedBefore140RecordsNoAttempts() {
        RetryPolicy retry = retry(RetryConfig.builder().maxAttempts(3).recordAttempts(true).recordLatency(true));

        // the 1.3.0 loop: the methods without the attempt's start, and no onSuccess
        long start = retry.start();
        long delay = retry.onFailure(1, new IOException("down"), start);
        assertThat(retry.pause(delay)).isTrue();
        delay = retry.onFailure(2, new IOException("down"), start, Classifier.Outcome.FAILURE);
        assertThat(retry.pause(delay)).isTrue();
        assertThat(retry.onFailedResult(3, start)).isEqualTo(RetryPolicy.NO_RETRY);
        retry.onClassifierFailure(1, new IllegalStateException("classifier"));

        assertThat(total(retry.attemptStats())).as("not even the failures: no success would match them").isZero();
    }

    @Test
    void aRetryThatCountsAttemptsNeverStartsAtZero() {
        StepTicker atZero = new StepTicker(0);
        PolicyEnvironment zero = PolicyEnvironment.of(atZero, null);

        RetryPolicy counting = retry(RetryConfig.builder().recordAttempts(true), zero);
        assertThat(counting.start()).isOne();
        assertThat(counting.pause(0, 1, 1)).as("untimed: any start but 0").isOne();
        RetryPolicy timed = retry(RetryConfig.builder().recordAttempts(true).recordLatency(true), zero);
        assertThat(timed.start()).as("a clock that reads 0").isOne();
        assertThat(timed.pause(0, 1, 1)).as("a clock that reads 0").isOne();
        RetryPolicy nothing = retry(RetryConfig.builder(), zero);
        assertThat(nothing.start()).isZero();
        assertThat(nothing.pause(0, 1, 0)).as("not interrupted").isOne();
        assertThat(nothing.attemptStats()).isNull();
    }

    // Asynchronous

    /** Attempts that the test completes, one future per attempt. */
    private static final class Attempts {
        final List<CompletableFuture<String>> started = new ArrayList<>();

        CompletableFuture<String> next() {
            CompletableFuture<String> attempt = new CompletableFuture<>();
            started.add(attempt);
            return attempt;
        }

        CompletableFuture<String> get(int index) {
            return started.get(index);
        }
    }

    @Test
    void anAsynchronousRetryTimesEachAttemptWithoutTheBackoff() {
        RetryPolicy retry = retry(RetryConfig.builder().maxAttempts(3).recordAttempts(true).recordLatency(true));
        Attempts attempts = new Attempts();

        CompletableFuture<String> result = retry.executeAsync(attempts::next);
        ticker.advance(10 * MS);
        attempts.get(0).completeExceptionally(new IOException("down"));
        ticker.advance(100 * MS);
        ticker.runDue();
        ticker.advance(20 * MS);
        attempts.get(1).completeExceptionally(new BulkheadFullException("b"));
        ticker.advance(100 * MS);
        ticker.runDue();
        ticker.advance(30 * MS);
        attempts.get(2).complete("ok");

        assertThat(result).isCompletedWithValue("ok");
        AttemptStats stats = retry.attemptStats();
        assertAttempt(stats, "1", "failure", 1, 10 * MS);
        assertAttempt(stats, "2", "rejected", 1, 20 * MS);
        assertAttempt(stats, "3", "success", 1, 30 * MS);
        assertThat(retry.callStats().totalNanos("success_with_retry")).isEqualTo(260 * MS);
    }

    @Test
    void anAsynchronousRetryCountsWithoutTheClockAndFailsItsLastAttempt() {
        RetryPolicy retry = retry(RetryConfig.builder().maxAttempts(2).recordAttempts(true));
        Attempts attempts = new Attempts();
        int before = ticker.reads();

        CompletableFuture<String> result = retry.executeAsync(attempts::next);
        attempts.get(0).completeExceptionally(new IOException("down"));
        ticker.runDue();
        attempts.get(1).completeExceptionally(new IOException("down again"));

        assertThat(result).isCompletedExceptionally();
        assertThat(ticker.reads()).as("no clock read for counting").isEqualTo(before);
        assertAttempt(retry.attemptStats(), "1", "failure", 1, 0);
        assertAttempt(retry.attemptStats(), "2", "failure", 1, 0);
    }

    @Test
    void aFirstAttemptThatHadAlreadySucceededIsCounted() {
        RetryPolicy retry = retry(RetryConfig.builder().recordAttempts(true).recordLatency(true));

        CompletableFuture<String> result = retry.executeAsync(() -> {
            ticker.advance(2 * MS);
            return CompletableFuture.completedFuture("at once");
        });

        assertThat(result).isCompletedWithValue("at once");
        assertAttempt(retry.attemptStats(), "1", "success", 1, 2 * MS);
    }

    @Test
    void anAttemptThatTheCallerCancelsIsNotCounted() {
        RetryPolicy retry = retry(RetryConfig.builder().maxAttempts(3).recordAttempts(true).recordLatency(true));
        Attempts attempts = new Attempts();

        CompletableFuture<String> result = retry.executeAsync(attempts::next);
        attempts.get(0).completeExceptionally(new IOException("down"));
        ticker.runDue();
        result.cancel(true); // attempt 2 is in flight

        assertThat(attempts.get(1)).isCancelled();
        assertThat(retry.attemptStats().count("1", "failure")).isOne();
        assertThat(total(retry.attemptStats())).as("the cancelled attempt is not counted").isOne();
    }

    @Test
    void anAsynchronousClassifierCountsRejectedResultsAndItsOwnFailure() {
        RetryPolicy retry = retry(RetryConfig.builder().maxAttempts(2).recordAttempts(true).recordLatency(true));
        Classifier<String> rejectsBad = (value, failure) -> {
            if ("boom".equals(value)) {
                throw new IllegalStateException("classifier");
            }
            return "bad".equals(value) ? Classifier.Outcome.FAILURE : Classifier.Outcome.SUCCESS;
        };
        Attempts returning = new Attempts();
        Attempts throwing = new Attempts();
        Attempts failing = new Attempts();

        CompletableFuture<String> returned = retry.executeAsync(returning::next, rejectsBad, null, null);
        ticker.advance(5 * MS);
        returning.get(0).complete("bad");
        ticker.runDue();
        ticker.advance(6 * MS);
        returning.get(1).complete("bad");
        CompletableFuture<String> thrown = retry.executeAsync(throwing::next, rejectsBad, true, null, null);
        throwing.get(0).complete("bad");
        ticker.runDue();
        throwing.get(1).complete("bad");
        CompletableFuture<String> broken = retry.executeAsync(failing::next, rejectsBad, null, null);
        ticker.advance(7 * MS);
        failing.get(0).complete("boom");

        assertThat(returned).as("RETURN").isCompletedWithValue("bad");
        assertThat(thrown).as("THROW").isCompletedExceptionally();
        assertThat(broken).isCompletedExceptionally();
        AttemptStats stats = retry.attemptStats();
        assertAttempt(stats, "1", "failure", 3, 12 * MS);
        assertAttempt(stats, "2", "failure", 2, 6 * MS);
        assertThat(total(stats)).isEqualTo(5);
    }

    @Test
    void anAttemptThatCannotHaveItsContextIsNeverStartedNorCounted() {
        ContextPropagator broken = () -> () -> {
            throw new IllegalStateException("restore");
        };
        RetryPolicy retry = retry(RetryConfig.builder().maxAttempts(3).recordAttempts(true).recordLatency(true),
                environment.withPropagators(List.of(broken)));
        Attempts attempts = new Attempts();

        CompletableFuture<String> result = retry.executeAsync(attempts::next);
        ticker.advance(10 * MS);
        attempts.get(0).completeExceptionally(new IOException("down"));
        ticker.runDue(); // the context of attempt 2 cannot be restored: the call ends

        assertThat(result).isCompletedExceptionally();
        assertThat(attempts.started).hasSize(1);
        assertAttempt(retry.attemptStats(), "1", "failure", 1, 10 * MS);
        assertThat(total(retry.attemptStats())).isOne();
        CallStats calls = retry.callStats();
        assertThat(calls.count("failure_without_retry")).as("the call is counted, as before").isOne();
    }

    /** A manual clock whose scheduled tasks run on the test thread, and that counts its reads. */
    private static final class StepTicker implements Ticker {
        private final List<FutureTask<Void>> due = new ArrayList<>();
        private final AtomicInteger reads = new AtomicInteger();
        private long now;
        private boolean interrupting;

        StepTicker(long now) {
            this.now = now;
        }

        @Override
        public synchronized long read() {
            reads.incrementAndGet();
            return now;
        }

        @Override
        public synchronized void sleep(long nanos) throws InterruptedException {
            if (interrupting) {
                throw new InterruptedException();
            }
            now += nanos;
        }

        synchronized void interruptSleeps() {
            interrupting = true;
        }

        @Override
        public synchronized Future<?> schedule(long delayNanos, Runnable task) {
            FutureTask<Void> future = new FutureTask<>(task, null);
            due.add(future);
            return future;
        }

        @Override
        public void onAdvance(LongConsumer listener) {
            // nothing here waits on the ticker
        }

        synchronized void advance(long nanos) {
            now += nanos;
        }

        int reads() {
            return reads.get();
        }

        /** Runs every scheduled task, whatever its delay: the test moves the clock itself. */
        void runDue() {
            List<FutureTask<Void>> ready;
            synchronized (this) {
                ready = new ArrayList<>(due);
                due.clear();
            }
            ready.forEach(FutureTask::run);
        }
    }
}
