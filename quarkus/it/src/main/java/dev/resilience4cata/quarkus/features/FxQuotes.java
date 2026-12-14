package dev.resilience4cata.quarkus.features;

import dev.resilience4cata.annotation.Retry;
import dev.resilience4cata.annotation.Timeout;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

// tag::quarkus-feature-retry-combined[]
@ApplicationScoped
public class FxQuotes {

    @Inject
    PartnerApi partner;

    @Retry(name = "feature-fx", maxAttempts = 3, delay = "100ms", abortOn = IllegalArgumentException.class)
    @Timeout("1s")                          // per attempt: a hung attempt is interrupted, then retried
    public String quote(String pair) {
        return partner.get("/fx/" + pair);
    }
}
// end::quarkus-feature-retry-combined[]
