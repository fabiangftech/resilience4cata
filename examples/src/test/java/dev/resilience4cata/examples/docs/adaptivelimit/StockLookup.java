package dev.resilience4cata.examples.docs.adaptivelimit;

import dev.resilience4cata.annotation.AdaptiveLimit;

/** Step 1 of the adaptive limit page's ladder: the defaults. */
public interface StockLookup {

    // tag::adaptive-limit-step-1[]
    @AdaptiveLimit(name = "stock")
    int stock(String sku);
    // end::adaptive-limit-step-1[]
}
