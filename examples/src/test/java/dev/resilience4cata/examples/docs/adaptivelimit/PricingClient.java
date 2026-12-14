package dev.resilience4cata.examples.docs.adaptivelimit;

import dev.resilience4cata.annotation.AdaptiveLimit;
import dev.resilience4cata.annotation.LimitAlgorithm;

/** Step 2: values tuned for a backend whose latency is noisy. */
public interface PricingClient {

    // tag::adaptive-limit-step-2[]
    @AdaptiveLimit(name = "pricing", algorithm = LimitAlgorithm.AIMD,
            initialLimit = 8, minLimit = 2, maxLimit = 50, window = "2s",
            ignoreOn = IllegalArgumentException.class)   // a bad request says nothing about load
    long price(String sku);
    // end::adaptive-limit-step-2[]
}
