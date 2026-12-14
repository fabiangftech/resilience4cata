package dev.resilience4cata.examples.docs.combining;

import dev.resilience4cata.CallTimeoutException;
import dev.resilience4cata.annotation.CircuitBreaker;
import dev.resilience4cata.annotation.Retry;
import dev.resilience4cata.annotation.Timeout;
import java.io.IOException;

/** Step 3: a circuit breaker between the retry and the call. */
public interface InventoryBreaker {

    // tag::combining-breaker[]
    @Retry(maxAttempts = 3, delay = "200ms", retryOn = {IOException.class, CallTimeoutException.class})
    @CircuitBreaker(name = "inventory", windowSize = 20, minimumCalls = 4)
    @Timeout("1s")
    String availability(String sku) throws IOException;
    // end::combining-breaker[]
}
