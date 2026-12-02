package dev.resilience4cata.nativeimage.spring.scenarios;

import dev.resilience4cata.nativeimage.scenarios.ScenarioCatalog;
import java.net.URI;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

/** The shared scenarios against the Spring Boot application, on the JVM and inside the native image. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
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
