package dev.resilience4cata.loadtest.micronaut.cata;

import dev.resilience4cata.CallRejectedException;
import dev.resilience4cata.CallTimeoutException;
import dev.resilience4cata.loadtest.common.Outcome;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.runtime.Micronaut;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;

/**
 * Micronaut 4 (Netty, requests on virtual threads) with resilience4cata-micronaut4: the controller calls
 * {@link DownstreamCalls}.
 */
@Controller
@ExecuteOn(TaskExecutors.VIRTUAL)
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
     * @param args Micronaut's arguments
     */
    public static void main(String[] args) {
        Micronaut.run(CataApplication.class, args);
    }

    /**
     * The protected downstream call.
     *
     * @return the downstream body, or the outcome of the failure
     */
    @Get("/work")
    public HttpResponse<String> work() {
        try {
            return HttpResponse.ok(calls.call());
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
