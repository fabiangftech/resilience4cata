package dev.resilience4cata.spring.features;

import dev.resilience4cata.annotation.CircuitBreaker;
import dev.resilience4cata.annotation.Retry;
import dev.resilience4cata.spring.features.CombinedBackends.WarehouseClient;
import org.springframework.stereotype.Service;
import org.springframework.web.client.ResourceAccessException;

@Service
public class WarehouseService {

    private final WarehouseClient warehouse;

    public WarehouseService(WarehouseClient warehouse) {
        this.warehouse = warehouse;
    }

    // tag::spring-feature-circuit-breaker-combined[]
    @Retry(name = "warehouse", maxAttempts = 2, delay = "100ms", retryOn = ResourceAccessException.class)
    @CircuitBreaker(name = "warehouse")   // inside the retry: it records every attempt
    public int available(String sku) {
        return warehouse.available(sku);
    }
    // end::spring-feature-circuit-breaker-combined[]
}
