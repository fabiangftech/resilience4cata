package dev.resilience4cata.quarkus.scenarios;

import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.event.EventHistory;
import dev.resilience4cata.nativeimage.scenarios.FeatureApi;
import dev.resilience4cata.quarkus.deadlines.RequestDeadline;
import dev.resilience4cata.quarkus.runtime.ResilienceEvents;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;

/**
 * The routes of {@link FeatureApi}, next to the guide's own {@code /features} routes (FeatureResource), whose paths
 * none of these match. The deadline's routes run inside the guide's request deadline ({@link RequestDeadline}), whose
 * header is {@value FeatureApi#TIMEOUT_HEADER}. Quarkus serves the event history only in the Dev UI, so the routes
 * under {@code /features/events} read the {@link ResilienceEvents} bean, as the guide says an application can.
 */
@Path("/features")
@Produces(MediaType.TEXT_PLAIN)
public class FeatureCatalogResource {

    @Inject
    FeatureApi api;

    @Inject
    ResilienceEvents events;

    @Inject
    ResilienceRegistry registry;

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
    @Path("/beans")
    public String beans() {
        return api.beans();
    }

    @GET
    @Path("/breaker/{id}")
    public String breaker(@PathParam("id") String id) {
        return api.breaker(id);
    }

    @GET
    @Path("/attempts/stats")
    public String attemptStats() {
        return api.attemptStats();
    }

    @GET
    @Path("/context")
    public String context() {
        return api.context();
    }

    @GET
    @Path("/deadline/{name}")
    @RequestDeadline
    public String underRequestDeadline(@PathParam("name") String name) {
        return api.underRequestDeadline(name);
    }

    /** Every instance's last events, as {@link EventHistory#toMap()} prints them. */
    @GET
    @Path("/events")
    public String events() {
        return history().toMap().toString();
    }

    /** One instance's last events; 404 for an instance the registry does not know. */
    @GET
    @Path("/events/{id}")
    public String events(@PathParam("id") String id) {
        EventHistory history = history();
        if (!history.ids().contains(id) && registry.snapshot().only(id).isEmpty()) {
            throw new NotFoundException(id);
        }
        return history.toMap(id).toString();
    }

    @GET
    @Path("/{name}")
    public String run(@PathParam("name") String name) {
        return api.run(name);
    }

    private EventHistory history() {
        EventHistory history = events.history();
        if (history == null) {
            throw new NotFoundException("quarkus.resilience4cata.events.buffer-size is 0");
        }
        return history;
    }
}
