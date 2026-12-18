package dev.resilience4cata.loadtest.micronaut.baseline;

import dev.resilience4cata.loadtest.common.DownstreamClient;
import dev.resilience4cata.loadtest.common.Outcome;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.runtime.Micronaut;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;

/**
 * Micronaut 4 (Netty, requests on virtual threads) without resilience: the controller calls the stub through the JDK
 * HttpClient, with nothing in between but the client's own 2 s backstop timeout.
 */
@Controller
@ExecuteOn(TaskExecutors.VIRTUAL)
public class BaselineApplication {

    private final DownstreamClient client = DownstreamClient.fromEnvironment();

    /**
     * Starts the service.
     *
     * @param args Micronaut's arguments
     */
    public static void main(String[] args) {
        Micronaut.run(BaselineApplication.class, args);
    }

    /**
     * The downstream call.
     *
     * @return the downstream body, or the outcome of the failure
     */
    @Get("/work")
    public HttpResponse<String> work() {
        try {
            return HttpResponse.ok(client.call());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return failure(Outcome.ERROR);
        } catch (RuntimeException e) {
            return failure(Outcome.ofOther(e));
        }
    }

    private static HttpResponse<String> failure(Outcome outcome) {
        return HttpResponse.<String>status(HttpStatus.valueOf(outcome.status())).body(outcome.name());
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
