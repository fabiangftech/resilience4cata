package dev.resilience4cata.quarkus.features;

import dev.resilience4cata.annotation.Fallback;
import dev.resilience4cata.annotation.Retry;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

// tag::quarkus-feature-fallback-combined[]
@ApplicationScoped
public class Reviews {

    @Inject
    PartnerApi partner;

    @Fallback(method = "noReviewsYet")       // after the last attempt, not after the first failure
    @Retry(name = "feature-reviews", maxAttempts = 2, delay = "100ms")
    public String forProduct(String sku) {
        return partner.get("/reviews/" + sku);
    }

    String noReviewsYet(String sku, Exception failure) {
        return sku + ": no reviews yet";
    }
}
// end::quarkus-feature-fallback-combined[]
