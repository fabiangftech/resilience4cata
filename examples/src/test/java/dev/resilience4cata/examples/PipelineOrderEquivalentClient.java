package dev.resilience4cata.examples;

import dev.resilience4cata.annotation.CircuitBreaker;
import dev.resilience4cata.annotation.Fallback;
import dev.resilience4cata.annotation.Jitter;
import dev.resilience4cata.annotation.Layer;
import dev.resilience4cata.annotation.PolicyOrder;
import dev.resilience4cata.annotation.RateLimiter;
import dev.resilience4cata.annotation.Retry;
import dev.resilience4cata.annotation.Timeout;
import java.io.IOException;
import java.util.concurrent.CompletableFuture;

/**
 * The annotated twin of the ordered pipelines in {@code PipelineOrderEquivalenceTest}: same configuration and the
 * same order, so the generated code and the pipeline must behave the same.
 */
public interface PipelineOrderEquivalentClient {

    @Fallback(PipelineEquivalentClient.Pending.class)
    @Retry(maxAttempts = 3, delay = "0", jitter = Jitter.NONE, classifier = PipelineEquivalentClient.Busy.class)
    @CircuitBreaker(windowSize = 4, minimumCalls = 4, failureRateThreshold = 50, waitInOpen = "1h",
            classifier = PipelineEquivalentClient.Busy.class)
    @PolicyOrder({Layer.CIRCUIT_BREAKER, Layer.RETRY})
    String breakerOutside(String order) throws IOException;

    @Fallback(PipelineEquivalentClient.Pending.class)
    @Retry(maxAttempts = 3, delay = "0", jitter = Jitter.NONE, classifier = PipelineEquivalentClient.Busy.class)
    @CircuitBreaker(windowSize = 4, minimumCalls = 4, failureRateThreshold = 50, waitInOpen = "1h",
            classifier = PipelineEquivalentClient.Busy.class)
    @PolicyOrder({Layer.CIRCUIT_BREAKER, Layer.RETRY})
    CompletableFuture<String> breakerOutsideAsync(String order);

    @Retry(maxAttempts = 3, delay = "0", jitter = Jitter.NONE)
    @RateLimiter(permits = 2, period = "1h")
    @Timeout("1s")
    @PolicyOrder({Layer.RATE_LIMITER, Layer.RETRY})
    String limitedOutside(String order) throws IOException;
}
