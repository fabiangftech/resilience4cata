package dev.resilience4cata.micronaut.features;

import dev.resilience4cata.CallNotPermittedException;
import dev.resilience4cata.annotation.CircuitBreaker;
import dev.resilience4cata.annotation.Fallback;
import dev.resilience4cata.annotation.Retry;
import io.micronaut.context.annotation.Requires;
import jakarta.inject.Singleton;

@Requires(env = "features")
// tag::micronaut-feature-circuit-breaker-combined[]
@Singleton
public class StockService {

    private final RemoteApi warehouse;

    public StockService(RemoteApi warehouse) {
        this.warehouse = warehouse;
    }

    @Fallback(method = "unknownStock")
    @Retry(maxAttempts = 2, delay = "100ms")
    @CircuitBreaker(name = "warehouse", windowSize = 10, minimumCalls = 4) // records every attempt
    public String level(String sku) {
        return warehouse.get("/levels/" + sku);
    }

    protected String unknownStock(String sku, CallNotPermittedException open) { // only while the breaker is open
        return "unknown";
    }
}
// end::micronaut-feature-circuit-breaker-combined[]
