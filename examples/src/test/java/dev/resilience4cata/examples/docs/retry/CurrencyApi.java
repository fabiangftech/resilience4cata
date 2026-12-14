package dev.resilience4cata.examples.docs.retry;

import dev.resilience4cata.annotation.Retry;

/** Step 1 of the retry page's "From simple to complete": the defaults. */
public interface CurrencyApi {

    // tag::retry-step-1[]
    @Retry
    String exchangeRate(String currency);
    // end::retry-step-1[]
}
