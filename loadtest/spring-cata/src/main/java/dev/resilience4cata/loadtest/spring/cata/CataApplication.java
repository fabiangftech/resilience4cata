package dev.resilience4cata.loadtest.spring.cata;

import dev.resilience4cata.CallRejectedException;
import dev.resilience4cata.CallTimeoutException;
import dev.resilience4cata.loadtest.common.Outcome;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Spring Boot MVC (Tomcat, virtual threads) with resilience4cata-spring: the controller calls {@link DownstreamCalls}.
 */
@SpringBootApplication
@RestController
public class CataApplication {

    private final DownstreamCalls calls;

    /**
     * Creates the controller.
     *
     * @param calls the protected downstream call
     */
    public CataApplication(DownstreamCalls calls) {
        this.calls = calls;
    }

    /**
     * Starts the service.
     *
     * @param args Spring Boot's arguments
     */
    public static void main(String[] args) {
        SpringApplication.run(CataApplication.class, args);
    }

    /**
     * The protected downstream call.
     *
     * @return the downstream body, or the outcome of the failure
     */
    @GetMapping("/work")
    public ResponseEntity<String> work() {
        try {
            return ResponseEntity.ok(calls.call());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return failure(Outcome.ERROR);
        } catch (CallRejectedException e) {
            return failure(Outcome.REJECTED);
        } catch (CallTimeoutException e) {
            return failure(Outcome.TIMED_OUT);
        } catch (RuntimeException e) {
            return failure(Outcome.ofOther(e));
        }
    }

    private static ResponseEntity<String> failure(Outcome outcome) {
        return ResponseEntity.status(outcome.status()).body(outcome.name());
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
