package dev.resilience4cata.quarkus.features;

import dev.resilience4cata.annotation.CircuitBreaker;
import jakarta.inject.Singleton;

// tag::quarkus-feature-circuit-breaker[]
@Singleton // no client proxy: constructor injection needs no constructor without parameters
public class ShippingQuotes {

    private final PartnerApi partner;

    public ShippingQuotes(PartnerApi partner) {
        this.partner = partner;
    }

    @CircuitBreaker(name = "feature-shipping", windowSize = 10, minimumCalls = 5, failureRateThreshold = 50,
            waitInOpen = "30s")
    public String quote(String zip) {
        return partner.get("/shipping/" + zip);
    }
}
// end::quarkus-feature-circuit-breaker[]
