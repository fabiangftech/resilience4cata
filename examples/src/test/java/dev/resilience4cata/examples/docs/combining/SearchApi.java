package dev.resilience4cata.examples.docs.combining;

import dev.resilience4cata.AdaptiveLimitFullException;
import dev.resilience4cata.annotation.AdaptiveLimit;
import dev.resilience4cata.annotation.Fallback;
import dev.resilience4cata.annotation.Timeout;
import java.util.List;

/** Load shedding when nobody knows the right concurrency: an adaptive limit fed by a timeout. */
public interface SearchApi {

    // tag::combining-adaptive-limit[]
    @AdaptiveLimit(name = "search", maxLimit = 100)
    @Timeout("500ms")
    @Fallback(method = "noResultsYet")
    List<String> search(String query);

    default List<String> noResultsYet(String query, AdaptiveLimitFullException overloaded) {
        return List.of();
    }
    // end::combining-adaptive-limit[]
}
