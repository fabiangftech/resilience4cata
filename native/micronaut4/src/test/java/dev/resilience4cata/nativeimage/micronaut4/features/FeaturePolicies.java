package dev.resilience4cata.nativeimage.micronaut4.features;

import static dev.resilience4cata.annotation.Layer.CIRCUIT_BREAKER;
import static dev.resilience4cata.annotation.Layer.RETRY;

import dev.resilience4cata.annotation.CircuitBreaker;
import dev.resilience4cata.annotation.Fallback;
import dev.resilience4cata.annotation.Jitter;
import dev.resilience4cata.annotation.PolicyOrder;
import dev.resilience4cata.annotation.Retry;
import dev.resilience4cata.annotation.TimeBudget;
import dev.resilience4cata.annotation.Timeout;
import dev.resilience4cata.nativeimage.scenarios.FeatureBackend;
import dev.resilience4cata.nativeimage.scenarios.FeatureCalls;
import io.micronaut.http.context.ServerRequestContext;
import jakarta.inject.Singleton;
import java.util.concurrent.CompletableFuture;

/**
 * The 1.4.0 features' annotated class (FeatureCalls lists them): Micronaut creates {@code FeaturePolicies$Resilient}.
 * The retry's second attempt also reads the {@value #MARK} header of the current request, which the integration's
 * propagator of Micronaut's {@code PropagatedContext} carries.
 */
@Singleton
public class FeaturePolicies implements FeatureCalls {

    /** The request header the second attempt reads. */
    public static final String MARK = "X-Feature-Mark";

    private final FeatureBackend backend;

    public FeaturePolicies(FeatureBackend backend) {
        this.backend = backend;
    }

    @Override
    @Retry(name = "feature-deadline-retry", maxAttempts = 3, delay = "1h", maxDelay = "1h", jitter = Jitter.NONE)
    public String deadlineRetry() {
        return backend.call("deadline-retry");
    }

    @Override
    @Timeout("1m")
    public String deadlineTimeout() {
        return backend.call("deadline-timeout");
    }

    @Override
    @Retry(name = "feature-total", maxAttempts = 3, delay = "1h", maxDelay = "1h", jitter = Jitter.NONE)
    @Timeout(total = "1m")
    @TimeBudget("2m")
    @Fallback(method = "totalFallback")
    public String total() {
        return backend.call("total");
    }

    public String totalFallback(Throwable failure) {
        return "fallback: " + failure.getClass().getSimpleName();
    }

    @Override
    @PolicyOrder({CIRCUIT_BREAKER, RETRY})
    @Retry(name = "feature-order", maxAttempts = 3, delay = "1ms")
    @CircuitBreaker(name = "feature-order", windowSize = 10, minimumCalls = 10)
    public String ordered() {
        return backend.call("ordered");
    }

    @Override
    @Retry(name = "feature-attempts", maxAttempts = 3, delay = "1ms")
    public String attempts() {
        return backend.call("attempts");
    }

    @Override
    @Retry(name = "feature-context", maxAttempts = 2, delay = "1ms")
    public CompletableFuture<String> contextRetry() {
        return backend.contextual(() -> "request-mark=" + ServerRequestContext.currentRequest()
                .flatMap(request -> request.getHeaders().findFirst(MARK))
                .orElse("none"));
    }
}
