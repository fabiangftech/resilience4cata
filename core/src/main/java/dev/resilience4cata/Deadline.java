package dev.resilience4cata;

import dev.resilience4cata.internal.Deadlines;
import java.time.Duration;
import java.util.Objects;
import java.util.function.LongSupplier;
import org.jspecify.annotations.Nullable;

/**
 * A point in time by which a piece of work must be done, carried into every protected call made inside it, so that
 * a protected call nested in another gets only the time that is left.
 *
 * <pre>{@code
 * // The client allows 800 ms (a header such as X-Request-Timeout: 800)
 * Deadline.after(Duration.ofMillis(800)).run(() -> orders.place(request));
 * }</pre>
 *
 * <p>Inside {@link #run} or {@link #call}, the policies of every protected call honor it:
 * <ul>
 *   <li>a timeout waits the smaller of its own value and the time left, and a call that starts with no time left
 *       fails at once with {@link DeadlineExceededException}, without calling the method;</li>
 *   <li>a retry or a hedge starts no further attempt when no time would be left once its delay has passed (the
 *       retry gives up with the last failure, {@link dev.resilience4cata.event.RetryEvent.Reason#DEADLINE});</li>
 *   <li>a rate limiter or a bulkhead waits at most the time left, then rejects the call as it would after
 *       {@code maxWait}.</li>
 * </ul>
 * A deadline stops nothing by itself: a method with no timeout runs on past it. The fallback runs with the caller's
 * deadline, so a protected call made in the fallback after it has passed fails at once.
 *
 * <p>The deadline goes with the call into the work the library starts on other threads (asynchronous retries,
 * hedges, delayed starts), whether or not the registry has a {@link ContextPropagator}. Work that the method itself
 * hands to an executor of its own does not get it; pass {@link #remaining()} along, for example as the client's
 * timeout.
 *
 * <p>Deadlines nest: inside another deadline, the one that passes first applies. Each deadline reads its own clock:
 * {@link System#nanoTime()}, or the {@link Ticker} it was given (a {@code ManualClock} in tests).
 *
 * <p>Until a deadline is first used in the JVM, the policies do no more per call than read one static field; then,
 * one thread-local read per call in the policies that honor deadlines, and one clock read in those whose call has
 * one ({@code docs/en/benchmarks.md}).
 *
 * @since 1.4.0
 */
public final class Deadline {

    private static final LongSupplier SYSTEM = System::nanoTime;

    private final Deadlines.Expiry expiry;

    private Deadline(LongSupplier clock, Duration timeout) {
        long nanos = saturatedNanos(Objects.requireNonNull(timeout, "timeout"));
        // May wrap around, as nanoTime values may: only the difference with a later reading is used, which stays exact.
        this.expiry = new Deadlines.Expiry(clock, clock.getAsLong() + nanos, this);
    }

    /** A deadline that a policy opened ({@code @Timeout(total = ...)}), as {@link #current()} returns it. */
    private Deadline(Deadlines.Expiry expiry) {
        this.expiry = expiry;
    }

    private static long saturatedNanos(Duration timeout) {
        if (timeout.isNegative()) {
            return 0L;
        }
        try {
            return timeout.toNanos();
        } catch (ArithmeticException tooLong) {
            return Long.MAX_VALUE;
        }
    }

    /**
     * A deadline {@code timeout} from now, on {@link System#nanoTime()}.
     *
     * @param timeout the time allowed; zero or negative for a deadline that has already passed
     * @return the deadline
     */
    public static Deadline after(Duration timeout) {
        return new Deadline(SYSTEM, timeout);
    }

    /**
     * A deadline {@code timeout} from now, on {@code ticker}: for tests, with the registry's {@code ManualClock}.
     *
     * @param timeout the time allowed; zero or negative for a deadline that has already passed
     * @param ticker the clock to read
     * @return the deadline
     */
    public static Deadline after(Duration timeout, Ticker ticker) {
        Objects.requireNonNull(ticker, "ticker");
        return new Deadline(ticker::read, timeout);
    }

    /**
     * The deadline that applies on the current thread: inside {@link #run} or {@link #call}, in a call to a method with
     * {@code @Timeout(total = ...)}, or in work the library started for a call made there.
     *
     * @return the deadline, or {@code null} for none
     */
    public static @Nullable Deadline current() {
        Deadlines.Expiry current = Deadlines.current();
        if (current == null) {
            return null;
        }
        return current.owner() instanceof Deadline deadline ? deadline : new Deadline(current);
    }

    /**
     * The time left: {@link Duration#ZERO} once the deadline has passed.
     *
     * @return the time left, never negative
     */
    public Duration remaining() {
        long left = expiry.remainingNanos();
        return left > 0 ? Duration.ofNanos(left) : Duration.ZERO;
    }

    /**
     * Whether the deadline has passed.
     *
     * @return {@code true} if no time is left
     */
    public boolean expired() {
        return expiry.remainingNanos() <= 0;
    }

    /**
     * Runs {@code task} with this deadline, or with the current one if that passes first. The current thread's
     * deadline is put back when {@code task} returns or throws.
     *
     * @param task the work
     */
    public void run(Runnable task) {
        Objects.requireNonNull(task, "task");
        Deadlines.Expiry previous = Deadlines.install(Deadlines.nearest(expiry));
        try {
            task.run();
        } finally {
            Deadlines.restore(previous);
        }
    }

    /**
     * Runs {@code task} with this deadline, or with the current one if that passes first, and returns its result.
     * The current thread's deadline is put back when {@code task} returns or throws.
     *
     * @param task the work; it may throw a checked exception, such as a servlet filter's
     * @param <T> the result type
     * @param <X> what {@code task} may throw
     * @return what {@code task} returned
     * @throws X what {@code task} threw
     */
    public <T extends @Nullable Object, X extends Throwable> T call(Task<T, X> task) throws X {
        Objects.requireNonNull(task, "task");
        Deadlines.Expiry previous = Deadlines.install(Deadlines.nearest(expiry));
        try {
            return task.call();
        } finally {
            Deadlines.restore(previous);
        }
    }

    @Override
    public String toString() {
        return "Deadline[remaining=" + remaining() + "]";
    }

    /**
     * Work run by {@link #call}: like {@link java.util.concurrent.Callable}, with the exception type as a parameter
     * so that a checked exception such as {@code IOException} passes through unchanged.
     *
     * @param <T> the result type
     * @param <X> what it may throw
     * @since 1.4.0
     */
    @FunctionalInterface
    public interface Task<T extends @Nullable Object, X extends Throwable> {

        /**
         * Does the work.
         *
         * @return the result
         * @throws X if the work fails
         */
        T call() throws X;
    }
}
