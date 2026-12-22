package dev.resilience4cata.nativeimage.micronaut4.features;

import dev.resilience4cata.nativeimage.scenarios.FeatureApi;
import io.micronaut.http.MediaType;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.Post;
import io.micronaut.http.annotation.Produces;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;

/** The routes of {@link FeatureApi} but the deadline's ({@link DeadlineController}); blocking calls off the event loop. */
@Controller("/features")
@ExecuteOn(TaskExecutors.BLOCKING)
@Produces(MediaType.TEXT_PLAIN)
public class FeatureController {

    private final FeatureApi api;

    public FeatureController(FeatureApi api) {
        this.api = api;
    }

    @Post("/reset")
    public String reset() {
        return api.reset();
    }

    @Post("/backend/failures/{count}")
    public String fail(int count) {
        return api.fail(count);
    }

    @Get("/backend/calls")
    public String calls() {
        return api.calls();
    }

    @Get("/beans")
    public String beans() {
        return api.beans();
    }

    @Get("/breaker/{id}")
    public String breaker(String id) {
        return api.breaker(id);
    }

    @Get("/attempts/stats")
    public String attemptStats() {
        return api.attemptStats();
    }

    @Get("/context")
    public String context() {
        return api.context();
    }

    @Get("/{name}")
    public String run(String name) {
        return api.run(name);
    }
}
