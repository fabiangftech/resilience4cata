package dev.resilience4cata.quarkus.features;

import dev.resilience4cata.annotation.Fallback;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

// tag::quarkus-feature-fallback[]
@ApplicationScoped
public class Recommendations {

    @Inject
    PartnerApi partner;

    @Fallback(method = "bestSellers")
    public String forUser(String user) {
        return partner.get("/recommendations/" + user);
    }

    String bestSellers(String user, Exception failure) { // not private: the generated subclass calls it
        return "best-sellers";
    }
}
// end::quarkus-feature-fallback[]
