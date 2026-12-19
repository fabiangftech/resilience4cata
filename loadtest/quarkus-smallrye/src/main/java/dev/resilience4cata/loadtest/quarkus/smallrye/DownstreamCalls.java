package dev.resilience4cata.loadtest.quarkus.smallrye;

import dev.resilience4cata.loadtest.common.DownstreamClient;
import dev.resilience4cata.loadtest.common.DownstreamException;
import dev.resilience4cata.loadtest.common.Settings;
import jakarta.inject.Singleton;
import java.time.temporal.ChronoUnit;
import org.eclipse.microprofile.faulttolerance.Bulkhead;
import org.eclipse.microprofile.faulttolerance.CircuitBreaker;
import org.eclipse.microprofile.faulttolerance.Retry;
import org.eclipse.microprofile.faulttolerance.Timeout;
import org.eclipse.microprofile.faulttolerance.exceptions.BulkheadException;
import org.eclipse.microprofile.faulttolerance.exceptions.TimeoutException;

/**
 * The downstream call with SmallRye Fault Tolerance, Quarkus's own fault tolerance: a CDI interceptor applies the
 * MicroProfile annotations with the settings of every variant ({@link Settings}). Its order is fixed: retry, circuit
 * breaker, timeout, bulkhead, as for the other libraries. The synchronous timeout interrupts the calling thread, as
 * resilience4cata's does.
 *
 * <p>Fairness adjustments, also in the documentation:
 * <ul>
 *   <li>{@code maxRetries = 2} is 3 attempts, as for the others.</li>
 *   <li>The circuit breaker's window is the last {@code requestVolumeThreshold} calls, evaluated once it is full: the
 *       count window of 50 calls with 50 minimum calls of the others. In the half-open state it closes after
 *       {@code successThreshold} consecutive successes and opens again at the first failure, where the others
 *       evaluate the failure rate of their 5 probes.</li>
 *   <li>{@code skipOn = BulkheadException.class}: by default SmallRye records a bulkhead rejection as a failure,
 *       resilience4cata never does.</li>
 *   <li>The retry lists the exceptions it retries, as the others' {@code retryOn}.</li>
 * </ul>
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
    @Retry(maxRetries = Settings.MAX_RETRIES, delay = Settings.RETRY_DELAY_MS, delayUnit = ChronoUnit.MILLIS, jitter = 0,
            retryOn = {DownstreamException.class, TimeoutException.class})
    @CircuitBreaker(requestVolumeThreshold = Settings.WINDOW_SIZE, failureRatio = Settings.FAILURE_RATIO,
            delay = Settings.WAIT_IN_OPEN_MS, delayUnit = ChronoUnit.MILLIS, successThreshold = Settings.HALF_OPEN_CALLS,
            skipOn = BulkheadException.class)
    @Timeout(value = Settings.TIMEOUT_MS, unit = ChronoUnit.MILLIS)
    @Bulkhead(Settings.MAX_CONCURRENT)
    public String call() throws InterruptedException {
        return client.call();
    }
}
