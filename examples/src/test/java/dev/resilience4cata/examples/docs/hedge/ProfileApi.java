package dev.resilience4cata.examples.docs.hedge;

import dev.resilience4cata.annotation.Hedge;
import java.util.concurrent.CompletableFuture;

/** Step 1 of the hedge page's "From simple to complete": the defaults. */
public interface ProfileApi {

    // tag::hedge-step-1[]
    @Hedge
    CompletableFuture<String> profile(String userId);
    // end::hedge-step-1[]
}
