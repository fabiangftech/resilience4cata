package dev.resilience4cata.examples.docs.circuitbreaker;

import dev.resilience4cata.CallNotPermittedException;
import dev.resilience4cata.annotation.CircuitBreaker;
import dev.resilience4cata.annotation.Fallback;

/** A breaker with a fallback that answers only while the breaker is open. */
public interface QuoteApi {

    // tag::circuit-breaker-fallback[]
    @Fallback(method = "quoteWhileOpen")
    @CircuitBreaker(name = "quotes", windowSize = 4, minimumCalls = 4)
    String quote(String sku);

    default String quoteWhileOpen(String sku, CallNotPermittedException open) {
        return "quotes are paused, try again shortly";   // the quote service is not called
    }
    // end::circuit-breaker-fallback[]
}
