package dev.resilience4cata.quarkus.features;

import dev.resilience4cata.annotation.Bulkhead;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

// tag::quarkus-feature-bulkhead[]
@ApplicationScoped
public class ReportRenderer {

    @Inject
    PartnerApi partner;

    @Bulkhead(name = "feature-reports", maxConcurrent = 2) // at most 2 worker threads in slow reports
    public String render(String id) {
        return partner.get("/reports/" + id);
    }
}
// end::quarkus-feature-bulkhead[]
