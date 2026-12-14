package dev.resilience4cata.examples.docs.bulkhead;

import dev.resilience4cata.annotation.Bulkhead;

/** Step 1 of the bulkhead page's ladder: the defaults. */
public interface ExportApi {

    // tag::bulkhead-step-1[]
    @Bulkhead
    String export(String reportId);
    // end::bulkhead-step-1[]
}
