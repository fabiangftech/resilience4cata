package dev.resilience4cata.loadtest.r4j;

import dev.resilience4cata.loadtest.common.DownstreamClient;
import dev.resilience4cata.loadtest.common.DownstreamException;
import dev.resilience4cata.loadtest.common.Settings;
import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadConfig;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import io.github.resilience4j.timelimiter.TimeLimiter;
import io.github.resilience4j.timelimiter.TimeLimiterConfig;
import java.time.Duration;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeoutException;

/**
 * The downstream call decorated with Resilience4j's core API, with the settings of every variant ({@link Settings}),
 * nested as {@code Retry(CircuitBreaker(TimeLimiter(Bulkhead(call))))}, resilience4cata's default order and the order
 * of Resilience4j's own Spring and Micronaut integrations. Built once; {@link #call()} runs it.
 *
 * <p>Fairness adjustments, also in the documentation:
 * <ul>
 *   <li>Resilience4j's {@code TimeLimiter} only times a {@code Future}: each attempt is submitted to an executor of
 *       virtual threads (one per task) and the request's thread waits for it, as Resilience4j's documentation shows
 *       ({@code TimeLimiter.decorateFutureSupplier}). On timeout it cancels the future, which interrupts the attempt's
 *       thread and so cancels the HttpClient exchange, as resilience4cata's interrupt does. The extra virtual thread
 *       per attempt is the cost of that design, and part of what is measured.</li>
 *   <li>The retry lists the exceptions it retries ({@code DownstreamException}, {@code TimeoutException}), as
 *       resilience4cata's {@code retryOn}: by default Resilience4j retries every exception, rejections included.</li>
 *   <li>The circuit breaker ignores {@code BulkheadFullException}: resilience4cata never records a bulkhead
 *       rejection, Resilience4j records it as a failure unless told otherwise.</li>
 *   <li>Rejections are created without a stack trace ({@code writableStackTraceEnabled(false)}), as
 *       resilience4cata's preallocated rejections, and as the JMH benchmarks configure Resilience4j.</li>
 * </ul>
 */
public final class R4jDownstream implements AutoCloseable {

    private final ExecutorService attempts = Executors.newVirtualThreadPerTaskExecutor();
    private final Callable<String> decorated;

    /**
     * Decorates the client's call.
     *
     * @param client the downstream client
     */
    public R4jDownstream(DownstreamClient client) {
        Bulkhead bulkhead = Bulkhead.of("downstream", BulkheadConfig.custom()
                .maxConcurrentCalls(Settings.MAX_CONCURRENT)
                .maxWaitDuration(Duration.ZERO)
                .writableStackTraceEnabled(false)
                .build());
        TimeLimiter timeLimiter = TimeLimiter.of("downstream", TimeLimiterConfig.custom()
                .timeoutDuration(Duration.ofMillis(Settings.TIMEOUT_MS))
                .cancelRunningFuture(true)
                .build());
        CircuitBreaker breaker = CircuitBreaker.of("downstream", CircuitBreakerConfig.custom()
                .slidingWindow(Settings.WINDOW_SIZE, Settings.MINIMUM_CALLS, CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
                .failureRateThreshold(Settings.FAILURE_RATE)
                .waitDurationInOpenState(Duration.ofMillis(Settings.WAIT_IN_OPEN_MS))
                .permittedNumberOfCallsInHalfOpenState(Settings.HALF_OPEN_CALLS)
                .ignoreExceptions(BulkheadFullException.class)
                .writableStackTraceEnabled(false)
                .build());
        Retry retry = Retry.of("downstream", RetryConfig.custom()
                .maxAttempts(Settings.MAX_ATTEMPTS)
                .waitDuration(Duration.ofMillis(Settings.RETRY_DELAY_MS))
                .retryExceptions(DownstreamException.class, TimeoutException.class)
                .build());

        Callable<String> bulkheaded = Bulkhead.decorateCallable(bulkhead, client::call);
        Callable<String> timed = TimeLimiter.decorateFutureSupplier(timeLimiter, () -> attempts.submit(bulkheaded));
        Callable<String> broken = CircuitBreaker.decorateCallable(breaker, timed);
        this.decorated = Retry.decorateCallable(retry, broken);
    }

    /**
     * Calls the stub through the policies.
     *
     * @return the response body
     * @throws Exception the call's failure, or a policy's
     */
    public String call() throws Exception {
        return decorated.call();
    }

    @Override
    public void close() {
        attempts.shutdownNow();
    }
}
