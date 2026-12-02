package dev.resilience4cata.nativeimage.scenarios;

import java.util.concurrent.CompletableFuture;

/**
 * The protected calls. Each application implements it with an annotated class of its own, {@code ScenarioPolicies}
 * (the framework's bean annotations differ), with these annotations on its methods:
 *
 * <pre>
 * {@literal @}Retry(name = "scenario-configured", maxAttempts = 2, delay = "1ms")  configured(), raised to 3 by the configuration
 * {@literal @}CircuitBreaker(name = "scenario-breaker", windowSize = 2, minimumCalls = 2, failureRateThreshold = 50, waitInOpen = "1h")  breaker()
 * {@literal @}Bulkhead(name = "scenario-bulkhead", maxConcurrent = 1)  bulkhead()
 * {@literal @}RateLimiter(name = "scenario-rate", permits = 2, period = "1h")  rate()
 * {@literal @}AdaptiveLimit(name = "scenario-adaptive", initialLimit = 1, minLimit = 1, maxLimit = 1)  adaptive()
 * {@literal @}Timeout("100ms") {@literal @}Fallback(method = "timedOut")  timeout()
 * {@literal @}Timeout("100ms")  asyncTimeout()
 * {@literal @}Hedge(name = "scenario-hedge", delay = "20ms", maxAttempts = 2)  hedge()
 * </pre>
 *
 * The interface carries no annotation, so no framework wraps it: the bean is the generated subclass.
 */
public interface ScenarioCalls {

    String configured();

    String breaker();

    String bulkhead() throws InterruptedException;

    String rate();

    String adaptive() throws InterruptedException;

    String timeout() throws InterruptedException;

    CompletableFuture<String> asyncTimeout();

    CompletableFuture<String> hedge();
}
