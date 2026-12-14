package dev.resilience4cata.examples.docs.circuitbreaker;

import dev.resilience4cata.annotation.CircuitBreaker;

/** Step 1 of the circuit breaker page's ladder: the defaults. */
public interface ProfileApi {

    // tag::circuit-breaker-step-1[]
    @CircuitBreaker
    String profile(String userId);
    // end::circuit-breaker-step-1[]
}
