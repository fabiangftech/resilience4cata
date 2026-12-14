package dev.resilience4cata.examples.docs.hedge;

import dev.resilience4cata.annotation.Bulkhead;
import dev.resilience4cata.annotation.Hedge;
import dev.resilience4cata.annotation.Timeout;
import java.util.concurrent.CompletableFuture;

/** Step 3: a hedge with a timeout and a bulkhead inside it. */
public interface ReplicaApi {

    // tag::hedge-step-3[]
    @Hedge(name = "replicas", delay = "50ms", maxAttempts = 3)
    @Timeout("300ms")
    @Bulkhead(name = "replicas", maxConcurrent = 20)
    CompletableFuture<String> read(String key);
    // end::hedge-step-3[]
}
