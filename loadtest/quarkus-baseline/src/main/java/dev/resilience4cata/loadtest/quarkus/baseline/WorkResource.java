package dev.resilience4cata.loadtest.quarkus.baseline;

import dev.resilience4cata.loadtest.common.DownstreamClient;
import dev.resilience4cata.loadtest.common.Outcome;
import io.smallrye.common.annotation.RunOnVirtualThread;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

/**
 * Quarkus REST (requests on virtual threads) without resilience: the resource calls the stub through the JDK
 * HttpClient, with nothing in between but the client's own 2 s backstop timeout.
 */
@Path("/")
@Produces(MediaType.TEXT_PLAIN)
public class WorkResource {

    private final DownstreamClient client = DownstreamClient.fromEnvironment();

    /**
     * The downstream call.
     *
     * @return the downstream body, or the outcome of the failure
     */
    @GET
    @Path("work")
    @RunOnVirtualThread
    public Response work() {
        try {
            return Response.ok(client.call()).build();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return failure(Outcome.ERROR);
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
