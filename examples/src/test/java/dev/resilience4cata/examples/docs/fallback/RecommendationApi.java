package dev.resilience4cata.examples.docs.fallback;

import dev.resilience4cata.annotation.Fallback;
import java.util.List;

/** Step 1 of the fallback page's ladder: the defaults. */
public interface RecommendationApi {

    // tag::fallback-step-1[]
    @Fallback(method = "noRecommendations")
    List<String> recommendations(String customerId);

    default List<String> noRecommendations(String customerId) {
        return List.of();
    }
    // end::fallback-step-1[]
}
