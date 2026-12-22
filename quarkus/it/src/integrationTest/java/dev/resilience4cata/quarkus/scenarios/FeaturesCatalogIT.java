package dev.resilience4cata.quarkus.scenarios;

import dev.resilience4cata.nativeimage.scenarios.FeatureCatalog;
import io.quarkus.test.junit.QuarkusIntegrationTest;
import io.restassured.RestAssured;
import java.net.URI;
import org.jspecify.annotations.Nullable;

/**
 * The 1.4.0 features against the packaged Quarkus application (the jar with {@code quarkusIntTest}, the native image
 * with {@code testNative}), as the other native applications run them: the guide's request deadline interceptor, the
 * attempt counts, the event history read from the {@code ResilienceEvents} bean, and context propagation through a
 * {@code ContextPropagator} bean. Quarkus serves its metrics only as Prometheus text, which the catalog does not read:
 * that part is skipped (AttemptMetricsTest checks the export on the JVM).
 */
@QuarkusIntegrationTest
class FeaturesCatalogIT extends FeatureCatalog {

    @Override
    protected URI base() {
        return URI.create("http://localhost:" + RestAssured.port);
    }

    @Override
    protected @Nullable String metrics() {
        return null;
    }

    @Override
    protected String events() {
        return "/features/events";
    }
}
