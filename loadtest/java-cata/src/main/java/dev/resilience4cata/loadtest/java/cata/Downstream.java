package dev.resilience4cata.loadtest.java.cata;

import dev.resilience4cata.CallTimeoutException;
import dev.resilience4cata.annotation.Backoff;
import dev.resilience4cata.annotation.Bulkhead;
import dev.resilience4cata.annotation.CircuitBreaker;
import dev.resilience4cata.annotation.Jitter;
import dev.resilience4cata.annotation.Retry;
import dev.resilience4cata.annotation.Timeout;
import dev.resilience4cata.annotation.WindowType;
import dev.resilience4cata.loadtest.common.DownstreamException;
import dev.resilience4cata.loadtest.common.Settings;

/**
 * The downstream call with the four policies of every variant ({@link Settings}), in resilience4cata's default order:
 * retry, circuit breaker, timeout, bulkhead. The timeout interrupts the calling thread, which cancels the HttpClient
 * exchange. A call rejected by the breaker is never retried; one rejected by the bulkhead is not either, as
 * {@code retryOn} does not list it; neither rejection is recorded by the breaker.
 */
@FunctionalInterface
public interface Downstream {

    /**
     * Calls the stub.
     *
     * @return the response body
     * @throws InterruptedException if the call is interrupted
     */
    @Retry(maxAttempts = Settings.MAX_ATTEMPTS, delay = Settings.RETRY_DELAY, backoff = Backoff.FIXED, jitter = Jitter.NONE,
            retryOn = {DownstreamException.class, CallTimeoutException.class})
    @CircuitBreaker(windowType = WindowType.COUNT, windowSize = Settings.WINDOW_SIZE, minimumCalls = Settings.MINIMUM_CALLS,
            failureRateThreshold = Settings.FAILURE_RATE, waitInOpen = Settings.WAIT_IN_OPEN, halfOpenCalls = Settings.HALF_OPEN_CALLS)
    @Timeout(Settings.TIMEOUT)
    @Bulkhead(maxConcurrent = Settings.MAX_CONCURRENT, maxWait = "0ms")
    String call() throws InterruptedException;
}
