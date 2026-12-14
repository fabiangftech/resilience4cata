package dev.resilience4cata.micronaut.prometheus;

import dev.resilience4cata.annotation.CircuitBreaker;
import dev.resilience4cata.annotation.Retry;
import io.micronaut.context.annotation.Requires;
import jakarta.inject.Singleton;

// The guide's bean in front of an inventory service that is down: every call fails.
@Requires(env = "prometheus")
// tag::micronaut-prometheus-bean[]
@Singleton
public class Inventory {

    @Retry(name = "inventory", maxAttempts = 2, delay = "10ms")
    @CircuitBreaker(name = "inventory", windowSize = 4, minimumCalls = 4)
    public int stock(String sku) {
        throw new IllegalStateException("inventory service down"); // a call to the service, down here
    }
}
// end::micronaut-prometheus-bean[]
