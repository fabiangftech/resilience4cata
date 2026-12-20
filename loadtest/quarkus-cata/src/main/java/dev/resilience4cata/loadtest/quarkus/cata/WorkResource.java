package dev.resilience4cata.loadtest.quarkus.cata;

import dev.resilience4cata.CallRejectedException;
import dev.resilience4cata.CallTimeoutException;
import dev.resilience4cata.loadtest.common.Outcome;
import io.smallrye.common.annotation.RunOnVirtualThread;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

/**
 * Quarkus REST (requests on virtual threads) with the resilience4cata extension: the resource calls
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
        } catch (CallRejectedException e) {
            return failure(Outcome.REJECTED);
        } catch (CallTimeoutException e) {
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
