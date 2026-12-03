package dev.resilience4cata.nativeimage.micronaut4.scenarios;

import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.nativeimage.scenarios.ScenarioApi;
import dev.resilience4cata.nativeimage.scenarios.ScenarioBackend;
import dev.resilience4cata.nativeimage.scenarios.ScenarioCalls;
import dev.resilience4cata.nativeimage.scenarios.ScenarioListener;
import io.micronaut.context.annotation.Factory;
import jakarta.inject.Singleton;

/** The shared scenarios' beans; the listener is registered with the registry as every EventListener bean is. */
@Factory
public class ScenarioFactory {

    @Singleton
    ScenarioBackend scenarioBackend() {
        return new ScenarioBackend();
    }

    @Singleton
    ScenarioListener scenarioListener() {
        return new ScenarioListener();
    }

    @Singleton
    ScenarioApi scenarioApi(ResilienceRegistry registry, ScenarioBackend backend, ScenarioCalls calls,
            ScenarioListener listener) {
        return new ScenarioApi(registry, backend, calls, listener);
    }
}
