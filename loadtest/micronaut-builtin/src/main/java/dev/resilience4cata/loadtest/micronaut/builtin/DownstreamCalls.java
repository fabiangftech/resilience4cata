package dev.resilience4cata.loadtest.micronaut.builtin;

import dev.resilience4cata.loadtest.common.DownstreamClient;
import dev.resilience4cata.loadtest.common.DownstreamException;
import dev.resilience4cata.loadtest.common.Settings;
import io.micronaut.retry.annotation.CircuitBreaker;
import jakarta.inject.Singleton;
import java.time.Duration;

/**
 * The downstream call with Micronaut's own fault tolerance (micronaut-retry), which has a retry and a circuit breaker
 * and nothing else. Its {@code @CircuitBreaker} is a retry ({@code attempts} counts retries, so 2 here is 3 attempts,
 * with a fixed 5 ms delay) that opens the circuit for {@code reset} as soon as one call fails after its last retry.
 *
 * <p>Fairness adjustments, also in the documentation:
 * <ul>
 *   <li>The breaker has no window, failure rate or half-open probes: one exhausted call opens it for 5 s, then one
 *       call is let through. Under the degraded scenario (20% of attempts fail, so about 1% of calls fail all three)
 *       it opens where a window-based breaker stays closed; that difference is the library's, and part of what is
 *       measured.</li>
 *   <li>Micronaut has no timeout policy: the HttpClient's own request timeout is set to 100 ms instead, so that the
 *       slow scenario fails at the same time as for the other libraries (the exchange is cancelled by the client).</li>
 *   <li>Micronaut has no bulkhead: none runs. The other libraries' bulkhead (100 calls, no wait) rejects only when
 *       100 calls are in flight.</li>
 *   <li>{@code throwWrappedException = true}: otherwise an open circuit rethrows the failure that opened it, and a
 *       rejection could not be told from a failed call.</li>
 * </ul>
 */
@Singleton
public class DownstreamCalls {

    private final DownstreamClient client = DownstreamClient.fromEnvironment(Duration.ofMillis(Settings.TIMEOUT_MS));

    /**
     * Calls the stub.
     *
     * @return the response body
     * @throws InterruptedException if the call is interrupted
     */
    @CircuitBreaker(attempts = Settings.MAX_RETRIES_TEXT, delay = Settings.RETRY_DELAY, multiplier = "1.0",
            reset = Settings.WAIT_IN_OPEN, includes = DownstreamException.class, throwWrappedException = true)
    public String call() throws InterruptedException {
        return client.call();
    }
}
