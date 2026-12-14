package dev.resilience4cata.examples.docs.combining;

import dev.resilience4cata.annotation.Retry;
import dev.resilience4cata.annotation.Timeout;
import java.io.IOException;

/** Step 2 without CallTimeoutException in retryOn: a timeout ends the call. */
public interface InventoryRetryAndTimeoutOnlyIo {

    @Retry(maxAttempts = 3, delay = "200ms", retryOn = IOException.class)
    @Timeout("1s")
    String availability(String sku) throws IOException;
}
