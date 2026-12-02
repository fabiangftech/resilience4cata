package dev.resilience4cata.quarkus.scenarios;

import dev.resilience4cata.nativeimage.scenarios.ScenarioApi;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;

/** The routes of {@link ScenarioApi}; Quarkus REST runs these blocking methods on worker threads. */
@Path("/scenarios")
@Produces(MediaType.TEXT_PLAIN)
public class ScenarioResource {

    @Inject
    ScenarioApi api;

    @POST
    @Path("/reset")
    public String reset() {
        return api.reset();
    }

    @POST
    @Path("/backend/failures/{count}")
    public String fail(@PathParam("count") int count) {
        return api.fail(count);
    }

    @GET
    @Path("/backend/calls")
    public String calls() {
        return api.calls();
    }

    @GET
    @Path("/backend/held")
    public String held() {
        return api.held();
    }

    @POST
    @Path("/backend/release")
    public String release() {
        return api.release();
    }

    @GET
    @Path("/beans")
    public String beans() {
        return api.beans();
    }

    @GET
    @Path("/rate/permits")
    public String permits() {
        return api.permits();
    }

    @GET
    @Path("/breaker/transitions")
    public String transitions() {
        return api.transitions();
    }

    @POST
    @Path("/breaker/force-open")
    public String forceOpen() {
        return api.forceOpen();
    }

    @GET
    @Path("/{name}")
    public String run(@PathParam("name") String name) {
        return api.run(name);
    }
}
