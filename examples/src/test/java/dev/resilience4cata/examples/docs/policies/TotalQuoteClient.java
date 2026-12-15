package dev.resilience4cata.examples.docs.policies;

// tag::timeout-total[]
import dev.resilience4cata.annotation.Backoff;
import dev.resilience4cata.annotation.Fallback;
import dev.resilience4cata.annotation.Jitter;
import dev.resilience4cata.annotation.Retry;
import dev.resilience4cata.annotation.Timeout;

public interface TotalQuoteClient {

    @Fallback(method = "lastKnownPrice")
    @Retry(maxAttempts = 3, delay = "150ms", backoff = Backoff.FIXED, jitter = Jitter.NONE)
    @Timeout(value = "200ms", total = "500ms")   // 200 ms per attempt, 500 ms for the whole call
    String quotePrice(String sku);

    default String lastKnownPrice(String sku, Throwable failure) {
        return "9.99";
    }
}
// end::timeout-total[]
