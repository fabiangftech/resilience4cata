package dev.resilience4cata.micronaut.features;

import dev.resilience4cata.annotation.CircuitBreaker;

// tag::micronaut-feature-circuit-breaker[]
@CircuitBreaker(name = "payments") // tuned in application.yml
public interface PaymentGateway {

    String charge(String order);
}
// end::micronaut-feature-circuit-breaker[]
