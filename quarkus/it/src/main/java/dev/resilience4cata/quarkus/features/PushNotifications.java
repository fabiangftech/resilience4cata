package dev.resilience4cata.quarkus.features;

import dev.resilience4cata.RateLimitExceededException;
import dev.resilience4cata.annotation.CircuitBreaker;
import dev.resilience4cata.annotation.Fallback;
import dev.resilience4cata.annotation.RateLimiter;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

// tag::quarkus-feature-rate-limiter-combined[]
@ApplicationScoped
public class PushNotifications {

    @Inject
    PartnerApi partner;

    @CircuitBreaker(name = "feature-push")
    @RateLimiter(name = "feature-push", permits = 2, period = "1s")
    @Fallback(method = "queued")
    public String push(String device) {
        return partner.get("/push/" + device);
    }

    String queued(String device, RateLimitExceededException limited) { // over the quota: no 429
        return device + ": queued";
    }
}
// end::quarkus-feature-rate-limiter-combined[]
