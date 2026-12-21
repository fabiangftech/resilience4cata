package dev.resilience4cata.micronaut.attempts;

import dev.resilience4cata.annotation.CircuitBreaker;
import dev.resilience4cata.annotation.Retry;
import dev.resilience4cata.testkit.ManualClock;
import io.micronaut.context.annotation.Requires;
import jakarta.inject.Singleton;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * An annotated class whose {@code stock} retry fails its first attempt and succeeds the second, each attempt taking
 * time on the {@link ManualClock}; {@code prices} is a retry that the configuration files leave without attempt
 * metrics. The breaker inside {@code stock} rejects attempts once forced open.
 */
@Singleton
@Requires(env = "attempts")
public class Stock {

    private final ManualClock clock;
    private final AtomicInteger calls = new AtomicInteger();

    public Stock(ManualClock clock) {
        this.clock = clock;
    }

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
