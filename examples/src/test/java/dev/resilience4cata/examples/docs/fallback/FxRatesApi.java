package dev.resilience4cata.examples.docs.fallback;

import dev.resilience4cata.CallNotPermittedException;
import dev.resilience4cata.CallTimeoutException;
import dev.resilience4cata.annotation.CircuitBreaker;
import dev.resilience4cata.annotation.Fallback;
import dev.resilience4cata.annotation.Retry;
import dev.resilience4cata.annotation.Timeout;

/** Step 3: one answer for a slow dependency, another for an open breaker. */
public interface FxRatesApi {

    // tag::fallback-step-3[]
    @Fallback(method = "ratesUnavailable")
    @Retry(maxAttempts = 2, delay = "100ms")
    @CircuitBreaker(name = "fx-rates")
    @Timeout("300ms")
    String rates(String currency);

    default String ratesUnavailable(String currency, CallTimeoutException slow) {
        return "rates delayed, showing the last published ones";
    }

    default String ratesUnavailable(String currency, CallNotPermittedException open) {
        return "rates paused";
    }
    // end::fallback-step-3[]
}
