package dev.resilience4cata.nativeimage.springboot3.scenarios;

import dev.resilience4cata.annotation.AdaptiveLimit;
import dev.resilience4cata.annotation.Bulkhead;
import dev.resilience4cata.annotation.CircuitBreaker;
import dev.resilience4cata.annotation.Fallback;
import dev.resilience4cata.annotation.Hedge;
import dev.resilience4cata.annotation.RateLimiter;
import dev.resilience4cata.annotation.Retry;
import dev.resilience4cata.annotation.Timeout;
import dev.resilience4cata.nativeimage.scenarios.ScenarioBackend;
import dev.resilience4cata.nativeimage.scenarios.ScenarioCalls;
import java.util.concurrent.CompletableFuture;
import org.springframework.stereotype.Service;

/** The scenarios' annotated class (ScenarioCalls lists them): Spring creates {@code ScenarioPolicies$Resilient}. */
@Service
public class ScenarioPolicies implements ScenarioCalls {

    private final ScenarioBackend backend;

    public ScenarioPolicies(ScenarioBackend backend) {
        this.backend = backend;
    }

    @Override
    @Retry(name = "scenario-configured", maxAttempts = 2, delay = "1ms")
    public String configured() {
        return backend.call("configured");
    }

    @Override
    @CircuitBreaker(name = "scenario-breaker", windowSize = 2, minimumCalls = 2, failureRateThreshold = 50, waitInOpen = "1h")
    public String breaker() {
        return backend.call("breaker");
    }

    @Override
    @Bulkhead(name = "scenario-bulkhead", maxConcurrent = 1)
    public String bulkhead() throws InterruptedException {
        return backend.hold("bulkhead");
    }

    @Override
    @RateLimiter(name = "scenario-rate", permits = 2, period = "1h")
    public String rate() {
        return "rate";
    }

    @Override
    @AdaptiveLimit(name = "scenario-adaptive", initialLimit = 1, minLimit = 1, maxLimit = 1)
    public String adaptive() throws InterruptedException {
        return backend.hold("adaptive");
    }

    @Override
    @Timeout("100ms")
    @Fallback(method = "timedOut")
    public String timeout() throws InterruptedException {
        return backend.hold("timeout");
    }

    public String timedOut(Throwable failure) {
        return "fallback: " + failure.getClass().getSimpleName();
    }

    @Override
    @Timeout("100ms")
    public CompletableFuture<String> asyncTimeout() {
        return new CompletableFuture<>();
    }

    @Override
    @Hedge(name = "scenario-hedge", delay = "20ms", maxAttempts = 2)
    public CompletableFuture<String> hedge() {
        return backend.hedged("hedge");
    }
}
