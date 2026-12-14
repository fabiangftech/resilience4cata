package dev.resilience4cata.spring.prometheus;

import dev.resilience4cata.annotation.CircuitBreaker;
import dev.resilience4cata.annotation.Retry;
import org.springframework.stereotype.Service;

// The guide's bean in front of an inventory service that is down: every call fails.
// tag::spring-prometheus-bean[]
@Service
public class Inventory {

    @Retry(name = "inventory", maxAttempts = 2, delay = "10ms")
    @CircuitBreaker(name = "inventory", windowSize = 4, minimumCalls = 4)
    public int stock(String sku) {
        throw new IllegalStateException("inventory service down"); // a call to the service, down here
    }
}
// end::spring-prometheus-bean[]
