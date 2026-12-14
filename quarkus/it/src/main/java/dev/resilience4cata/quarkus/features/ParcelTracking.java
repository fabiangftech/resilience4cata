package dev.resilience4cata.quarkus.features;

import dev.resilience4cata.CallTimeoutException;
import dev.resilience4cata.annotation.Retry;
import dev.resilience4cata.annotation.Timeout;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

// tag::quarkus-feature-timeout-combined[]
@ApplicationScoped
public class ParcelTracking {

    @Inject
    PartnerApi partner;

    @Retry(name = "feature-tracking", maxAttempts = 3, delay = "100ms", abortOn = CallTimeoutException.class)
    @Timeout("2s")
    public String track(String parcel) {
        return partner.get("/tracking/" + parcel);
    }
}
// end::quarkus-feature-timeout-combined[]
