package dev.resilience4cata.nativeimage.springboot3.features;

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
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import java.util.concurrent.CompletableFuture;
import org.springframework.stereotype.Service;

/**
 * The 1.4.0 features' annotated class (FeatureCalls lists them): Spring creates {@code FeaturePolicies$Resilient}. The
 * retry's second attempt also says which Micrometer observation it sees, which MicrometerContextPropagator carries.
 */
@Service
public class FeaturePolicies implements FeatureCalls {

    private final FeatureBackend backend;
    private final ObservationRegistry observations;

    public FeaturePolicies(FeatureBackend backend, ObservationRegistry observations) {
        this.backend = backend;
        this.observations = observations;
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
        return backend.contextual(() -> {
            Observation current = observations.getCurrentObservation();
            return "observation=" + (current == null ? "none" : current.getContextView().getName());
        });
    }
}
