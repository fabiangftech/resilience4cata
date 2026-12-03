package dev.resilience4cata.quarkus.features;

import dev.resilience4cata.annotation.RateLimiter;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

// tag::quarkus-feature-rate-limiter[]
@ApplicationScoped
public class SmsGateway {

    @Inject
    PartnerApi partner;

    @RateLimiter(name = "feature-sms", permits = 5, period = "1s") // the provider's quota
    public String send(String phone) {
        return partner.get("/sms/" + phone);
    }
}
// end::quarkus-feature-rate-limiter[]
