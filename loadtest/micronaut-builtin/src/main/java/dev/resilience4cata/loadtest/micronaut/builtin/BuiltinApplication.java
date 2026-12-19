package dev.resilience4cata.loadtest.micronaut.builtin;

import dev.resilience4cata.loadtest.common.DownstreamException;
import dev.resilience4cata.loadtest.common.Outcome;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.retry.exception.CircuitOpenException;
import io.micronaut.runtime.Micronaut;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;
import java.net.http.HttpTimeoutException;

/**
 * Micronaut 4 (Netty, requests on virtual threads) with Micronaut's own {@code @CircuitBreaker}: the controller calls
 * {@link DownstreamCalls}. A failure caused by the HttpClient's 100 ms request timeout, which stands in for the timeout
 * policy Micronaut lacks, counts as a timeout.
 */
@Controller
@ExecuteOn(TaskExecutors.VIRTUAL)
public class BuiltinApplication {

    private final DownstreamCalls calls;

    /**
     * Creates the controller.
     *
     * @param calls the protected downstream call
     */
    public BuiltinApplication(DownstreamCalls calls) {
        this.calls = calls;
    }

    /**
     * Starts the service.
     *
     * @param args Micronaut's arguments
     */
    public static void main(String[] args) {
        Micronaut.run(BuiltinApplication.class, args);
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
        } catch (CircuitOpenException e) {
            return failure(Outcome.REJECTED);
        } catch (DownstreamException e) {
            return failure(e.getCause() instanceof HttpTimeoutException ? Outcome.TIMED_OUT : Outcome.FAILED);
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
