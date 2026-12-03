package dev.resilience4cata.micronaut.features;

import dev.resilience4cata.annotation.Bulkhead;
import io.micronaut.context.annotation.Requires;
import jakarta.inject.Singleton;

@Requires(env = "features")
// tag::micronaut-feature-bulkhead[]
@Singleton
public class ReportService {

    private final RemoteApi renderer;

    public ReportService(RemoteApi renderer) {
        this.renderer = renderer;
    }

    @Bulkhead(name = "reports", maxConcurrent = 2) // two renders at a time; a third caller is rejected at once
    public String render(String id) {
        return renderer.get("/reports/" + id);
    }
}
// end::micronaut-feature-bulkhead[]
