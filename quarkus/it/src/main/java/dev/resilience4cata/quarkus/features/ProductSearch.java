package dev.resilience4cata.quarkus.features;

import dev.resilience4cata.annotation.AdaptiveLimit;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

// tag::quarkus-feature-adaptive-limit[]
@ApplicationScoped
public class ProductSearch {

    @Inject
    PartnerApi partner;

    @AdaptiveLimit(name = "feature-search", maxLimit = 50) // learns how many concurrent searches the engine takes
    public String search(String query) {
        return partner.get("/search/" + query);
    }
}
// end::quarkus-feature-adaptive-limit[]
