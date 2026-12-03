package dev.resilience4cata.quarkus.features;

import dev.resilience4cata.Pipeline;
import dev.resilience4cata.ResilienceRegistry;
import jakarta.inject.Singleton;
import java.time.Duration;

// tag::quarkus-feature-pipeline[]
@Singleton
public class TaxRates {

    private final PartnerApi partner;
    private final Pipeline<String> pipeline;

    public TaxRates(ResilienceRegistry registry, PartnerApi partner) { // the extension's registry
        this.partner = partner;
        this.pipeline = Pipeline.builder(registry, "feature-taxes", String.class)
                .retry(retry -> retry.maxAttempts(3).delay(Duration.ofMillis(100)))
                .circuitBreaker(breaker -> breaker.windowSize(20).minimumCalls(10))
                .fallback(failure -> "standard rate")
                .build();
    }

    public String rate(String country) {
        return pipeline.execute(() -> partner.get("/taxes/" + country));
    }
}
// end::quarkus-feature-pipeline[]
