package dev.resilience4cata.quarkus.deployment.fixtures;

import dev.resilience4cata.annotation.CircuitBreaker;
import dev.resilience4cata.annotation.Retry;
import dev.resilience4cata.testkit.ManualClock;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * For the attempt metrics tests: the {@code stock} retry fails its first attempt and succeeds the second, each attempt
 * taking time on the {@link ManualClock} ({@link TestClock}); {@code prices} is a retry that the configuration leaves
 * without attempt metrics. The breaker inside {@code stock} rejects attempts once forced open.
 */
@Singleton
public class AttemptStock {

    @Inject
    ManualClock clock;

    private final AtomicInteger calls = new AtomicInteger();

    @Retry(name = "stock", maxAttempts = 3, delay = "10ms")
    @CircuitBreaker(name = "stock")
    public String level(String sku) throws InterruptedException {
        boolean first = calls.getAndIncrement() == 0;
        clock.sleep(Duration.ofMillis(first ? 20 : 30));
        if (first) {
            throw new IllegalStateException("warehouse down");
        }
        return sku + ":7";
    }

    @Retry(name = "prices", maxAttempts = 2, delay = "10ms")
    public String price(String sku) {
        return sku + ":9.99";
    }
}
