package dev.resilience4cata.quarkus.features;

import dev.resilience4cata.annotation.Fallback;
import dev.resilience4cata.annotation.Hedge;
import dev.resilience4cata.annotation.Timeout;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.concurrent.CompletableFuture;

// tag::quarkus-feature-hedge-combined[]
@ApplicationScoped
public class PriceQuotes {

    @Inject
    PartnerApi partner;

    @Hedge(name = "feature-prices", delay = "100ms")
    @Timeout("1s")                          // per attempt: fails the stage, blocks nothing
    @Fallback(method = "listPrice")
    public CompletableFuture<String> price(String sku) {
        return partner.getAsync("/prices/" + sku);
    }

    String listPrice(String sku, Exception failure) {
        return sku + ": list price";
    }
}
// end::quarkus-feature-hedge-combined[]
