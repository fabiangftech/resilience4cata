package dev.resilience4cata.quarkus.deployment.soak;

import dev.resilience4cata.annotation.Bulkhead;
import dev.resilience4cata.annotation.CircuitBreaker;
import dev.resilience4cata.annotation.RateLimiter;
import dev.resilience4cata.annotation.Retry;
import dev.resilience4cata.annotation.Timeout;
import dev.resilience4cata.soak.Backend;
import java.io.IOException;
import java.util.concurrent.CompletableFuture;
import org.jspecify.annotations.Nullable;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

/** The operations of {@code HttpSoak} on a singleton annotated class; each reads the mark where the attempt runs. */
@ApplicationScoped
public class SoakService {

    // field injection: the client proxy of a normal-scoped bean needs a constructor without parameters
    @Inject
    Downstream downstream;

    @Retry(name = "soak-stock", maxAttempts = 3, delay = "1ms")
    @CircuitBreaker(name = "soak-stock", windowSize = 20, minimumCalls = 10, failureRateThreshold = 80,
            waitInOpen = "1s", halfOpenCalls = 2)
    public String stock(int n, @Nullable String mark) throws IOException {
        return downstream.work(n, mark, Marks.current());
    }

    @Timeout("20ms")
    @Bulkhead(name = "soak-slow", maxConcurrent = 4)
    public String slow(int n, @Nullable String mark) throws IOException {
        return downstream.work(n, mark, Marks.current());
    }

    @Retry(name = "soak-later", maxAttempts = 3, delay = "2ms")
    @Timeout("30ms")
    public CompletableFuture<String> later(int n, @Nullable String mark) {
        String seen = Marks.current(); // on the caller's thread, then on the library's for a retry
        return Backend.async(() -> downstream.work(n, mark, seen));
    }

    @RateLimiter(name = "soak-quote", permits = 100, period = "1s")
    public String quote(int n, @Nullable String mark) throws IOException {
        return downstream.work(n, mark, Marks.current());
    }
}
