package dev.resilience4cata.quarkus.features;

import dev.resilience4cata.CallNotPermittedException;
import dev.resilience4cata.annotation.CircuitBreaker;
import dev.resilience4cata.annotation.Fallback;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

// tag::quarkus-feature-circuit-breaker-combined[]
@ApplicationScoped
public class DeliveryEstimates {

    @Inject
    PartnerApi partner;

    @CircuitBreaker(name = "feature-delivery", windowSize = 10, minimumCalls = 5, waitInOpen = "30s")
    @Fallback(method = "usualEstimate")
    public String estimate(String zip) {
        return partner.get("/delivery/" + zip);
    }

    String usualEstimate(String zip, CallNotPermittedException open) { // only while the breaker is open
        return zip + ": 3 to 5 days";
    }
}
// end::quarkus-feature-circuit-breaker-combined[]
