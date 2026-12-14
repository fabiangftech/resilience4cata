package dev.resilience4cata.spring.features;

import dev.resilience4cata.CallTimeoutException;
import dev.resilience4cata.annotation.Retry;
import dev.resilience4cata.annotation.TimeBudget;
import dev.resilience4cata.annotation.Timeout;
import dev.resilience4cata.spring.features.CombinedBackends.TaxClient;
import org.springframework.stereotype.Service;
import org.springframework.web.client.ResourceAccessException;

@Service
public class TaxService {

    private final TaxClient taxes;

    public TaxService(TaxClient taxes) {
        this.taxes = taxes;
    }

    // tag::spring-feature-timeout-combined[]
    @TimeBudget("3s")                    // 2 × 1s + a wait of 200ms = 2.2s: checked when you compile
    @Retry(name = "tax", maxAttempts = 2, delay = "200ms",
            retryOn = {ResourceAccessException.class, CallTimeoutException.class})
    @Timeout("1s")
    public String rate(String region) {
        return taxes.rate(region);
    }
    // end::spring-feature-timeout-combined[]
}
