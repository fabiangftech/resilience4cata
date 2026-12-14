package dev.resilience4cata.examples.docs.combining;

import dev.resilience4cata.annotation.Retry;
import java.io.IOException;

/** Step 1 of docs/en/guides/combining.md: a retry alone. */
public interface InventoryRetry {

    // tag::combining-retry[]
    @Retry(maxAttempts = 3, delay = "200ms", retryOn = IOException.class)
    String availability(String sku) throws IOException;
    // end::combining-retry[]
}
