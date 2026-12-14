package dev.resilience4cata.examples.docs.adaptivelimit;

import dev.resilience4cata.AdaptiveLimitFullException;
import dev.resilience4cata.annotation.AdaptiveLimit;
import dev.resilience4cata.annotation.Retry;
import dev.resilience4cata.annotation.Timeout;
import java.io.IOException;

/** Step 3: a retry that does not retry the limit's rejections. */
public interface GeoClient {

    // tag::adaptive-limit-step-3[]
    @Retry(maxAttempts = 3, delay = "100ms", abortOn = AdaptiveLimitFullException.class)
    @AdaptiveLimit(name = "geo", maxLimit = 50)
    @Timeout("1s")
    String locate(String address) throws IOException;
    // end::adaptive-limit-step-3[]
}
