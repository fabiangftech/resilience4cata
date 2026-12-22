package dev.resilience4cata.nativeimage.micronaut4.features;

import static org.assertj.core.api.Assertions.assertThat;

import dev.resilience4cata.nativeimage.scenarios.FeatureApi;
import dev.resilience4cata.nativeimage.scenarios.FeatureCatalog;
import io.micronaut.context.annotation.Property;
import io.micronaut.runtime.server.EmbeddedServer;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import java.net.URI;
import org.junit.jupiter.api.Test;

/**
 * The 1.4.0 features against the Micronaut 4 application (resilience4cata-micronaut4), on the JVM and inside the native
 * image, as {@code native:micronaut}'s MicronautFeaturesTest runs them on Micronaut 5: the guide's request deadline
 * interceptor, the attempt metrics, the {@code resilience4cataevents} endpoint, and context propagation through a
 * {@code ContextPropagator} bean and the integration's own propagator of {@code PropagatedContext}.
 */
@MicronautTest
@Property(name = "resilience4cata.instances." + FeatureApi.ATTEMPTS + ".retry.record-attempts", value = "true")
@Property(name = "resilience4cata.instances." + FeatureApi.ATTEMPTS + ".retry.record-latency", value = "true")
@Property(name = "resilience4cata.micronaut.events.buffer-size", value = "50")
@Property(name = "endpoints.resilience4cataevents.sensitive", value = "false")
class Micronaut4FeaturesTest extends FeatureCatalog {

    @Inject
    EmbeddedServer server;

    @Override
    protected URI base() {
        return server.getURI();
    }

    @Override
    protected String metrics() {
        return "/metrics";
    }

    @Override
    protected String events() {
        return "/resilience4cataevents";
    }

    /** Micronaut's PropagatedContext, with the request in it, reaches the attempt that starts on another thread. */
    @Test
    void theNextAttemptOfAnAsyncRetrySeesTheCallersRequest() throws Exception {
        assertThat(context(FeaturePolicies.MARK, "mark-9")).contains("thread-local=" + FeatureApi.CONTEXT_VALUE)
                .contains("request-mark=mark-9");
    }
}
