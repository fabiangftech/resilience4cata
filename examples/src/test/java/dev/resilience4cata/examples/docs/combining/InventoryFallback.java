package dev.resilience4cata.examples.docs.combining;

import dev.resilience4cata.CallTimeoutException;
import dev.resilience4cata.annotation.CircuitBreaker;
import dev.resilience4cata.annotation.Fallback;
import dev.resilience4cata.annotation.Retry;
import dev.resilience4cata.annotation.Timeout;
import java.io.IOException;

/** Step 4: a fallback around everything. */
public interface InventoryFallback {

    // tag::combining-fallback[]
    @Fallback(method = "availabilityUnknown")
    @Retry(maxAttempts = 3, delay = "200ms", retryOn = {IOException.class, CallTimeoutException.class})
    @CircuitBreaker(name = "inventory", windowSize = 20, minimumCalls = 4)
    @Timeout("1s")
    String availability(String sku) throws IOException;

    default String availabilityUnknown(String sku, Exception failure) {
        return "unknown, check again later";
    }
    // end::combining-fallback[]
}
