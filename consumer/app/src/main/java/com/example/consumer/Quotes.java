package com.example.consumer;

import static dev.resilience4cata.annotation.Layer.CIRCUIT_BREAKER;
import static dev.resilience4cata.annotation.Layer.RETRY;

import dev.resilience4cata.annotation.CircuitBreaker;
import dev.resilience4cata.annotation.Fallback;
import dev.resilience4cata.annotation.Jitter;
import dev.resilience4cata.annotation.PolicyOrder;
import dev.resilience4cata.annotation.Retry;
import dev.resilience4cata.annotation.TimeBudget;
import dev.resilience4cata.annotation.Timeout;
import java.io.IOException;
import java.util.concurrent.CompletableFuture;

/**
 * The features 1.4.0 added, on an interface wrapped with {@code Resilient.of}: a retry a deadline stops,
 * {@code @Timeout(total)}, {@code @PolicyOrder}, attempt counts ({@code recordAttempts} from
 * resilience4cata.properties) and an asynchronous retry whose next attempt runs under a context propagator.
 */
public interface Quotes {

    @Retry(name = "quotes-deadline", maxAttempts = 3, delay = "1h", maxDelay = "1h", jitter = Jitter.NONE)
    String deadlineRetry() throws IOException;

    @Retry(name = "quotes-total", maxAttempts = 3, delay = "1h", maxDelay = "1h", jitter = Jitter.NONE)
    @Timeout(total = "1m")
    @TimeBudget("2m")
    @Fallback(method = "totalFallback")
    String total() throws IOException;

    @PolicyOrder({CIRCUIT_BREAKER, RETRY})
    @Retry(name = "quotes-order", maxAttempts = 3, delay = "1ms")
    @CircuitBreaker(name = "quotes-order", windowSize = 10, minimumCalls = 10)
    String ordered() throws IOException;

    @Retry(name = "quotes-attempts", maxAttempts = 3, delay = "1ms")
    String attempts() throws IOException;

    @Retry(name = "quotes-context", maxAttempts = 2, delay = "1ms")
    CompletableFuture<String> contextRetry();

    default String totalFallback(Exception failure) {
        return "fallback: " + failure.getClass().getSimpleName();
    }
}
