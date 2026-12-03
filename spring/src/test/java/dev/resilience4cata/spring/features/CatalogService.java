package dev.resilience4cata.spring.features;

import static dev.resilience4cata.annotation.Layer.CIRCUIT_BREAKER;
import static dev.resilience4cata.annotation.Layer.RETRY;

import dev.resilience4cata.annotation.Bulkhead;
import dev.resilience4cata.annotation.CircuitBreaker;
import dev.resilience4cata.annotation.Fallback;
import dev.resilience4cata.annotation.PolicyOrder;
import dev.resilience4cata.annotation.Retry;
import dev.resilience4cata.annotation.Timeout;
import dev.resilience4cata.spring.features.Backends.CatalogClient;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Service;
import org.springframework.web.client.ResourceAccessException;

// tag::spring-feature-combining[]
@Service
public class CatalogService {

    private final CatalogClient catalog;
    private final Map<String, String> lastKnown = new ConcurrentHashMap<>();

    public CatalogService(CatalogClient catalog) {
        this.catalog = catalog;
    }

    @Fallback(method = "lastKnownProduct")
    @Retry(name = "catalog", maxAttempts = 3, delay = "100ms", retryOn = ResourceAccessException.class)
    @CircuitBreaker(name = "catalog")
    @Timeout("1s")
    @Bulkhead(name = "catalog", maxConcurrent = 20)
    @PolicyOrder({CIRCUIT_BREAKER, RETRY})   // the breaker records each operation once, not each attempt
    public String product(String sku) {
        String product = catalog.product(sku);
        lastKnown.put(sku, product);
        return product;
    }

    protected String lastKnownProduct(String sku, Exception failure) {
        return lastKnown.getOrDefault(sku, "unavailable");
    }
}
// end::spring-feature-combining[]
