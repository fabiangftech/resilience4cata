package dev.resilience4cata;

import java.time.Duration;
import org.jspecify.annotations.Nullable;

/**
 * Thrown when a call takes longer than its {@code @Timeout}. The call was interrupted when its time
 * ran out; if it then threw (for example an {@code InterruptedException}), that exception is the cause.
 * The interrupt is cleared before this exception is thrown, so it does not leak into later work.
 */
public final class CallTimeoutException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final String id;
    private final Duration timeout;
    private final boolean cutByDeadline;

    /**
     * Creates the exception.
     *
     * @param id id of the timeout policy
     * @param timeout the timeout that was exceeded
     * @param cause what the call threw after it was interrupted, or {@code null} if it returned
     */
    public CallTimeoutException(String id, Duration timeout, @Nullable Throwable cause) {
        this(id, timeout, false, cause);
    }

    /**
     * Creates the exception, for a call whose time may have been cut by a {@link Deadline}.
     *
     * @param id id of the timeout policy
     * @param timeout the time the call had: the timeout, or what was left of the deadline when it started
     * @param cutByDeadline whether the deadline left less time than the timeout
     * @param cause what the call threw after it was interrupted, or {@code null} if it returned
     * @since 1.4.0
     */
    public CallTimeoutException(String id, Duration timeout, boolean cutByDeadline, @Nullable Throwable cause) {
        super("Call to '" + id + "' timed out after " + timeout + (cutByDeadline ? ", all that was left of its deadline" : ""),
                cause, false, false);
        this.id = id;
        this.timeout = timeout;
        this.cutByDeadline = cutByDeadline;
    }

    /** Returns the id of the timeout policy. */
    public String id() {
        return id;
    }

    /** Returns the time the call had: the timeout, or what was left of its {@link Deadline} if that was less. */
    public Duration timeout() {
        return timeout;
    }

    /**
     * Whether the call's {@link Deadline} left it less time than the timeout, so that the deadline, not the timeout,
     * ended it.
     *
     * @return {@code true} if the deadline cut the call's time
     * @since 1.4.0
     */
    public boolean cutByDeadline() {
        return cutByDeadline;
    }
}
