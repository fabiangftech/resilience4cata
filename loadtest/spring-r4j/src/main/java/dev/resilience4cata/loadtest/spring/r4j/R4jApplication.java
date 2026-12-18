package dev.resilience4cata.loadtest.spring.r4j;

import dev.resilience4cata.loadtest.common.Outcome;
import dev.resilience4cata.loadtest.r4j.R4jOutcomes;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Spring Boot MVC (Tomcat, virtual threads) with resilience4j-spring-boot4: the controller calls
 * {@link DownstreamCalls} and waits for its future.
 */
@SpringBootApplication
@RestController
public class R4jApplication {

    private final DownstreamCalls calls;

    /**
     * Creates the controller.
     *
     * @param calls the protected downstream call
     */
    public R4jApplication(DownstreamCalls calls) {
        this.calls = calls;
    }

    /**
     * Starts the service.
     *
     * @param args Spring Boot's arguments
     */
    public static void main(String[] args) {
        SpringApplication.run(R4jApplication.class, args);
    }

    /**
     * The protected downstream call.
     *
     * @return the downstream body, or the outcome of the failure
     */
    @GetMapping("/work")
    public ResponseEntity<String> work() {
        try {
            return ResponseEntity.ok(calls.call().join());
        } catch (RuntimeException e) {
            Outcome outcome = R4jOutcomes.of(e);
            return ResponseEntity.status(outcome.status()).body(outcome.name());
        }
    }

    /**
     * Readiness, for the load generator.
     *
     * @return UP
     */
    @GetMapping("/health")
    public String health() {
        return "UP";
    }
}
