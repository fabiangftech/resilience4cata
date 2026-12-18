package dev.resilience4cata.loadtest.micronaut.cata;

import dev.resilience4cata.CallTimeoutException;
import dev.resilience4cata.annotation.Backoff;
import dev.resilience4cata.annotation.Bulkhead;
import dev.resilience4cata.annotation.CircuitBreaker;
import dev.resilience4cata.annotation.Jitter;
import dev.resilience4cata.annotation.Retry;
import dev.resilience4cata.annotation.Timeout;
import dev.resilience4cata.annotation.WindowType;
import dev.resilience4cata.loadtest.common.DownstreamClient;
import dev.resilience4cata.loadtest.common.DownstreamException;
import dev.resilience4cata.loadtest.common.Settings;
import jakarta.inject.Singleton;

/**
 * The downstream call with the four policies of every variant ({@link Settings}), on an annotated class: its generated
 * subclass is the Micronaut bean ({@code -Ar4c.inject=micronaut}), so no interceptor runs on the call. Same
 * annotations as the plain Java service's interface; no fairness adjustment.
 */
@Singleton
public class DownstreamCalls {

    private final DownstreamClient client = DownstreamClient.fromEnvironment();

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
    public String call() throws InterruptedException {
        return client.call();
    }
}
