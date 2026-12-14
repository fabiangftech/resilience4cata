package dev.resilience4cata.examples.docs.policies;

import dev.resilience4cata.annotation.CircuitBreaker;
import dev.resilience4cata.annotation.Jitter;
import dev.resilience4cata.annotation.Retry;

/** {@link SettlementApi} in the default order: the breaker inside the retry records every attempt. */
public interface SettlementInsideApi {

    @CircuitBreaker(name = "settlement-inside")
    @Retry(maxAttempts = 3, delay = "100ms", jitter = Jitter.NONE)
    String settle(String id);
}
