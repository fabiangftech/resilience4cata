package dev.resilience4cata.examples;

import dev.resilience4cata.annotation.Jitter;
import dev.resilience4cata.annotation.Layer;
import dev.resilience4cata.annotation.PolicyOrder;
import dev.resilience4cata.annotation.Retry;
import dev.resilience4cata.annotation.TimeBudget;
import dev.resilience4cata.annotation.Timeout;

/** {@code @TimeBudget}, checked at compile time and again when the instance is created. */
public interface TimeBudgetClient {

    /** 3 attempts × 1s + waits 200ms + 400ms = 3.6s. */
    @TimeBudget("4s")
    @Retry(maxAttempts = 3, delay = "200ms", jitter = Jitter.NONE)
    @Timeout("1s")
    String search(String query);

    /** One timeout around the whole retry: 2s. */
    @TimeBudget("2s")
    @PolicyOrder({Layer.TIMEOUT, Layer.RETRY})
    @Retry(maxAttempts = 5, delay = "100ms")
    @Timeout("2s")
    String report();

    /** A budget no configuration in the model test reaches, so that it can try any of them. */
    @TimeBudget("1d")
    @Retry
    @Timeout("1s")
    String perAttempt();
}
