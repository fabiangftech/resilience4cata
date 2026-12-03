package dev.resilience4cata.nativeimage.springboot3.scenarios;

import dev.resilience4cata.nativeimage.scenarios.ScenarioApi;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The routes of {@link ScenarioApi}. */
@RestController
@RequestMapping("/scenarios")
public class ScenarioController {

    private final ScenarioApi api;

    public ScenarioController(ScenarioApi api) {
        this.api = api;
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

    @GetMapping("/backend/held")
    public String held() {
        return api.held();
    }

    @PostMapping("/backend/release")
    public String release() {
        return api.release();
    }

    @GetMapping("/beans")
    public String beans() {
        return api.beans();
    }

    @GetMapping("/rate/permits")
    public String permits() {
        return api.permits();
    }

    @GetMapping("/breaker/transitions")
    public String transitions() {
        return api.transitions();
    }

    @PostMapping("/breaker/force-open")
    public String forceOpen() {
        return api.forceOpen();
    }

    @GetMapping("/{name}")
    public String run(@PathVariable String name) {
        return api.run(name);
    }
}
