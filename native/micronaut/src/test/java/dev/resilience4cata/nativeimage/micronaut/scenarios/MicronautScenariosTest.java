package dev.resilience4cata.nativeimage.micronaut.scenarios;

import dev.resilience4cata.nativeimage.scenarios.ScenarioCatalog;
import io.micronaut.runtime.server.EmbeddedServer;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import java.net.URI;

/** The shared scenarios against the Micronaut application, on the JVM and inside the native image. */
@MicronautTest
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
