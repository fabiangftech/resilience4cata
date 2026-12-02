package dev.resilience4cata.nativeimage.spring.scenarios;

import dev.resilience4cata.nativeimage.scenarios.ScenarioApi;
import dev.resilience4cata.nativeimage.scenarios.ScenarioCatalog;
import java.net.URI;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

/**
 * The shared scenarios against the Spring Boot application, on the JVM and inside the native image. Their configuration
 * is the test's own: the scenario classes are test sources, so the application's YAML (the main image, measured by
 * native:footprint) names none of their instances.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "resilience4cata.instances.scenario-configured.retry.max-attempts=3", // the annotation's 2 attempts become 3
        "resilience4cata.spring.health.down-when-open=" + ScenarioApi.BREAKER,
        "management.endpoint.resilience4cata.access=unrestricted" // the write operation: force-open and reset
})
class SpringScenariosTest extends ScenarioCatalog {

    @LocalServerPort
    int port;

    @Override
    protected URI base() {
        return URI.create("http://localhost:" + port);
    }

    @Override
    protected Management management() {
        return new Management("/actuator/health", "/actuator/metrics/r4c.circuitbreaker.state", "r4c.circuitbreaker.state",
                "/actuator/resilience4cata");
    }
}
