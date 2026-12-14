package dev.resilience4cata.examples.docs.circuitbreaker;

import dev.resilience4cata.annotation.CircuitBreaker;
import dev.resilience4cata.annotation.Retry;
import dev.resilience4cata.annotation.Timeout;

/** Step 3: with a retry and a timeout. */
public interface PricingApi {

    // tag::circuit-breaker-step-3[]
    @Retry(maxAttempts = 2, delay = "100ms")
    @CircuitBreaker(name = "pricing", windowSize = 20, minimumCalls = 10, waitInOpen = "30s")
    @Timeout("800ms")
    long price(String sku);
    // end::circuit-breaker-step-3[]
}
