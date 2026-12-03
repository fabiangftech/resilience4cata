package dev.resilience4cata.nativeimage.springboot3.scenarios;

import dev.resilience4cata.nativeimage.scenarios.ScenarioApi;
import dev.resilience4cata.nativeimage.scenarios.ScenarioCatalog;
import java.net.URI;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

/**
 * The shared scenarios against the Spring Boot 3 application (resilience4cata-spring-boot3), on the JVM and inside the
 * native image, with the same configuration as the Spring Boot 4 application's test.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "resilience4cata.instances.scenario-configured.retry.max-attempts=3", // the annotation's 2 attempts become 3
        "resilience4cata.spring.health.down-when-open=" + ScenarioApi.BREAKER,
        "management.endpoint.resilience4cata.access=unrestricted" // the write operation: force-open and reset
})
class SpringBoot3ScenariosTest extends ScenarioCatalog {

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
