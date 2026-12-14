package dev.resilience4cata.quarkus.features;

import dev.resilience4cata.AdaptiveLimitFullException;
import dev.resilience4cata.annotation.AdaptiveLimit;
import dev.resilience4cata.annotation.Retry;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

// tag::quarkus-feature-adaptive-limit-combined[]
@ApplicationScoped
public class GeoLookup {

    @Inject
    PartnerApi partner;

    @Retry(name = "feature-geo", maxAttempts = 3, delay = "100ms", abortOn = AdaptiveLimitFullException.class)
    @AdaptiveLimit(name = "feature-geo", maxLimit = 50)
    public String locate(String address) {
        return partner.get("/geo/" + address);
    }
}
// end::quarkus-feature-adaptive-limit-combined[]
