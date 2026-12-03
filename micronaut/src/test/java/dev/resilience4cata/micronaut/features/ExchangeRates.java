package dev.resilience4cata.micronaut.features;

import dev.resilience4cata.Pipeline;
import dev.resilience4cata.ResilienceRegistry;
import io.micronaut.context.annotation.Requires;
import jakarta.inject.Singleton;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.Duration;

@Requires(env = "features")
// tag::micronaut-feature-pipeline[]
@Singleton
public class ExchangeRates {

    private final LegacyRatesClient client; // a vendor's final class: nothing to annotate
    private final Pipeline<BigDecimal> rates;

    public ExchangeRates(LegacyRatesClient client, ResilienceRegistry registry) {
        this.client = client;
        this.rates = Pipeline.builder(registry, "exchange-rates", BigDecimal.class) // the instance id
                .retry(r -> r.maxAttempts(3).delay(Duration.ofMillis(100)))
                .circuitBreaker()
                .timeout(t -> t.timeout(Duration.ofSeconds(1)))
                .build(); // once, when Micronaut creates the bean
    }

    public BigDecimal rate(String from, String to) throws IOException {
        return rates.execute(() -> client.rate(from, to)); // throws what the call throws
    }
}
// end::micronaut-feature-pipeline[]
