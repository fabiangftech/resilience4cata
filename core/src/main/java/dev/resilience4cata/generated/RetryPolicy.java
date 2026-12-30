package dev.resilience4cata.generated;

import dev.resilience4cata.CallNotPermittedException;
import dev.resilience4cata.Classifier;
import dev.resilience4cata.ResultRejectedException;
import dev.resilience4cata.RetryConfig;
import dev.resilience4cata.RetrySnapshot;
import dev.resilience4cata.event.RetryEvent;
import dev.resilience4cata.internal.Deadlines;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.BiConsumer;
import java.util.function.LongSupplier;
import java.util.random.RandomGenerator;
import org.jspecify.annotations.Nullable;

/**
 * Retry decisions for generated code. Allocation-free on the success path: generated code keeps the
 * attempt count in a local variable and calls this class only to start and after a failure.
 *
 * <pre>{@code
 * long start = retry.start();
 * long attemptStart = start;
 * int attempts = 0;
 * while (true) {
 *     try {
 *         T value = delegate.call();
 *         if (start != 0L) {
 *             retry.onSuccess(attempts, start, attemptStart);
 *         }
 *         return value;
 *     } catch (Throwable e) {
 *         long delay = retry.onFailure(++attempts, e, start, attemptStart);
 *         if (delay < 0 || (attemptStart = retry.pause(delay, attempts, start)) == 0L) throw e;
 *     }
 * }
 * }</pre>
 *
 * <p>With a retry budget ({@link RetryConfig#hasBudget()}), {@link #start()} also counts the call in the
 * instance's {@link RetryBudget}, and a retry that every other rule allows is still refused when the
 * budget is exhausted ({@link RetryEvent.Reason#BUDGET_EXHAUSTED}). Without one, {@code start()} reads one
 * field, as before budgets existed, and failures check one more {@code null} field.
 */
public final class RetryPolicy implements dev.resilience4cata.RetryHandle {

    /** Returned by {@link #onFailure} when the call must not be retried. */
    public static final long NO_RETRY = -1L;

    private final String id;
    private final RetryConfig config;
    private final boolean enabled;
    private final int maxAttempts;
    private final long delayNanos;
    private final boolean exponential;
    private final double multiplier;
    private final long maxDelayNanos;
    private final RetryConfig.Jitter jitter;
    private final long maxDurationNanos;
    /** {@code maxDuration} or a budget is set: {@link #start()} has work to do. One field, read on every call. */
    private final boolean startsSlow;
    /**
     * What {@link #startSlow()} returns without reading the clock: {@code 1} while calls are counted, {@code 0}
     * otherwise; {@code -1} when it must read the clock ({@code maxDuration} or {@code recordLatency}). One field,
     * so that a retry with a budget reads no more than it did before call counts existed.
     */
    private final long idleStart;
    /** {@code null} without a retry budget; read only by {@link #startSlow()}, after failures and by snapshots. */
    private final @Nullable RetryBudget budget;
    // One ClassValue per policy, as before classifiers: every extra ClassValue on the same exception class
    // shares that class's small lookup cache, and collisions there made failure paths contend under load.
    private final Classification verdicts;
    private final LongSupplier ticker;
    private final Sleeper sleeper;
    private final @Nullable RandomGenerator random;
    private final PolicyEnvironment environment;
    private final @Nullable EventSink<RetryEvent.Retrying> retrying;
    private final @Nullable EventSink<RetryEvent.GaveUp> gaveUp;
    /**
     * {@code null} unless {@code recordCalls}, {@code recordLatency} or {@code recordAttempts} is on: one field, so
     * that a retry that records nothing checks one {@code null} per call, as before attempts were counted.
     */
    private final @Nullable RetryCounters counters;

    /**
     * Creates a policy from a resolved configuration, with the production environment.
     *
     * @param config the configuration
     */
    RetryPolicy(RetryConfig config) {
        this("retry", config, PolicyEnvironment.DEFAULT);
    }

    RetryPolicy(RetryConfig config, LongSupplier ticker, Sleeper sleeper) {
        this("retry", config, PolicyEnvironment.forTest(ticker, sleeper));
    }

    /**
     * Creates a policy from a resolved configuration.
     *
     * @param id the policy's id
     * @param config the configuration
     * @param environment the clock, sleeper, random generator and timers to use
     */
    @dev.resilience4cata.annotation.Internal
    public RetryPolicy(String id, RetryConfig config, PolicyEnvironment environment) {
        this.id = id;
        this.config = config;
        this.enabled = config.enabled();
        this.maxAttempts = config.maxAttempts();
        this.delayNanos = config.delay().toNanos();
        this.exponential = config.backoff() == RetryConfig.Backoff.EXPONENTIAL;
        this.multiplier = config.multiplier();
        this.maxDelayNanos = config.maxDelay().toNanos();
        this.jitter = config.jitter();
        this.maxDurationNanos = config.maxDuration().toNanos();
        this.budget = config.enabled() && config.hasBudget() ? new RetryBudget(config, environment.ticker.getAsLong()) : null;
        this.counters = RetryCounters.of(config.recordCalls(), config.recordLatency(), config.recordAttempts(),
                config.maxAttempts());
        this.startsSlow = maxDurationNanos > 0 || budget != null || counters != null;
        this.idleStart = idleStart(maxDurationNanos > 0 || config.recordLatency(), counters != null);
        this.verdicts = new Classification(config.retryOn(), config.abortOn());
        this.ticker = environment.ticker;
        this.sleeper = environment.sleeper;
        this.random = environment.random;
        this.environment = environment;
        this.retrying = environment.events.sink(RetryEvent.Retrying.class, id);
        this.gaveUp = environment.events.sink(RetryEvent.GaveUp.class, id);
    }

    @Override
    public String id() {
        return id;
    }

    @Override
    public RetryConfig config() {
        return config;
    }

    @Override
    public RetrySnapshot snapshot() {
        return new RetrySnapshot(id, config, budgetSnapshot());
    }

    @Override
    public dev.resilience4cata.@Nullable CallStats callStats() {
        RetryCounters recorded = counters;
        return recorded != null ? recorded.calls : null;
    }

    @Override
    public dev.resilience4cata.@Nullable AttemptStats attemptStats() {
        RetryCounters recorded = counters;
        return recorded != null ? recorded.attempts : null;
    }

    /**
     * Called once before the first attempt. Counts the call in the retry budget, if there is one.
     *
     * @return a start timestamp to pass to {@link #onFailure} and {@link #onSuccess}; reads the clock only if
     *     {@code maxDuration} or {@code recordLatency} is set. Never {@code 0} while calls or attempts are counted (a
     *     clock that reads exactly {@code 0} gives {@code 1}), so that generated code calls {@link #onSuccess} only
     *     when the value is not {@code 0}: a register test, with no field read, when nothing is counted. It is also
     *     the start of the first attempt
     */
    public long start() {
        return startsSlow ? startSlow() : 0L;
    }

    private long startSlow() {
        RetryBudget retryBudget = this.budget;
        if (retryBudget != null) {
            retryBudget.onCall();
        }
        long idle = idleStart;
        return idle >= 0 ? idle : clockStart();
    }

    private static long idleStart(boolean readsClock, boolean counts) {
        if (readsClock) {
            return -1L;
        }
        return counts ? 1L : 0L;
    }

    private long clockStart() {
        long now = ticker.getAsLong();
        return now == 0L && counters != null ? 1L : now; // never 0 while calls or attempts are counted
    }

    /**
     * Called when an attempt succeeded (or its result was accepted) and the call returns it. Counts the call for
     * {@code recordCalls} and the attempt for {@code recordAttempts}, with one clock read for both under
     * {@code recordLatency}; does nothing when they are off. Generated code of level 3 and later calls it when
     * {@code start} is not {@code 0}; older generated code does not, so its successes are not counted.
     *
     * @param attempts attempts that failed before this one: {@code 0} when the first attempt succeeded
     * @param start the value returned by {@link #start()}
     * @param attemptStart when this attempt started: {@code start} for the first one, then the value returned by
     *     {@link #pause(long, int, long)}
     * @since 1.4.0
     */
    public void onSuccess(int attempts, long start, long attemptStart) {
        RetryCounters recorded = counters;
        if (recorded != null) {
            recorded.succeeded(attempts, start, attemptStart, ticker);
        }
    }

    /** Counts a call that ended with a failure after {@code attempts} attempts, for {@code recordCalls}; no attempt. */
    private void failed(int attempts, long start) {
        failed(attempts, null, start, 0L);
    }

    /**
     * Counts a call that ended with a failure after {@code attempts} attempts, for {@code recordCalls}, and its last
     * attempt for {@code recordAttempts} unless {@code attemptStart} is {@code 0}.
     */
    private void failed(int attempts, @Nullable Throwable failure, long start, long attemptStart) {
        RetryCounters recorded = counters;
        if (recorded != null) {
            recorded.failed(attempts, failure, start, attemptStart, ticker);
        }
    }

    /** The budget's current window, for snapshots; {@code null} without a budget. Off the call path. */
    @dev.resilience4cata.annotation.Internal
    public RetrySnapshot.@Nullable Budget budgetSnapshot() {
        RetryBudget retryBudget = this.budget;
        return retryBudget != null ? retryBudget.snapshot(ticker.getAsLong()) : null;
    }

    /**
     * Decides whether to retry after a failure. Called by code generated before 1.4.0, which does not pass the
     * attempt's start: the attempt is not counted for {@code recordAttempts}.
     *
     * @param attempts attempts made so far, including the one that just failed
     * @param failure the exception thrown by the attempt
     * @param start the value returned by {@link #start()}
     * @return the delay in nanoseconds before the next attempt, or {@link #NO_RETRY}
     */
    public long onFailure(int attempts, Throwable failure, long start) {
        return onFailure(attempts, failure, start, 0L, Deadlines.current());
    }

    /**
     * Decides whether to retry after a failure, and counts the attempt for {@code recordAttempts}: {@code rejected}
     * when it threw a {@link dev.resilience4cata.CallRejectedException}, {@code failure} otherwise.
     *
     * @param attempts attempts made so far, including the one that just failed
     * @param failure the exception thrown by the attempt
     * @param start the value returned by {@link #start()}
     * @param attemptStart when the attempt started: {@code start} for the first one, then the value returned by
     *     {@link #pause(long, int, long)}
     * @return the delay in nanoseconds before the next attempt, or {@link #NO_RETRY}
     * @since 1.4.0
     */
    public long onFailure(int attempts, Throwable failure, long start, long attemptStart) {
        return onFailure(attempts, failure, start, attemptStart, Deadlines.current());
    }

    /**
     * {@link #onFailure(int, Throwable, long, long)} with the call's deadline: for asynchronous calls, off the caller's
     * thread. {@code attemptStart} is {@code 0} for the public method of code generated before 1.4.0, which counts no
     * attempt: attempts are recorded only where the caller passes their start, never where the old path ends up.
     */
    long onFailure(int attempts, Throwable failure, long start, long attemptStart, Deadlines.@Nullable Expiry deadline) {
        return decide(attempts, failure, start, attemptStart, verdicts.get(failure.getClass()) == Verdict.RETRY, deadline);
    }

    /**
     * Decides whether to retry after a failure, for a method with a {@link Classifier}: the
     * classifier's verdict replaces {@code retryOn}, while {@code abortOn} and the implicit abort on
     * {@link CallNotPermittedException} still win over it. Only a {@link Classifier.Outcome#FAILURE FAILURE}
     * verdict is retried.
     *
     * @param attempts attempts made so far, including the one that just failed
     * @param failure the exception thrown by the attempt
     * @param start the value returned by {@link #start()}
     * @param outcome what the method's classifier returned for {@code failure}
     * @return the delay in nanoseconds before the next attempt, or {@link #NO_RETRY}
     */
    public long onFailure(int attempts, Throwable failure, long start, Classifier.Outcome outcome) {
        return onFailure(attempts, failure, start, 0L, outcome, Deadlines.current());
    }

    /**
     * As {@link #onFailure(int, Throwable, long, Classifier.Outcome)}, and counts the attempt for
     * {@code recordAttempts}, as {@link #onFailure(int, Throwable, long, long)} does.
     *
     * @param attempts attempts made so far, including the one that just failed
     * @param failure the exception thrown by the attempt
     * @param start the value returned by {@link #start()}
     * @param attemptStart when the attempt started: {@code start} for the first one, then the value returned by
     *     {@link #pause(long, int, long)}
     * @param outcome what the method's classifier returned for {@code failure}
     * @return the delay in nanoseconds before the next attempt, or {@link #NO_RETRY}
     * @since 1.4.0
     */
    public long onFailure(int attempts, Throwable failure, long start, long attemptStart, Classifier.Outcome outcome) {
        return onFailure(attempts, failure, start, attemptStart, outcome, Deadlines.current());
    }

    /** As {@link #onFailure(int, Throwable, long, long, Classifier.Outcome)}, with the call's deadline. */
    long onFailure(int attempts, Throwable failure, long start, long attemptStart, Classifier.Outcome outcome,
            Deadlines.@Nullable Expiry deadline) {
        // With a classifier only abortOn counts: its verdict replaces retryOn. decide adds the open-breaker abort.
        return decide(attempts, failure, start, attemptStart,
                outcome == Classifier.Outcome.FAILURE && verdicts.get(failure.getClass()) != Verdict.ABORT, deadline);
    }

    /**
     * Decides whether to retry after an attempt returned a result that the method's classifier
     * classified as {@link Classifier.Outcome#FAILURE FAILURE}. When this returns {@link #NO_RETRY},
     * the caller returns that last result, or throws {@link #rejected} for {@code onExhaustedResult = THROW}.
     *
     * @param attempts attempts made so far, including the one whose result was rejected
     * @param start the value returned by {@link #start()}
     * @return the delay in nanoseconds before the next attempt, or {@link #NO_RETRY}
     */
    public long onFailedResult(int attempts, long start) {
        return onFailedResult(attempts, start, 0L, Deadlines.current());
    }

    /**
     * As {@link #onFailedResult(int, long)}, and counts the attempt as a {@code failure} for {@code recordAttempts}.
     *
     * @param attempts attempts made so far, including the one whose result was rejected
     * @param start the value returned by {@link #start()}
     * @param attemptStart when the attempt started: {@code start} for the first one, then the value returned by
     *     {@link #pause(long, int, long)}
     * @return the delay in nanoseconds before the next attempt, or {@link #NO_RETRY}
     * @since 1.4.0
     */
    public long onFailedResult(int attempts, long start, long attemptStart) {
        return onFailedResult(attempts, start, attemptStart, Deadlines.current());
    }

    /** As {@link #onFailedResult(int, long, long)}, with the call's deadline. */
    long onFailedResult(int attempts, long start, long attemptStart, Deadlines.@Nullable Expiry deadline) {
        return decide(attempts, null, start, attemptStart, true, deadline);
    }

    /**
     * Called when the method's classifier threw while classifying an attempt: the retries end, and the
     * classifier's exception fails the call (or goes to the fallback). Publishes
     * {@link RetryEvent.GaveUp} with {@link RetryEvent.Reason#CLASSIFIER_FAILED} if someone listens.
     *
     * @param attempts attempts made so far, including the one being classified
     * @param failure what the classifier threw
     */
    public void onClassifierFailure(int attempts, Throwable failure) {
        onClassifierFailure(attempts, failure, 0L, 0L, false);
    }

    /**
     * Same as {@link #onClassifierFailure(int, Throwable)}, and counts the call as failed for {@code recordCalls}, and
     * the attempt being classified as a {@code failure} for {@code recordAttempts}.
     *
     * @param attempts attempts made so far, including the one being classified
     * @param failure what the classifier threw
     * @param start the value returned by {@link #start()}
     * @param attemptStart when the attempt being classified started: {@code start} for the first one, then the value
     *     returned by {@link #pause(long, int, long)}
     * @since 1.4.0
     */
    public void onClassifierFailure(int attempts, Throwable failure, long start, long attemptStart) {
        onClassifierFailure(attempts, failure, start, attemptStart, true);
    }

    private void onClassifierFailure(int attempts, Throwable failure, long start, long attemptStart, boolean counted) {
        if (counted) {
            failed(attempts, null, start, attemptStart); // the classifier's failure is the attempt's: never rejected
        }
        EventSink<RetryEvent.GaveUp> sink = gaveUp;
        if (sink != null && enabled) {
            sink.publish(new RetryEvent.GaveUp(id, ticker.getAsLong(), attempts, RetryEvent.Reason.CLASSIFIER_FAILED,
                    failure));
        }
    }

    /**
     * Creates the exception that generated code throws, for {@code onExhaustedResult = THROW}, when
     * {@link #onFailedResult} gives up on a rejected result.
     *
     * @param result the rejected result; {@code null} for a {@code void} method
     * @param attempts attempts made, including the last one
     * @return the exception to throw (or to give to the fallback)
     */
    public ResultRejectedException rejected(@Nullable Object result, int attempts) {
        return new ResultRejectedException(id, result, attempts);
    }

    /**
     * The one place where every retry decision is made. {@code failure} is null for a rejected result;
     * {@code retryable} is what the exception lists or the classifier said. A call rejected by a circuit
     * breaker ({@link CallNotPermittedException}) is never retried, whatever the lists or the classifier
     * say: retrying would only be rejected again. That abort is implicit, not an entry of {@code abortOn},
     * so a user's {@code abortOn} cannot drop it. The retry budget is asked last, so that only a retry
     * that is about to happen takes from it.
     */
    private long decide(int attempts, @Nullable Throwable failure, long start, long attemptStart, boolean retryable,
            Deadlines.@Nullable Expiry deadline) {
        if (!enabled) {
            return noRetry(attempts, failure, start, attemptStart);
        }
        // Same order of checks as without events; the reason is only worked out when someone listens.
        if (attempts >= maxAttempts || failure instanceof InterruptedException
                || Thread.currentThread().isInterrupted() || !retryable
                || failure instanceof CallNotPermittedException) {
            if (gaveUp != null) {
                publishGaveUp(attempts, failure);
            }
            return noRetry(attempts, failure, start, attemptStart);
        }
        long delay = withJitter(baseDelay(attempts));
        // Compared this way round because elapsed + delay can overflow when the delay is close to Long.MAX_VALUE.
        if (maxDurationNanos > 0 && delay > maxDurationNanos - (ticker.getAsLong() - start)) {
            EventSink<RetryEvent.GaveUp> sink = gaveUp;
            if (sink != null) {
                sink.publish(new RetryEvent.GaveUp(id, ticker.getAsLong(), attempts, RetryEvent.Reason.MAX_DURATION, failure));
            }
            return noRetry(attempts, failure, start, attemptStart);
        }
        // No time would be left for the next attempt once the delay has passed.
        if (deadline != null && delay >= deadline.remainingNanos()) {
            return deadlinePassed(attempts, failure, start, attemptStart);
        }
        RetryBudget retryBudget = this.budget;
        if (retryBudget != null && !retryBudget.tryAcquire(ticker.getAsLong())) {
            return budgetExhausted(attempts, failure, start, attemptStart);
        }
        if (counters != null) {
            retried(attempts, failure, attemptStart);
        }
        EventSink<RetryEvent.Retrying> sink = retrying;
        if (sink != null) {
            sink.publish(new RetryEvent.Retrying(id, ticker.getAsLong(), attempts, Duration.ofNanos(delay), failure));
        }
        return delay;
    }

    /** Counts the failed call and its last attempt (see {@link #failed(int, Throwable, long, long)}): no retry. */
    private long noRetry(int attempts, @Nullable Throwable failure, long start, long attemptStart) {
        failed(attempts, failure, start, attemptStart);
        return NO_RETRY;
    }

    /** Counts an attempt that is retried, for {@code recordAttempts}. */
    private void retried(int attempts, @Nullable Throwable failure, long attemptStart) {
        Objects.requireNonNull(counters).retried(attempts, failure, attemptStart, ticker);
    }

    private long budgetExhausted(int attempts, @Nullable Throwable failure, long start, long attemptStart) {
        failed(attempts, failure, start, attemptStart);
        EventSink<RetryEvent.GaveUp> sink = gaveUp;
        if (sink != null) {
            sink.publish(new RetryEvent.GaveUp(id, ticker.getAsLong(), attempts, RetryEvent.Reason.BUDGET_EXHAUSTED, failure));
        }
        return NO_RETRY;
    }

    private long deadlinePassed(int attempts, @Nullable Throwable failure, long start, long attemptStart) {
        failed(attempts, failure, start, attemptStart);
        EventSink<RetryEvent.GaveUp> sink = gaveUp;
        if (sink != null) {
            sink.publish(new RetryEvent.GaveUp(id, ticker.getAsLong(), attempts, RetryEvent.Reason.DEADLINE, failure));
        }
        return NO_RETRY;
    }

    private void publishGaveUp(int attempts, @Nullable Throwable failure) {
        RetryEvent.Reason reason;
        if (attempts >= maxAttempts) {
            reason = RetryEvent.Reason.MAX_ATTEMPTS;
        } else if (failure instanceof InterruptedException || Thread.currentThread().isInterrupted()) {
            reason = RetryEvent.Reason.INTERRUPTED;
        } else {
            reason = RetryEvent.Reason.NOT_RETRYABLE;
        }
        Objects.requireNonNull(gaveUp).publish(new RetryEvent.GaveUp(id, ticker.getAsLong(), attempts, reason, failure));
    }

    /**
     * Waits before the next attempt.
     *
     * @param delayNanos the value returned by {@link #onFailure}
     * @return {@code false} if the thread was interrupted; the interrupt flag is then set again and the
     *     caller must stop retrying
     */
    public boolean pause(long delayNanos) {
        if (delayNanos <= 0) {
            return true;
        }
        try {
            sleeper.sleep(delayNanos);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /**
     * Same as {@link #pause(long)}, and returns when the next attempt starts. When the wait is interrupted, which ends
     * the call, counts the call as failed for {@code recordCalls} (its last attempt was counted by
     * {@link #onFailure}).
     *
     * @param delayNanos the value returned by {@link #onFailure}
     * @param attempts attempts made so far
     * @param start the value returned by {@link #start()}
     * @return {@code 0} if the thread was interrupted: the interrupt flag is then set again and the caller must stop
     *     retrying. Otherwise the start of the next attempt, to pass to {@link #onSuccess} and {@link #onFailure}: the
     *     clock, read after the wait, for {@code recordAttempts} with {@code recordLatency} (never {@code 0}, as
     *     {@link #start()}); {@code 1} otherwise, with no clock read
     * @since 1.4.0
     */
    public long pause(long delayNanos, int attempts, long start) {
        // Small, as the 1.3 pause was, so that it inlines where the retry loop rarely waits
        return delayNanos > 0 || counters != null ? waitForNextAttempt(delayNanos, attempts, start) : 1L;
    }

    private long waitForNextAttempt(long delayNanos, int attempts, long start) {
        if (delayNanos > 0) {
            try {
                sleeper.sleep(delayNanos);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                failed(attempts, start);
                return 0L;
            }
        }
        return nextAttemptStart();
    }

    /** The start of an attempt after the first: the clock only when attempts are timed, {@code 1} otherwise. */
    private long nextAttemptStart() {
        RetryCounters recorded = counters;
        return recorded != null && recorded.timesAttempts ? clockStart() : 1L;
    }

    long baseDelay(int attempts) {
        return WorstCase.baseDelay(exponential, delayNanos, multiplier, maxDelayNanos, attempts);
    }

    private long withJitter(long delay) {
        if (delay <= 0) {
            return 0L;
        }
        if (jitter == RetryConfig.Jitter.NONE) {
            return delay;
        }
        RandomGenerator generator = random != null ? random : ThreadLocalRandom.current();
        return switch (jitter) {
            case NONE -> delay;
            // The bound is exclusive, and delay + 1 overflows for the longest delay: there, any non-negative long.
            case FULL -> delay == Long.MAX_VALUE ? generator.nextLong() >>> 1 : generator.nextLong(delay + 1);
            case EQUAL -> delay / 2 + generator.nextLong(delay - delay / 2 + 1);
        };
    }

    /** Sleeps for a number of nanoseconds. Replaced in tests. */
    @FunctionalInterface
    interface Sleeper {
        void sleep(long nanos) throws InterruptedException;

        /** For policies that never sleep. */
        Sleeper NONE = nanos -> {
            throw new UnsupportedOperationException("this policy does not sleep");
        };
    }

    /** What the exception lists say about one exception class. */
    private enum Verdict {
        /** In {@code retryOn} and not in {@code abortOn}. */
        RETRY,
        /** In neither list. */
        NOT_LISTED,
        /** In {@code abortOn}, which wins over {@code retryOn}. */
        ABORT
    }

    /** Caches the {@link Verdict} per exception class. */
    private static final class Classification extends ClassValue<Verdict> {
        private final List<Class<? extends Throwable>> retryOn;
        private final List<Class<? extends Throwable>> abortOn;

        Classification(List<Class<? extends Throwable>> retryOn, List<Class<? extends Throwable>> abortOn) {
            this.retryOn = retryOn;
            this.abortOn = abortOn;
        }

        @Override
        protected Verdict computeValue(Class<?> type) {
            for (Class<? extends Throwable> abort : abortOn) {
                if (abort.isAssignableFrom(type)) {
                    return Verdict.ABORT;
                }
            }
            for (Class<? extends Throwable> retry : retryOn) {
                if (retry.isAssignableFrom(type)) {
                    return Verdict.RETRY;
                }
            }
            return Verdict.NOT_LISTED;
        }
    }

    /**
     * Runs an asynchronous call with retries. A failed attempt is retried after the backoff delay
     * without blocking any thread: the next attempt starts on a new virtual thread. Cancelling the
     * returned future cancels the attempt in flight or the backoff, and ends the retries silently.
     *
     * @param call one attempt: the next layer
     * @param <T> the result type
     * @return a future that completes with the first successful attempt, or the last failure
     */
    public <T extends @Nullable Object> CompletableFuture<T> executeAsync(AsyncCall<T> call) {
        return executeAsync(call, null, null);
    }

    /**
     * Same as {@link #executeAsync(AsyncCall)}, and when the retries give up, runs the fallback with the
     * number of attempts made.
     *
     * @param call one attempt: the next layer
     * @param fallback decides which failures get the fallback; {@code null} for none
     * @param recovery the generated fallback; {@code null} for none
     * @param <T> the result type
     * @return a future that completes with the first successful attempt, the fallback's result, or the last failure
     */
    public <T extends @Nullable Object> CompletableFuture<T> executeAsync(AsyncCall<T> call,
            @Nullable FallbackPolicy fallback, @Nullable Recovery<T> recovery) {
        return startAsync(call, null, false, fallback, recovery);
    }

    /**
     * Same as {@link #executeAsync(AsyncCall, FallbackPolicy, Recovery)}, with a classifier that decides
     * which results and exceptions are retried (see {@link #onFailure(int, Throwable, long, Classifier.Outcome)}
     * and {@link #onFailedResult}). When the retries give up on a rejected result, the future completes
     * with that result. An exception thrown by the classifier ends the retries as the call's failure, after
     * {@link #onClassifierFailure}; so does one thrown by a breaker's classifier inside this retry, which
     * arrives wrapped in a {@link ClassifierFailure} (with or without a classifier here).
     *
     * @param call one attempt: the next layer
     * @param classifier the method's classifier
     * @param fallback decides which failures get the fallback; {@code null} for none
     * @param recovery the generated fallback; {@code null} for none
     * @param <T> the result type
     * @return a future that completes with the first accepted result, the last rejected result, the fallback's
     *     result, or the last failure
     */
    public <T extends @Nullable Object> CompletableFuture<T> executeAsync(AsyncCall<T> call, Classifier<? super T> classifier,
            @Nullable FallbackPolicy fallback, @Nullable Recovery<T> recovery) {
        return executeAsync(call, classifier, false, fallback, recovery);
    }

    /**
     * Same as {@link #executeAsync(AsyncCall, Classifier, FallbackPolicy, Recovery)}, and chooses what
     * happens when the retries give up on a rejected result.
     *
     * @param call one attempt: the next layer
     * @param classifier the method's classifier
     * @param throwOnExhaustedResult {@code true} for {@code onExhaustedResult = THROW}: the call fails with
     *     {@link #rejected a ResultRejectedException}, which goes to the fallback like any failure;
     *     {@code false} to complete with the last result
     * @param fallback decides which failures get the fallback; {@code null} for none
     * @param recovery the generated fallback; {@code null} for none
     * @param <T> the result type
     * @return a future that completes with the first accepted result, the last rejected result (or a
     *     {@link ResultRejectedException}), the fallback's result, or the last failure
     */
    public <T extends @Nullable Object> CompletableFuture<T> executeAsync(AsyncCall<T> call, Classifier<? super T> classifier,
            boolean throwOnExhaustedResult, @Nullable FallbackPolicy fallback, @Nullable Recovery<T> recovery) {
        return startAsync(call, classifier, throwOnExhaustedResult, fallback, recovery);
    }

    /**
     * The first attempt runs here. When it returns a stage that already succeeded and no classifier must look at
     * the value, the call is over: it is counted and a completed copy returned ({@link AsyncSupport#succeeded}), as
     * the other policies do, with no per-call state. Otherwise {@link AsyncAttempts} takes over. Before, it always
     * did, and whether it stayed off the heap depended on the JIT inlining the stage's {@code whenComplete}: on
     * two-core x86 machines some forks did not (56 B per call).
     */
    private <T extends @Nullable Object> CompletableFuture<T> startAsync(AsyncCall<T> call,
            @Nullable Classifier<? super T> classifier, boolean throwOnExhaustedResult, @Nullable FallbackPolicy fallback,
            @Nullable Recovery<T> recovery) {
        long start = start();
        // Before the first attempt, which may change it; the deadline only if the call goes on (CallContext).
        @Nullable Object context = environment.captureWithoutDeadline();
        CompletionStage<T> stage = AsyncSupport.call(call);
        if (classifier == null && AsyncSupport.succeeded(stage)) {
            onSuccess(0, start, start);
            return AsyncSupport.copy(stage);
        }
        LinkedFuture<T> result = new LinkedFuture<>();
        RetryCounters recorded = counters;
        AsyncAttempts<T> attempts = recorded != null && recorded.timesAttempts
                ? new TimedAsyncAttempts<>(this, call, classifier, throwOnExhaustedResult, fallback, recovery, result,
                        start, context)
                : new AsyncAttempts<>(this, call, classifier, throwOnExhaustedResult, fallback, recovery, result, start,
                        context);
        attempts.first(stage);
        return result;
    }

    /**
     * The state of one asynchronous call across its attempts. Each attempt completes before the next starts. Its size
     * does not depend on {@code recordAttempts}: only {@link TimedAsyncAttempts} keeps each attempt's start.
     */
    private static class AsyncAttempts<T> implements Runnable, BiConsumer<T, Throwable>, CallContext.Bound {
        private final RetryPolicy policy;
        private final AsyncCall<T> call;
        private final @Nullable Classifier<? super T> classifier;
        private final boolean throwOnExhaustedResult;
        private final @Nullable FallbackPolicy fallback;
        private final @Nullable Recovery<T> recovery;
        private final LinkedFuture<T> result;
        private final long start;
        /**
         * Captured on the caller's thread: a failed attempt's callback may run on another request's thread, whose
         * context the next attempt must not get ({@link CallContext}).
         */
        private final @Nullable Object context;
        private int attempts; // written by one attempt's callback before the next attempt is started

        // java:S107: one constructor call per async retried call; a parameter object would be one more allocation.
        @SuppressWarnings("java:S107")
        AsyncAttempts(RetryPolicy policy, AsyncCall<T> call, @Nullable Classifier<? super T> classifier,
                boolean throwOnExhaustedResult, @Nullable FallbackPolicy fallback, @Nullable Recovery<T> recovery, LinkedFuture<T> result,
                long start, @Nullable Object context) {
            this.policy = policy;
            this.call = call;
            this.classifier = classifier;
            this.throwOnExhaustedResult = throwOnExhaustedResult;
            this.fallback = fallback;
            this.recovery = recovery;
            this.result = result;
            this.start = start;
            this.context = CallContext.withDeadline(context); // the deadline only now that the call goes on
        }

        /** Takes the first attempt's stage, before the result is returned: nobody can have cancelled it yet. */
        void first(CompletionStage<T> stage) {
            result.linkFirst(stage);
            stage.whenComplete(this);
        }

        /**
         * Starts a later attempt, after the backoff, unless the caller cancelled the call. The attempt's
         * stage is linked to the result, so a cancel from now on cancels it.
         */
        @Override
        public void run() {
            if (result.cancelling()) {
                return; // cancelled during the backoff: no further attempt
            }
            CompletionStage<T> stage = AsyncSupport.call(call);
            result.link(stage);
            stage.whenComplete(this);
        }

        /**
         * Waits {@code delay} before the next attempt; a cancel meanwhile cancels the timer. The timer is
         * linked in place of the attempt that just failed only if that is still linked: with a short delay,
         * the next attempt may already have started (and linked its stage) on the timer's thread.
         */
        private void retryAfter(long delay) {
            Object failedAttempt = result.linked();
            result.replace(failedAttempt, policy.environment.later(delay, context, this));
        }

        /**
         * When the attempt in flight started, for {@code recordAttempts}: never {@code 0} while attempts are counted.
         * Untimed, any value but {@code 0} will do, and {@code start} is one then.
         */
        long attemptStart() {
            return start;
        }

        /**
         * The next attempt cannot have its context: the call ends with the failure, and no attempt starts, so none is
         * counted.
         */
        @Override
        public void contextFailed(Throwable failure) {
            policy.failed(attempts, start);
            result.fail(failure);
        }

        // java:S3776: the per-attempt callback, kept in one piece like the other per-call methods.
        // java:S1181: a classifier failure of any kind must end the retries through the future, not escape.
        @Override
        @SuppressWarnings({"java:S3776", "java:S1181"})
        public void accept(@Nullable T value, @Nullable Throwable failure) {
            Classifier<? super T> resultClassifier = this.classifier;
            if (failure == null && resultClassifier == null) {
                if (policy.counters != null) {
                    completeCounted(value);
                    return;
                }
                result.complete(value);
                return;
            }
            if (result.cancelling()) {
                return; // cancelled by the caller: nothing is retried, recorded, published or recovered
            }
            if (failure == null) {
                classifiedResult(value, resultClassifier);
                return;
            }
            Throwable cause = AsyncSupport.unwrap(failure);
            if (cause instanceof ClassifierFailure inner) {
                classifierFailed(Objects.requireNonNull(inner.getCause())); // the breaker's classifier threw
                return;
            }
            long delay;
            if (resultClassifier == null) {
                delay = policy.onFailure(++attempts, cause, start, attemptStart(), CallContext.deadline(context));
            } else {
                Classifier.Outcome outcome;
                try {
                    outcome = resultClassifier.classify(null, cause);
                } catch (Throwable classifierFailure) {
                    classifierFailed(classifierFailure);
                    return;
                }
                delay = policy.onFailure(++attempts, cause, start, attemptStart(), outcome, CallContext.deadline(context));
            }
            if (delay >= 0) {
                retryAfter(delay);
            } else {
                giveUp(cause, attempts);
            }
        }

        /**
         * An attempt returned a value, and the method has a classifier: accept it, retry, or give up. Kept out of
         * {@link #accept} so that the per-attempt callback stays small enough to inline.
         */
        @SuppressWarnings("java:S1181") // a classifier failure of any kind must end the retries through the future
        private void classifiedResult(@Nullable T value, Classifier<? super T> resultClassifier) {
            Classifier.Outcome outcome;
            try {
                outcome = resultClassifier.classify(value, null);
            } catch (Throwable classifierFailure) {
                classifierFailed(classifierFailure);
                return;
            }
            long delay = outcome == Classifier.Outcome.FAILURE
                    ? policy.onFailedResult(++attempts, start, attemptStart(), CallContext.deadline(context)) : NO_RETRY;
            if (delay >= 0) {
                retryAfter(delay);
            } else if (outcome == Classifier.Outcome.FAILURE && throwOnExhaustedResult) {
                giveUp(policy.rejected(value, attempts), attempts);
            } else if (outcome == Classifier.Outcome.FAILURE) {
                result.complete(value); // a rejected last result, counted by decide
            } else {
                completeCounted(value);
            }
        }

        /**
         * Counts the call and its last attempt, for {@code recordCalls} and {@code recordAttempts}, and completes with
         * an accepted value; out of the per-attempt path. Counted first, as the failures are, so that whoever sees the
         * result sees it counted. A result already cancelled is not counted.
         */
        private void completeCounted(@Nullable T value) {
            if (!result.isDone()) {
                policy.onSuccess(attempts, start, attemptStart());
            }
            result.complete(value);
        }

        /** The classifier (this retry's, or the breaker's inside it) threw: the retries end with its exception. */
        private void classifierFailed(Throwable classifierFailure) {
            policy.onClassifierFailure(++attempts, classifierFailure, start, attemptStart());
            giveUp(classifierFailure, attempts);
        }

        private void giveUp(Throwable cause, int attempts) {
            if (fallback != null && recovery != null) {
                fallback.recover(CallContext.deadline(context), cause, attempts, recovery, result);
            } else {
                result.fail(cause);
            }
        }
    }

    /**
     * {@link AsyncAttempts} for {@code recordAttempts} with {@code recordLatency}: keeps when the attempt in flight
     * started, so that the field costs nothing when attempts are not timed.
     */
    private static final class TimedAsyncAttempts<T> extends AsyncAttempts<T> {
        /** Written before each attempt starts, read by its callback, which the attempt's completion orders after it. */
        private long attemptStart;

        // java:S107: as AsyncAttempts.
        @SuppressWarnings("java:S107")
        TimedAsyncAttempts(RetryPolicy policy, AsyncCall<T> call, @Nullable Classifier<? super T> classifier,
                boolean throwOnExhaustedResult, @Nullable FallbackPolicy fallback, @Nullable Recovery<T> recovery,
                LinkedFuture<T> result, long start, @Nullable Object context) {
            super(policy, call, classifier, throwOnExhaustedResult, fallback, recovery, result, start, context);
            this.attemptStart = start;
        }

        @Override
        long attemptStart() {
            return attemptStart;
        }

        /** Reads the clock when a later attempt starts, after the backoff. */
        @Override
        public void run() {
            attemptStart = super.policy.clockStart();
            super.run();
        }
    }
}
