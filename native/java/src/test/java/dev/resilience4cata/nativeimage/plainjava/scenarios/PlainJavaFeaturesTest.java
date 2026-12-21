package dev.resilience4cata.nativeimage.plainjava.scenarios;

import dev.resilience4cata.nativeimage.scenarios.FeatureCatalog;
import java.io.IOException;
import java.net.URI;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;

/**
 * The 1.4.0 features against the plain Java application, on the JVM and inside the native image. With no framework
 * there are no metrics: that part is skipped. The event history is the server's own route, written with
 * {@code EventHistory.toMap}.
 */
class PlainJavaFeaturesTest extends FeatureCatalog {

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
    protected @Nullable String metrics() {
        return null;
    }

    @Override
    protected String events() {
        return "/features/events";
    }
}
