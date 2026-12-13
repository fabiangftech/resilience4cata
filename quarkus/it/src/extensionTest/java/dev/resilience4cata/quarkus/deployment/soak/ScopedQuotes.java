package dev.resilience4cata.quarkus.deployment.soak;

import dev.resilience4cata.annotation.CircuitBreaker;
import dev.resilience4cata.annotation.Retry;
import java.io.IOException;
import org.jspecify.annotations.Nullable;
import jakarta.enterprise.context.RequestScoped;
import jakarta.inject.Inject;

/** A request-scoped annotated class: one instance per request, which must not stay behind. */
@RequestScoped
public class ScopedQuotes {

    // field injection: the client proxy of a normal-scoped bean needs a constructor without parameters
    @Inject
    Downstream downstream;

    @Retry(maxAttempts = 2, delay = "1ms")
    @CircuitBreaker(name = "soak-scoped", windowSize = 20, minimumCalls = 10, failureRateThreshold = 80,
            waitInOpen = "1s", halfOpenCalls = 2)
    public String quote(int n, @Nullable String mark) throws IOException {
        return downstream.work(n, mark, Marks.current());
    }
}
