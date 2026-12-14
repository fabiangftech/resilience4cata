package dev.resilience4cata.micronaut.features;

import dev.resilience4cata.CallTimeoutException;
import dev.resilience4cata.annotation.Retry;
import dev.resilience4cata.annotation.Timeout;
import io.micronaut.context.annotation.Requires;
import jakarta.inject.Singleton;
import io.micronaut.http.client.exceptions.HttpClientException;
import io.micronaut.http.client.exceptions.HttpClientResponseException;

@Requires(env = "features")
// tag::micronaut-feature-retry-combined[]
@Singleton
public class InventoryService {

    private final RemoteApi inventory;

    public InventoryService(RemoteApi inventory) {
        this.inventory = inventory;
    }

    // no response (connection refused, reset) or no answer in time: try again; an HTTP error response: do not
    @Retry(name = "inventory", maxAttempts = 3, delay = "200ms",
            retryOn = {HttpClientException.class, CallTimeoutException.class},
            abortOn = HttpClientResponseException.class)
    @Timeout("1s") // per attempt
    public String stock(String sku) {
        return inventory.get("/stock/" + sku);
    }
}
// end::micronaut-feature-retry-combined[]
