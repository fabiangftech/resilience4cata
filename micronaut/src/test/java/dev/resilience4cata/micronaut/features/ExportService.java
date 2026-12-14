package dev.resilience4cata.micronaut.features;

import dev.resilience4cata.annotation.Bulkhead;
import dev.resilience4cata.annotation.CircuitBreaker;
import io.micronaut.context.annotation.Requires;
import jakarta.inject.Singleton;

@Requires(env = "features")
// tag::micronaut-feature-bulkhead-combined[]
@Singleton
public class ExportService {

    private final RemoteApi storage;

    public ExportService(RemoteApi storage) {
        this.storage = storage;
    }

    @CircuitBreaker(name = "exports", windowSize = 10, minimumCalls = 5) // counts the storage's failures...
    @Bulkhead(name = "exports", maxConcurrent = 2)                     // ...never a full bulkhead
    public String upload(String file) {
        return storage.get("/uploads/" + file);
    }
}
// end::micronaut-feature-bulkhead-combined[]
