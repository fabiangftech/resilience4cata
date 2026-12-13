package dev.resilience4cata.micronaut.soak;

import dev.resilience4cata.annotation.CircuitBreaker;
import dev.resilience4cata.annotation.Retry;
import java.io.IOException;
import org.jspecify.annotations.Nullable;
import io.micronaut.context.annotation.Requires;
import io.micronaut.runtime.http.scope.RequestScope;

/** A request-scoped annotated class: one instance per request, which must not stay behind. */
@Requires(env = "soak")
@RequestScope
public class ScopedQuotes {

    private final Downstream downstream;

    public ScopedQuotes(Downstream downstream) {
        this.downstream = downstream;
    }

    @Retry(maxAttempts = 2, delay = "1ms")
    @CircuitBreaker(name = "soak-scoped", windowSize = 20, minimumCalls = 10, failureRateThreshold = 80,
            waitInOpen = "1s", halfOpenCalls = 2)
    public String quote(int n, @Nullable String mark) throws IOException {
        return downstream.work(n, mark, Marks.current());
    }
}
