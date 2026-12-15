package dev.resilience4cata;

/**
 * Thrown when a protected call starts after its {@link Deadline} has passed: the timeout layer fails it at once,
 * without calling the method. Like the rejections by a local limit, it is never recorded by a circuit breaker (the
 * caller ran out of time; the dependency did not fail), and each timeout reuses one preallocated instance without a
 * stack trace.
 *
 * @since 1.5.0
 */
public final class DeadlineExceededException extends CallRejectedException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates the exception for one timeout.
     *
     * @param id id of the timeout that rejected the call
     */
    public DeadlineExceededException(String id) {
        super("Deadline passed before the call to '" + id + "' started", id);
    }
}
