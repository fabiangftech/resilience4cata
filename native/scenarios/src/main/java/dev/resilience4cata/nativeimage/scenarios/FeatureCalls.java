package dev.resilience4cata.nativeimage.scenarios;

import java.util.concurrent.CompletableFuture;

/**
 * The protected calls of the 1.4.0 features ({@link FeatureApi}). Each application implements it with an annotated
 * class of its own, {@code FeaturePolicies}, with these annotations on its methods:
 *
 * <pre>
 * {@literal @}Retry(name = "feature-deadline-retry", maxAttempts = 3, delay = "1h", maxDelay = "1h", jitter = NONE)  deadlineRetry()
 * {@literal @}Timeout("1m")  deadlineTimeout(), answers "deadline-timeout"
 * {@literal @}Retry(name = "feature-total", maxAttempts = 3, delay = "1h", maxDelay = "1h", jitter = NONE) {@literal @}Timeout(total = "1m")
 *     {@literal @}TimeBudget("2m") {@literal @}Fallback(method = "totalFallback")  total()
 * {@literal @}PolicyOrder({CIRCUIT_BREAKER, RETRY}) {@literal @}Retry(name = "feature-order", maxAttempts = 3, delay = "1ms")
 *     {@literal @}CircuitBreaker(name = "feature-order", windowSize = 10, minimumCalls = 10)  ordered()
 * {@literal @}Retry(name = "feature-attempts", maxAttempts = 3, delay = "1ms")  attempts(), recordAttempts and
 *     recordLatency from the configuration
 * {@literal @}Retry(name = "feature-context", maxAttempts = 2, delay = "1ms")  contextRetry()
 * </pre>
 *
 * The interface carries no annotation, so no framework wraps it: the bean is the generated subclass.
 */
public interface FeatureCalls {

    /** Fails while the backend fails: a retry whose delay no deadline leaves time for. */
    String deadlineRetry();

    /** Answers at once, under a timeout: rejected without a call once the deadline has passed. */
    String deadlineTimeout();

    /** Fails while the backend fails, inside a total of one minute; the fallback answers {@code fallback: <failure>}. */
    String total();

    /** Fails while the backend fails, with its breaker outside its retry. */
    String ordered();

    /** Fails while the backend fails: its attempts are counted. */
    String attempts();

    /** The first attempt fails; the second, on another thread, answers what it sees ({@link FeatureBackend#contextual}). */
    CompletableFuture<String> contextRetry();
}
