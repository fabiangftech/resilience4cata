package dev.resilience4cata.examples.docs.hedge;

import dev.resilience4cata.annotation.Hedge;
import java.util.concurrent.CompletableFuture;

/** Step 2: values tuned for a replicated search index. */
public interface SearchApi {

    // tag::hedge-step-2[]
    @Hedge(name = "search", delay = "40ms", maxAttempts = 3,
            abortOn = IllegalArgumentException.class, budgetPercent = 5)
    CompletableFuture<String> search(String query);
    // end::hedge-step-2[]
}
