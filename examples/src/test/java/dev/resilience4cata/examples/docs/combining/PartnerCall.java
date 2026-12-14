package dev.resilience4cata.examples.docs.combining;

// tag::combining-bundle[]
import dev.resilience4cata.annotation.CircuitBreaker;
import dev.resilience4cata.annotation.ResiliencePolicy;
import dev.resilience4cata.annotation.Retry;
import dev.resilience4cata.annotation.TimeBudget;
import dev.resilience4cata.annotation.Timeout;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

@ResiliencePolicy
@Retention(RetentionPolicy.CLASS)
@Target({ElementType.METHOD, ElementType.TYPE})
@Retry(maxAttempts = 3, delay = "200ms")
@CircuitBreaker(name = "partner", windowSize = 20, minimumCalls = 4)
@Timeout("1s")
@TimeBudget("4s")          // 3 × 1s + waits 200ms + 400ms = 3.6s: checked when you compile
public @interface PartnerCall {
}
// end::combining-bundle[]
