package dev.resilience4cata.spring.features;

import dev.resilience4cata.Pipeline;
import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.spring.features.Backends.LegacyGeocoder;
import java.time.Duration;
import org.springframework.stereotype.Component;

// tag::spring-feature-pipeline[]
@Component
public class Geocoding {

    private final LegacyGeocoder geocoder;   // a third-party client: its classes cannot be annotated
    private final Pipeline<String> pipeline;

    public Geocoding(LegacyGeocoder geocoder, ResilienceRegistry registry) {
        this.geocoder = geocoder;
        this.pipeline = Pipeline.builder(registry, "geocoder", String.class)   // built once, at startup
                .retry(r -> r.maxAttempts(3).delay(Duration.ofMillis(100)))
                .circuitBreaker()
                .timeout(t -> t.timeout(Duration.ofSeconds(1)))
                .fallback(failure -> "unknown")
                .build();
    }

    public String city(String postcode) {
        return pipeline.execute(() -> geocoder.city(postcode));
    }
}
// end::spring-feature-pipeline[]
