package dev.resilience4cata.examples.docs.ratelimiter;

import dev.resilience4cata.annotation.RateLimiter;

/** Step 1 of the rate limiter page's ladder: the defaults. */
public interface LookupApi {

    // tag::rate-limiter-step-1[]
    @RateLimiter
    String lookup(String id);
    // end::rate-limiter-step-1[]
}
