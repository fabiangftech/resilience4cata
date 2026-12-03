package dev.resilience4cata.quarkus.features;

import dev.resilience4cata.annotation.Hedge;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.concurrent.CompletableFuture;

// tag::quarkus-feature-hedge[]
@ApplicationScoped
public class ProductCatalog {

    @Inject
    PartnerApi partner;

    @Hedge(name = "feature-catalog", delay = "100ms") // a read: safe to send twice
    public CompletableFuture<String> product(String sku) {
        return partner.getAsync("/products/" + sku);
    }
}
// end::quarkus-feature-hedge[]
