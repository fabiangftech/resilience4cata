package dev.resilience4cata.spring.features;

import dev.resilience4cata.annotation.Bulkhead;
import dev.resilience4cata.spring.features.Backends.ReportRenderer;
import org.springframework.stereotype.Service;

// tag::spring-feature-bulkhead[]
@Service
public class ReportService {

    private final ReportRenderer renderer;

    public ReportService(ReportRenderer renderer) {
        this.renderer = renderer;
    }

    @Bulkhead(name = "reports")   // slow renders may not take every request thread
    public String render(String reportId) {
        return renderer.render(reportId);
    }
}
// end::spring-feature-bulkhead[]
