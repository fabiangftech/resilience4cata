package dev.resilience4cata.micronaut.features;

import dev.resilience4cata.annotation.AdaptiveLimit;
import dev.resilience4cata.annotation.Timeout;
import java.util.concurrent.CompletableFuture;

// tag::micronaut-feature-adaptive-limit[]
public interface SearchClient {

    @AdaptiveLimit(name = "search", initialLimit = 10, maxLimit = 100)
    @Timeout("2s") // inside the limit: a timeout is a drop, and the limit backs off
    CompletableFuture<String> search(String query);
}
// end::micronaut-feature-adaptive-limit[]
