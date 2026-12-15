package dev.resilience4cata.examples.docs.deadlines;

import dev.resilience4cata.annotation.Backoff;
import dev.resilience4cata.annotation.Jitter;
import dev.resilience4cata.annotation.Retry;
import dev.resilience4cata.annotation.Timeout;

/** The two clients of the nested example in docs/en/guides/deadlines.md. */
final class OrderClients {

    private OrderClients() {
    }

    // tag::deadline-nested-clients[]
    public interface InventoryClient {
        @Timeout("1s")
        String reserve(String sku);
    }

    public interface PaymentsClient {
        @Retry(maxAttempts = 3, delay = "100ms", backoff = Backoff.FIXED, jitter = Jitter.NONE)
        @Timeout("500ms")
        String charge(String card);
    }
    // end::deadline-nested-clients[]
}
