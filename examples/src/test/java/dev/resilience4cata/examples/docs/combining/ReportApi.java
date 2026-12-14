package dev.resilience4cata.examples.docs.combining;

import dev.resilience4cata.BulkheadFullException;
import dev.resilience4cata.annotation.Bulkhead;
import dev.resilience4cata.annotation.Fallback;
import dev.resilience4cata.annotation.Timeout;

/** A slow dependency: a bulkhead and a timeout keep it from taking every thread. */
public interface ReportApi {

    // tag::combining-bulkhead[]
    @Bulkhead(name = "reports", maxConcurrent = 10)
    @Timeout("5s")
    @Fallback(method = "reportLater")
    String report(String id);

    default String reportLater(String id, BulkheadFullException full) {
        return "report " + id + " is queued";
    }
    // end::combining-bulkhead[]
}
