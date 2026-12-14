package dev.resilience4cata.quarkus.features;

import dev.resilience4cata.annotation.Bulkhead;
import dev.resilience4cata.annotation.Timeout;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

// tag::quarkus-feature-bulkhead-combined[]
@ApplicationScoped
public class ExportJobs {

    @Inject
    PartnerApi partner;

    @Bulkhead(name = "feature-exports", maxConcurrent = 1) // one export at a time
    @Timeout("5s")                                         // and never longer than 5 s in the slot
    public String export(String id) {
        return partner.get("/exports/" + id);
    }
}
// end::quarkus-feature-bulkhead-combined[]
