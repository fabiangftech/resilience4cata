package dev.resilience4cata.nativeimage.plainjava.scenarios;

import dev.resilience4cata.nativeimage.scenarios.ScenarioCatalog;
import java.io.IOException;
import java.net.URI;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;

/**
 * The shared scenarios against the plain Java application, on the JVM and inside the native image. With no framework
 * there is no health check, metrics or endpoint: those scenarios are skipped.
 */
class PlainJavaScenariosTest extends ScenarioCatalog {

    private static ScenarioServer server;

    @BeforeAll
    static void start() throws IOException {
        server = ScenarioServer.start();
    }

    @AfterAll
    static void stop() {
        server.close();
    }

    @Override
    protected URI base() {
        return server.uri();
    }

    @Override
    protected Management management() {
        return Management.NONE;
    }
}
