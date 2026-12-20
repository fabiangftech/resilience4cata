package dev.resilience4cata.loadtest.common;

/**
 * The status codes every service answers with, so that the load generator counts each outcome the same way for every
 * variant.
 */
public enum Outcome {
    /** The downstream call succeeded (possibly after retries). */
    OK(200),
    /** The downstream call failed, after the retries if any. */
    FAILED(502),
    /** A policy rejected the call without calling downstream: open circuit breaker or full bulkhead. */
    REJECTED(503),
    /** The last attempt timed out. */
    TIMED_OUT(504),
    /** Anything else: a bug in the service. */
    ERROR(500);

    private final int status;

    Outcome(int status) {
        this.status = status;
    }

    /**
     * The HTTP status.
     *
     * @return the status code
     */
    public int status() {
        return status;
    }

    /**
     * The outcome of a failed call whose exception is not a library's: {@link #FAILED} for a
     * {@link DownstreamException}, else {@link #ERROR}. Each service checks its library's exceptions first.
     *
     * @param failure the exception
     * @return the outcome
     */
    public static Outcome ofOther(Throwable failure) {
        return failure instanceof DownstreamException ? FAILED : ERROR;
    }
}
