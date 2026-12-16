package dev.resilience4cata.examples;

import dev.resilience4cata.annotation.Backoff;
import dev.resilience4cata.annotation.Fallback;
import dev.resilience4cata.annotation.Jitter;
import dev.resilience4cata.annotation.Retry;
import dev.resilience4cata.annotation.Timeout;
import java.util.concurrent.CompletableFuture;

/** Methods with {@code @Timeout(total = ...)}, for {@link TimeoutTotalEndToEndTest}. */
public interface TimeoutTotalClient {

    /** 200 ms per attempt, 500 ms for the whole call. */
    @Retry(name = "total-quote", maxAttempts = 3, delay = "150ms", backoff = Backoff.FIXED, jitter = Jitter.NONE)
    @Timeout(value = "200ms", total = "500ms")
    String quote(String sku);

    @Retry(name = "total-quote-async", maxAttempts = 3, delay = "150ms", backoff = Backoff.FIXED,
            jitter = Jitter.NONE)
    @Timeout(value = "200ms", total = "500ms")
    CompletableFuture<String> quoteAsync(String sku);

    /** The fallback sees what ends the call, a call rejected for its caller's deadline included. */
    @Fallback(method = "cached")
    @Retry(name = "total-fallback", maxAttempts = 3, delay = "150ms", backoff = Backoff.FIXED, jitter = Jitter.NONE)
    @Timeout(value = "200ms", total = "500ms")
    String withFallback(String sku);

    @Fallback(method = "cachedAsync")
    @Retry(name = "total-fallback-async", maxAttempts = 3, delay = "150ms", backoff = Backoff.FIXED,
            jitter = Jitter.NONE)
    @Timeout(value = "200ms", total = "500ms")
    CompletableFuture<String> withFallbackAsync(String sku);

    /** {@code total} alone: each attempt may take as long. */
    @Timeout(total = "300ms")
    String totalOnly(String sku);

    /** Calls {@link #totalOnly} inside its own total: the nested call gets what is left. */
    @Timeout(total = "1s")
    String outer(String sku);

    default String cached(String sku, Throwable failure) {
        return "cached " + sku;
    }

    default String cachedAsync(String sku, Throwable failure) {
        return "cached " + sku;
    }
}
