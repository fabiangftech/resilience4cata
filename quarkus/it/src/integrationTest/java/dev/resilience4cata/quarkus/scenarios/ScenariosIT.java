package dev.resilience4cata.quarkus.scenarios;

import dev.resilience4cata.nativeimage.scenarios.ScenarioCatalog;
import io.quarkus.test.junit.QuarkusIntegrationTest;
import io.restassured.RestAssured;
import java.net.URI;

/**
 * The shared scenarios against the packaged Quarkus application: the jar with {@code quarkusIntTest}, the native image
 * with {@code testNative}. Quarkus has no resilience4cata endpoint outside dev mode (the Dev UI): that scenario is
 * skipped.
 */
@QuarkusIntegrationTest
class ScenariosIT extends ScenarioCatalog {

    @Override
    protected URI base() {
        return URI.create("http://localhost:" + RestAssured.port);
    }

    @Override
    protected Management management() {
        return new Management("/q/health/ready", "/q/metrics", "r4c_circuitbreaker_state", null);
    }
}
