package dev.resilience4cata.spring.features;

import dev.resilience4cata.BulkheadFullException;
import dev.resilience4cata.annotation.Bulkhead;
import dev.resilience4cata.annotation.Fallback;
import dev.resilience4cata.annotation.Timeout;
import dev.resilience4cata.spring.features.CombinedBackends.ExportClient;
import org.springframework.stereotype.Service;

@Service
public class ExportService {

    private final ExportClient exports;

    public ExportService(ExportClient exports) {
        this.exports = exports;
    }

    // tag::spring-feature-bulkhead-combined[]
    @Bulkhead(name = "exports", maxConcurrent = 2)
    @Timeout("10s")                      // outside the bulkhead: a slot is held only while the export runs
    @Fallback(method = "exportLater")
    public String export(String id) {
        return exports.export(id);
    }

    protected String exportLater(String id, BulkheadFullException full) {
        return "export " + id + " queued";   // only when both slots are taken
    }
    // end::spring-feature-bulkhead-combined[]
}
