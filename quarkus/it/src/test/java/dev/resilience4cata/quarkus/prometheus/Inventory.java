package dev.resilience4cata.quarkus.prometheus;

import dev.resilience4cata.annotation.CircuitBreaker;
import dev.resilience4cata.annotation.Retry;
import jakarta.enterprise.context.ApplicationScoped;

// The guide's bean in front of an inventory service that is down: every call fails.
// tag::quarkus-prometheus-bean[]
@ApplicationScoped
public class Inventory {

    @Retry(name = "inventory", maxAttempts = 2, delay = "10ms")
    @CircuitBreaker(name = "inventory", windowSize = 4, minimumCalls = 4)
    public int stock(String sku) {
        throw new IllegalStateException("inventory service down"); // a call to the service, down here
    }
}
// end::quarkus-prometheus-bean[]
