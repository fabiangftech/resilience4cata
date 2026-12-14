package dev.resilience4cata.examples.docs.circuitbreaker;

import dev.resilience4cata.annotation.CircuitBreaker;
import java.util.List;

/** Step 2: tuned for a real case. */
public interface RecommendationApi {

    // tag::circuit-breaker-step-2[]
    @CircuitBreaker(name = "recommendations", windowSize = 20, minimumCalls = 10, failureRateThreshold = 50,
            slowCallDuration = "2s", slowCallRateThreshold = 80, waitInOpen = "15s",
            ignoreOn = IllegalArgumentException.class)
    List<String> recommendations(String userId);
    // end::circuit-breaker-step-2[]
}
