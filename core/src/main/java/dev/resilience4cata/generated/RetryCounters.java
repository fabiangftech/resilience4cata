package dev.resilience4cata.generated;

import dev.resilience4cata.CallRejectedException;
import java.util.function.LongSupplier;
import org.jspecify.annotations.Nullable;

/**
 * What one retry records: its calls ({@code recordCalls}, {@code recordLatency}) and its attempts
 * ({@code recordAttempts}), in one object that exists only when one of the keys is on, so that a retry with none of them
 * checks a single {@code null} field per call. Each end of a call or an attempt reads the clock at most once, shared
 * between the call and its last attempt.
 */
final class RetryCounters {

    /** {@code null} unless {@code recordCalls} or {@code recordLatency} is on. */
    final @Nullable CallCounters calls;
    /** {@code null} unless {@code recordAttempts} is on. */
    final @Nullable AttemptCounters attempts;
    /** {@code recordLatency}: the end of a call reads the clock. */
    private final boolean clocked;
    /** {@code recordAttempts} with {@code recordLatency}: the start and end of an attempt read the clock. */
    final boolean timesAttempts;

    private RetryCounters(boolean count, boolean time, boolean attempts, int maxAttempts) {
        this.calls = CallCounters.of(count, time, CallCounters.RETRY);
        this.attempts = attempts ? new AttemptCounters(maxAttempts, time) : null;
        this.clocked = time;
        this.timesAttempts = attempts && time;
    }

    /**
     * The counters, or {@code null} when every key is off.
     *
     * @param count {@code recordCalls}
     * @param time {@code recordLatency}, which counts the calls too
     * @param attempts {@code recordAttempts}
     * @param maxAttempts the retry's {@code maxAttempts}, which decides the attempt labels
     */
    static @Nullable RetryCounters of(boolean count, boolean time, boolean attempts, int maxAttempts) {
        return count || time || attempts ? new RetryCounters(count, time, attempts, maxAttempts) : null;
    }

    /**
     * A call returned the result of attempt {@code failed + 1}.
     *
     * @param failed attempts that failed before it
     * @param start when the call started
     * @param attemptStart when the attempt started; {@code 0} to leave the attempt out (code that does not pass it)
     * @param clock the registry's clock, read once, and only with {@code recordLatency}
     */
    void succeeded(int failed, long start, long attemptStart, LongSupplier clock) {
        long now = clocked ? clock.getAsLong() : 0L;
        CallCounters counters = calls;
        if (counters != null) {
            counters.recordAt(failed == 0 ? CallCounters.RETRY_SUCCESS : CallCounters.RETRY_SUCCESS + 1, start, now);
        }
        AttemptCounters perAttempt = attempts;
        if (perAttempt != null && attemptStart != 0L) {
            perAttempt.record(failed + 1, AttemptCounters.SUCCESS, attemptStart, now);
        }
    }

    /**
     * A call ended with a failure after {@code attempts} attempts; the last one, unless {@code attemptStart} is
     * {@code 0}, is counted too.
     *
     * @param attempts attempts made, including the last one
     * @param failure what the last attempt threw, for its outcome; {@code null} when its result was rejected, or the
     *     classifier threw
     * @param start when the call started
     * @param attemptStart when the last attempt started; {@code 0} when it is not counted (it already was, or the code
     *     does not pass it)
     * @param clock the registry's clock, read once, and only when a duration needs it
     */
    void failed(int attempts, @Nullable Throwable failure, long start, long attemptStart, LongSupplier clock) {
        AttemptCounters perAttempt = this.attempts;
        boolean attempt = perAttempt != null && attemptStart != 0L;
        long now = clocked ? clock.getAsLong() : 0L;
        CallCounters counters = calls;
        if (counters != null) {
            counters.recordAt(attempts <= 1 ? CallCounters.RETRY_FAILURE : CallCounters.RETRY_FAILURE + 1, start, now);
        }
        if (attempt) {
            perAttempt.record(attempts, outcome(failure), attemptStart, now);
        }
    }

    /**
     * Attempt {@code attempt} failed, and the call goes on with a retry: counts the attempt alone.
     *
     * @param attempt the attempt's number, from 1
     * @param failure what it threw, for its outcome; {@code null} when its result was rejected
     * @param attemptStart when it started; {@code 0} to leave it out
     * @param clock the registry's clock, read only for {@code recordAttempts} with {@code recordLatency}
     */
    void retried(int attempt, @Nullable Throwable failure, long attemptStart, LongSupplier clock) {
        AttemptCounters perAttempt = attempts;
        if (perAttempt != null && attemptStart != 0L) {
            perAttempt.record(attempt, outcome(failure), attemptStart, timesAttempts ? clock.getAsLong() : 0L);
        }
    }

    private static int outcome(@Nullable Throwable failure) {
        return failure instanceof CallRejectedException ? AttemptCounters.REJECTED : AttemptCounters.FAILURE;
    }
}
