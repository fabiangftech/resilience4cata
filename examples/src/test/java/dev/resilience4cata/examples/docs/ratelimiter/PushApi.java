package dev.resilience4cata.examples.docs.ratelimiter;

import dev.resilience4cata.annotation.CircuitBreaker;
import dev.resilience4cata.annotation.Fallback;
import dev.resilience4cata.annotation.RateLimiter;

/** Step 3: with a circuit breaker outside and a fallback around both. */
public interface PushApi {

    // tag::rate-limiter-step-3[]
    @Fallback(method = "deferred")
    @CircuitBreaker(name = "push")
    @RateLimiter(name = "push", permits = 100, period = "1s")
    String send(String deviceId, String message);

    default String deferred(String deviceId, String message, Exception failure) {
        return "deferred";
    }
    // end::rate-limiter-step-3[]
}
