package dev.resilience4cata.nativeimage.springboot3.features;

import dev.resilience4cata.CallTimeoutException;
import dev.resilience4cata.DeadlineExceededException;
import dev.resilience4cata.nativeimage.scenarios.FeatureApi;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The routes of {@link FeatureApi}, and {@code /features/context/observed}, which calls it inside a Micrometer
 * observation. Out of time, the guide's 504.
 */
@RestController
@RequestMapping("/features")
public class FeatureController {

    /** The observation that the retry's second attempt sees through MicrometerContextPropagator. */
    public static final String OBSERVATION = "feature-observation";

    private final FeatureApi api;
    private final ObservationRegistry observations;

    public FeatureController(FeatureApi api, ObservationRegistry observations) {
        this.api = api;
        this.observations = observations;
    }

    @PostMapping("/reset")
    public String reset() {
        return api.reset();
    }

    @PostMapping("/backend/failures/{count}")
    public String fail(@PathVariable int count) {
        return api.fail(count);
    }

    @GetMapping("/backend/calls")
    public String calls() {
        return api.calls();
    }

    @GetMapping("/beans")
    public String beans() {
        return api.beans();
    }

    @GetMapping("/breaker/{id}")
    public String breaker(@PathVariable String id) {
        return api.breaker(id);
    }

    @GetMapping("/attempts/stats")
    public String attemptStats() {
        return api.attemptStats();
    }

    @GetMapping("/context")
    public String context() {
        return api.context();
    }

    @GetMapping("/context/observed")
    public String observed() {
        return Observation.createNotStarted(OBSERVATION, observations).observe(api::context);
    }

    @GetMapping("/deadline/{name}")
    public String underRequestDeadline(@PathVariable String name) {
        return api.underRequestDeadline(name);
    }

    @GetMapping("/{name}")
    public String run(@PathVariable String name) {
        return api.run(name);
    }

    /** The guide's 504, here for this controller only (and for a timeout the deadline cut too). */
    @ExceptionHandler({DeadlineExceededException.class, CallTimeoutException.class})
    ProblemDetail outOfTime(RuntimeException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.GATEWAY_TIMEOUT, e.getMessage());
    }
}
