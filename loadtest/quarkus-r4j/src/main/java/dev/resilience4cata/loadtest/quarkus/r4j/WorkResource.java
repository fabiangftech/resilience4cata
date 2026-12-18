package dev.resilience4cata.loadtest.quarkus.r4j;

import dev.resilience4cata.loadtest.common.Outcome;
import dev.resilience4cata.loadtest.r4j.R4jOutcomes;
import io.smallrye.common.annotation.RunOnVirtualThread;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

/**
 * Quarkus REST (requests on virtual threads) with Resilience4j's core API: the resource calls {@link DownstreamCalls}.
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
        } catch (Exception e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            Outcome outcome = R4jOutcomes.of(e);
            return Response.status(outcome.status()).entity(outcome.name()).build();
        }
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
