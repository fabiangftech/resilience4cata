package dev.resilience4cata.nativeimage.micronaut4.features;

import dev.resilience4cata.nativeimage.scenarios.FeatureApi;
import io.micronaut.http.MediaType;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.Produces;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;

/** {@code /features/deadline/*}: every action runs inside the request's deadline, as in the guide. */
@Controller("/features/deadline")
@ExecuteOn(TaskExecutors.BLOCKING)
@Produces(MediaType.TEXT_PLAIN)
@RequestDeadline
public class DeadlineController {

    private final FeatureApi api;

    public DeadlineController(FeatureApi api) {
        this.api = api;
    }

    @Get("/{name}")
    public String underRequestDeadline(String name) {
        return api.underRequestDeadline(name);
    }
}
