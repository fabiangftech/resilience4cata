package dev.resilience4cata.examples.docs.bulkhead;

import static dev.resilience4cata.annotation.Layer.BULKHEAD;
import static dev.resilience4cata.annotation.Layer.RETRY;

import dev.resilience4cata.annotation.Bulkhead;
import dev.resilience4cata.annotation.PolicyOrder;
import dev.resilience4cata.annotation.Retry;

/** Step 3: a bulkhead around the whole retry, so it counts jobs, not attempts. */
public interface ExportJobApi {

    // tag::bulkhead-step-3[]
    @Bulkhead(name = "export-jobs", maxConcurrent = 5)
    @Retry(maxAttempts = 3, delay = "1s")
    @PolicyOrder({BULKHEAD, RETRY})   // one slot per job, held across its attempts
    String submit(String reportId);
    // end::bulkhead-step-3[]
}
