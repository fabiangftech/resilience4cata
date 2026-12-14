package dev.resilience4cata.examples.docs.timeout;

import dev.resilience4cata.annotation.Timeout;

/** Step 1 of the timeout page's ladder: the default duration. */
public interface PingApi {

    // tag::timeout-step-1[]
    @Timeout
    boolean ping();
    // end::timeout-step-1[]
}
