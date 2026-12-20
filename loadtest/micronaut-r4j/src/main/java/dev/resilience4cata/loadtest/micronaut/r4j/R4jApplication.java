package dev.resilience4cata.loadtest.micronaut.r4j;

import dev.resilience4cata.loadtest.common.Outcome;
import dev.resilience4cata.loadtest.r4j.R4jOutcomes;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.runtime.Micronaut;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;

/**
 * Micronaut 4 (Netty, requests on virtual threads) with resilience4j-micronaut: the controller calls
 * {@link DownstreamCalls} and waits for its future.
 */
@Controller
@ExecuteOn(TaskExecutors.VIRTUAL)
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
     * @param args Micronaut's arguments
     */
    public static void main(String[] args) {
        Micronaut.run(R4jApplication.class, args);
    }

    /**
     * The protected downstream call.
     *
     * @return the downstream body, or the outcome of the failure
     */
    @Get("/work")
    public HttpResponse<String> work() {
        try {
            return HttpResponse.ok(calls.call().join());
        } catch (RuntimeException e) {
            Outcome outcome = R4jOutcomes.of(e);
            return HttpResponse.<String>status(HttpStatus.valueOf(outcome.status())).body(outcome.name());
        }
    }

    /**
     * Readiness, for the load generator.
     *
     * @return UP
     */
    @Get("/health")
    public String health() {
        return "UP";
    }
}
