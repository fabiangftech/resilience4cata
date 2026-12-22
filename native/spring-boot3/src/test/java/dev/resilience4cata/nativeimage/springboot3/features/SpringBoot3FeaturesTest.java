package dev.resilience4cata.nativeimage.springboot3.features;

import static org.assertj.core.api.Assertions.assertThat;

import dev.resilience4cata.nativeimage.scenarios.FeatureApi;
import dev.resilience4cata.nativeimage.scenarios.FeatureCatalog;
import java.net.URI;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

/**
 * The 1.4.0 features against the Spring Boot 3 application (resilience4cata-spring-boot3), on the JVM and inside the
 * native image, as {@code native:spring}'s SpringFeaturesTest runs them on Spring Boot 4: the request deadline filter,
 * the attempt metrics on the actuator, the {@code resilience4cataevents} endpoint, and context propagation through a
 * {@code ContextPropagator} bean and, turned on, Micrometer's context propagation library.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "resilience4cata.instances." + FeatureApi.ATTEMPTS + ".retry.record-attempts=true",
        "resilience4cata.instances." + FeatureApi.ATTEMPTS + ".retry.record-latency=true",
        "resilience4cata.spring.events.buffer-size=50",
        "resilience4cata.spring.context-propagation.enabled=true",
        "management.endpoints.web.exposure.include=health,metrics,resilience4cata,resilience4cataevents"
})
class SpringBoot3FeaturesTest extends FeatureCatalog {

    @LocalServerPort
    int port;

    @Override
    protected URI base() {
        return URI.create("http://localhost:" + port);
    }

    @Override
    protected String metrics() {
        return "/actuator/metrics";
    }

    @Override
    protected String events() {
        return "/actuator/resilience4cataevents";
    }

    /** MicrometerContextPropagator carries the caller's observation into the attempt that starts on another thread. */
    @Test
    void theNextAttemptOfAnAsyncRetrySeesTheCallersObservation() throws Exception {
        assertThat(get("/features/context/observed").body()).contains("other-thread=true")
                .contains("thread-local=" + FeatureApi.CONTEXT_VALUE)
                .contains("observation=" + FeatureController.OBSERVATION);
    }
}
