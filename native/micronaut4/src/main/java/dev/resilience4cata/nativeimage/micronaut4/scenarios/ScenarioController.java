package dev.resilience4cata.nativeimage.micronaut4.scenarios;

import dev.resilience4cata.nativeimage.scenarios.ScenarioApi;
import io.micronaut.http.MediaType;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.Post;
import io.micronaut.http.annotation.Produces;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;

/** The routes of {@link ScenarioApi}; blocking calls off the event loop. */
@Controller("/scenarios")
@ExecuteOn(TaskExecutors.BLOCKING)
@Produces(MediaType.TEXT_PLAIN)
public class ScenarioController {

    private final ScenarioApi api;

    public ScenarioController(ScenarioApi api) {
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

    @Get("/backend/held")
    public String held() {
        return api.held();
    }

    @Post("/backend/release")
    public String release() {
        return api.release();
    }

    @Get("/beans")
    public String beans() {
        return api.beans();
    }

    @Get("/rate/permits")
    public String permits() {
        return api.permits();
    }

    @Get("/breaker/transitions")
    public String transitions() {
        return api.transitions();
    }

    @Post("/breaker/force-open")
    public String forceOpen() {
        return api.forceOpen();
    }

    @Get("/{name}")
    public String run(String name) {
        return api.run(name);
    }
}
