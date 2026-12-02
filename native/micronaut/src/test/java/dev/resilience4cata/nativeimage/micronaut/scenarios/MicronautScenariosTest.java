package dev.resilience4cata.nativeimage.micronaut.scenarios;

import dev.resilience4cata.nativeimage.scenarios.ScenarioApi;
import dev.resilience4cata.nativeimage.scenarios.ScenarioCatalog;
import io.micronaut.context.annotation.Property;
import io.micronaut.runtime.server.EmbeddedServer;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import java.net.URI;

/**
 * The shared scenarios against the Micronaut application, on the JVM and inside the native image. Their configuration
 * is the test's own: the scenario classes are test sources, so the application's YAML (the main image, measured by
 * native:footprint) names none of their instances.
 */
@MicronautTest
@Property(name = "resilience4cata.instances.scenario-configured.retry.max-attempts", value = "3")
@Property(name = "resilience4cata.micronaut.health.down-when-open", value = ScenarioApi.BREAKER)
@Property(name = "endpoints.resilience4cata.write-sensitive", value = "false")
class MicronautScenariosTest extends ScenarioCatalog {

    @Inject
    EmbeddedServer server;

    @Override
    protected URI base() {
        return server.getURI();
    }

    @Override
    protected Management management() {
        return new Management("/health", "/metrics/r4c.circuitbreaker.state", "r4c.circuitbreaker.state",
                "/resilience4cata");
    }
}
