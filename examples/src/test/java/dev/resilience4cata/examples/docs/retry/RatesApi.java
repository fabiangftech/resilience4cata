package dev.resilience4cata.examples.docs.retry;

import dev.resilience4cata.annotation.CircuitBreaker;
import dev.resilience4cata.annotation.Retry;
import dev.resilience4cata.annotation.Timeout;

/** Step 3: a retry with the timeout and the circuit breaker it is usually combined with. */
public interface RatesApi {

    // tag::retry-step-3[]
    @Retry(name = "rates", maxAttempts = 3, delay = "100ms")
    @CircuitBreaker(name = "rates", windowSize = 10, minimumCalls = 5)
    @Timeout("800ms")
    String rate(String currency);
    // end::retry-step-3[]
}
