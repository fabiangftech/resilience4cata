package dev.resilience4cata.loadtest.common;

import java.io.Serial;

/**
 * The downstream call failed: the stub answered with an error status, or the exchange failed (connection error, the
 * client's own timeout). Every variant retries it and its circuit breaker records it. Without a stack trace, for
 * every variant alike: the failure path should measure the policies, not stack walking.
 */
public final class DownstreamException extends RuntimeException {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * Creates the exception.
     *
     * @param message what failed
     * @param cause the exchange's exception, or {@code null}
     */
    public DownstreamException(String message, Throwable cause) {
        super(message, cause, false, false);
    }
}
