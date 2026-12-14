package dev.resilience4cata.examples.docs.combining;

import dev.resilience4cata.CallTimeoutException;
import dev.resilience4cata.annotation.Retry;
import dev.resilience4cata.annotation.Timeout;
import java.io.IOException;

/** Step 2: a timeout on each attempt. */
public interface InventoryTimeout {

    // tag::combining-timeout[]
    @Retry(maxAttempts = 3, delay = "200ms", retryOn = {IOException.class, CallTimeoutException.class})
    @Timeout("1s")
    String availability(String sku) throws IOException;
    // end::combining-timeout[]
}
