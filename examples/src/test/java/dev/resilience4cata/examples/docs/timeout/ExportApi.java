package dev.resilience4cata.examples.docs.timeout;

import dev.resilience4cata.annotation.Timeout;

/** Step 2: the duration comes from a named configuration. */
public interface ExportApi {

    // tag::timeout-step-2[]
    @Timeout(config = "exports")   // the duration lives in the named config "exports"
    String export(String exportId);
    // end::timeout-step-2[]
}
