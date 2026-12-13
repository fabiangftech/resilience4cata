package dev.resilience4cata.spring.soak;

import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.soak.HttpSoak;
import dev.resilience4cata.soak.Soak;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.URI;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootVersion;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

/**
 * A Spring MVC application on Tomcat with virtual threads (one new thread per request, each registered with the
 * timeout watchdog), the registry's metrics in Boot's meter registry, Micrometer's context propagation turned on, and
 * the events history, health and resilience4cata endpoints read once a second, under {@link HttpSoak}'s load for
 * {@code -Psoak.duration}. Besides the heap and the library's threads, the meters and the policy instances must stop
 * changing once the load is warm (a few meters appear with the first event of their kind), although every request
 * creates a request-scoped instance.
 */
@SpringBootTest(classes = SpringSoakTest.App.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.main.web-application-type=servlet", "spring.threads.virtual.enabled=true",
                "resilience4cata.spring.context-propagation.enabled=true",
                "resilience4cata.spring.events.buffer-size=50",
                "management.endpoints.web.exposure.include=health,resilience4cata,resilience4cataevents",
                "management.endpoint.health.show-details=always", "logging.level.root=warn"})
class SpringSoakTest {

    @SpringBootApplication(scanBasePackageClasses = SpringSoakTest.class)
    static class App {
    }

    @LocalServerPort
    int port;

    @Autowired
    ResilienceRegistry registry;

    @Autowired
    MeterRegistry meters;

    @Autowired
    Downstream downstream;

    @Test
    void nothingGrowsUnderALongLoad() throws Exception {
        Soak soak = Soak.fromSystemProperties("Spring Boot " + SpringBootVersion.getVersion())
                // a meter appears with the first event of its kind, which may be rare (a bulkhead rejection)
                .bounded("r4c meters", () -> (int) meters.getMeters().stream()
                        .filter(m -> m.getId().getName().startsWith("r4c.")).count(), 8)
                .constant("policy instances", () -> HttpSoak.instances(registry));
        HttpSoak.run(soak, URI.create("http://localhost:" + port + "/"), downstream,
                List.of("actuator/health", "actuator/resilience4cata", "actuator/resilience4cataevents"));
    }
}
