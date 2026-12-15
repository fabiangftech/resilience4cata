package dev.resilience4cata.event;

import java.time.Duration;
import org.jspecify.annotations.Nullable;

/** Events of a retry. A call that succeeds, at the first attempt or after retries, publishes nothing. */
public sealed interface RetryEvent extends ResilienceEvent {

    /**
     * An attempt failed and will be retried after {@code delay}.
     *
     * @param id the retry's id
     * @param nanoTime when the attempt failed
     * @param attempt the number of the attempt that failed, starting at 1
     * @param delay the wait before the next attempt, jitter included
     * @param failure what the attempt threw, or {@code null} if it returned a result that the method's
     *     classifier rejected
     */
    record Retrying(String id, long nanoTime, int attempt, Duration delay, @Nullable Throwable failure)
            implements RetryEvent {
    }

    /**
     * An attempt failed and will not be retried: the failure reaches the caller (or the fallback). Not
     * published when the retry is disabled ({@code enabled = false}).
     *
     * @param id the retry's id
     * @param nanoTime when the last attempt failed
     * @param attempts number of attempts made, including the last one
     * @param reason why no further attempt is made
     * @param failure what the last attempt threw; the classifier's exception for
     *     {@link Reason#CLASSIFIER_FAILED}; or {@code null} if the attempt returned a result that the
     *     method's classifier rejected (that result is then returned, or thrown inside a
     *     {@code ResultRejectedException} with {@code onExhaustedResult = THROW})
     */
    record GaveUp(String id, long nanoTime, int attempts, Reason reason, @Nullable Throwable failure)
            implements RetryEvent {
    }

    /**
     * Why a retry gave up. Constants may be added in minor versions: keep a {@code default} branch in a {@code
     * switch} over it.
     */
    enum Reason {
        /** {@code maxAttempts} attempts were made. */
        MAX_ATTEMPTS,
        /** Another attempt would end after {@code maxDuration}. */
        MAX_DURATION,
        /**
         * The failure is not retryable: not in {@code retryOn}, in {@code abortOn}, or a
         * {@code CallNotPermittedException} from an open circuit breaker.
         */
        NOT_RETRYABLE,
        /** The thread was interrupted. */
        INTERRUPTED,
        /**
         * The method's classifier threw while classifying the attempt: its exception (the event's
         * {@code failure}) fails the call.
         */
        CLASSIFIER_FAILED,
        /**
         * The instance's retry budget is exhausted: retries in the last {@code budgetWindow} already reached
         * {@code budgetMinRetriesPerSecond} per second plus {@code budgetPercent} of the calls.
         */
        BUDGET_EXHAUSTED,
        /**
         * The call's {@link dev.resilience4cata.Deadline} would have passed by the end of the delay before the next
         * attempt, so that attempt could not have had any time.
         *
         * @since 1.5.0
         */
        DEADLINE
    }
}
