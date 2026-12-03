package dev.resilience4cata.spring.features;

import dev.resilience4cata.annotation.CircuitBreaker;
import dev.resilience4cata.spring.features.Backends.InventoryClient;
import org.springframework.stereotype.Service;

// tag::spring-feature-circuit-breaker[]
@Service
public class InventoryService {

    private final InventoryClient inventory;

    public InventoryService(InventoryClient inventory) {
        this.inventory = inventory;
    }

    @CircuitBreaker(name = "inventory")   // thresholds in application.yml
    public int stock(String sku) {
        return inventory.stock(sku);
    }
}
// end::spring-feature-circuit-breaker[]
