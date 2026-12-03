package dev.resilience4cata.spring.features;

import dev.resilience4cata.annotation.RateLimiter;
import dev.resilience4cata.spring.features.Backends.PartnerClient;
import org.springframework.stereotype.Service;

// tag::spring-feature-rate-limiter[]
@Service
public class PartnerCatalog {

    private final PartnerClient partner;

    public PartnerCatalog(PartnerClient partner) {
        this.partner = partner;
    }

    @RateLimiter(name = "partner-api")   // one quota for every caller in this application
    public String lookup(String sku) {
        return partner.lookup(sku);
    }
}
// end::spring-feature-rate-limiter[]
