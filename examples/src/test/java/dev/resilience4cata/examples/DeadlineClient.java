package dev.resilience4cata.examples;

import dev.resilience4cata.annotation.Backoff;
import dev.resilience4cata.annotation.Bulkhead;
import dev.resilience4cata.annotation.CircuitBreaker;
import dev.resilience4cata.annotation.Fallback;
import dev.resilience4cata.annotation.Hedge;
import dev.resilience4cata.annotation.Jitter;
import dev.resilience4cata.annotation.RateLimiter;
import dev.resilience4cata.annotation.Retry;
import dev.resilience4cata.annotation.Timeout;
import java.util.concurrent.CompletableFuture;

/** Protected calls made inside a {@link dev.resilience4cata.Deadline}, for {@link DeadlineEndToEndTest}. */
public interface DeadlineClient {

    /** A timeout per attempt, under a retry: the deadline cuts the attempt that would run past it. */
    @Retry(name = "deadline-quote", maxAttempts = 3, delay = "150ms", backoff = Backoff.FIXED, jitter = Jitter.NONE)
    @Timeout("200ms")
    String quote(String sku);

    @Timeout("1s")
    String reserve(String sku);

    @Retry(name = "deadline-charge", maxAttempts = 3, delay = "100ms", backoff = Backoff.FIXED, jitter = Jitter.NONE)
    @CircuitBreaker(name = "deadline-charge", windowSize = 1, minimumCalls = 1)
    @Timeout("500ms")
    String charge(String payment);

    @Retry(name = "deadline-quote-async", maxAttempts = 3, delay = "150ms", backoff = Backoff.FIXED,
            jitter = Jitter.NONE)
    @Timeout("200ms")
    CompletableFuture<String> quoteAsync(String sku);

    @Retry(name = "deadline-retried", maxAttempts = 2, delay = "1ms", backoff = Backoff.FIXED, jitter = Jitter.NONE)
    CompletableFuture<String> retriedAsync(String sku);

    @Timeout("200ms")
    @Fallback(method = "cached")
    String withFallback(String sku);

    @Hedge(name = "deadline-hedge", delay = "50ms", maxAttempts = 3, budgetPercent = 0)
    CompletableFuture<String> hedged(String key);

    @Bulkhead(name = "deadline-bulkhead", maxConcurrent = 1, maxWait = "10s")
    CompletableFuture<String> queued(String id);

    @Bulkhead(name = "deadline-sync-bulkhead", maxConcurrent = 1, maxWait = "10s")
    String held(String id);

    @RateLimiter(name = "deadline-limiter", permits = 1, period = "1s", maxWait = "5s")
    String paced(String id);

    /** The fallback of {@link #withFallback}; the test's implementation records what it sees. */
    default String cached(String sku, Throwable failure) {
        return "cached " + sku;
    }
}
