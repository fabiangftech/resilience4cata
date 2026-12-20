package dev.resilience4cata.loadtest.quarkus.smallrye;

import dev.resilience4cata.loadtest.common.Outcome;
import io.smallrye.common.annotation.RunOnVirtualThread;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.eclipse.microprofile.faulttolerance.exceptions.BulkheadException;
import org.eclipse.microprofile.faulttolerance.exceptions.CircuitBreakerOpenException;
import org.eclipse.microprofile.faulttolerance.exceptions.TimeoutException;

/**
 * Quarkus REST (requests on virtual threads) with SmallRye Fault Tolerance: the resource calls
 * {@link DownstreamCalls}.
 */
@Path("/")
@Produces(MediaType.TEXT_PLAIN)
public class WorkResource {

    private final DownstreamCalls calls;

    /**
     * Creates the resource.
     *
     * @param calls the protected downstream call
     */
    public WorkResource(DownstreamCalls calls) {
        this.calls = calls;
    }

    /**
     * The protected downstream call.
     *
     * @return the downstream body, or the outcome of the failure
     */
    @GET
    @Path("work")
    @RunOnVirtualThread
    public Response work() {
        try {
            return Response.ok(calls.call()).build();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return failure(Outcome.ERROR);
        } catch (CircuitBreakerOpenException | BulkheadException e) {
            return failure(Outcome.REJECTED);
        } catch (TimeoutException e) {
            return failure(Outcome.TIMED_OUT);
        } catch (RuntimeException e) {
            return failure(Outcome.ofOther(e));
        }
    }

    private static Response failure(Outcome outcome) {
        return Response.status(outcome.status()).entity(outcome.name()).build();
    }

    /**
     * Readiness, for the load generator.
     *
     * @return UP
     */
    @GET
    @Path("health")
    public String health() {
        return "UP";
    }
}
