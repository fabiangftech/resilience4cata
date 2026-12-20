package dev.resilience4cata.loadtest.spring.baseline;

import dev.resilience4cata.loadtest.common.DownstreamClient;
import dev.resilience4cata.loadtest.common.Outcome;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Spring Boot MVC (Tomcat, virtual threads) without resilience: the controller calls the stub through the JDK
 * HttpClient, with nothing in between but the client's own 2 s backstop timeout.
 */
@SpringBootApplication
@RestController
public class BaselineApplication {

    private final DownstreamClient client = DownstreamClient.fromEnvironment();

    /**
     * Starts the service.
     *
     * @param args Spring Boot's arguments
     */
    public static void main(String[] args) {
        SpringApplication.run(BaselineApplication.class, args);
    }

    /**
     * The downstream call.
     *
     * @return the downstream body, or the outcome of the failure
     */
    @GetMapping("/work")
    public ResponseEntity<String> work() {
        try {
            return ResponseEntity.ok(client.call());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return ResponseEntity.status(Outcome.ERROR.status()).body(Outcome.ERROR.name());
        } catch (RuntimeException e) {
            Outcome outcome = Outcome.ofOther(e);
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
