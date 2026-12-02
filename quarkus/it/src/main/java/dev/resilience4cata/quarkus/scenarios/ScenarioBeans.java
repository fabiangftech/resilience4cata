package dev.resilience4cata.quarkus.scenarios;

import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.nativeimage.scenarios.ScenarioApi;
import dev.resilience4cata.nativeimage.scenarios.ScenarioBackend;
import dev.resilience4cata.nativeimage.scenarios.ScenarioCalls;
import dev.resilience4cata.nativeimage.scenarios.ScenarioListener;
import jakarta.enterprise.inject.Produces;
import jakarta.inject.Singleton;

/** The shared scenarios' beans; the listener is registered with the registry as every EventListener bean is. */
public class ScenarioBeans {

    @Produces
    @Singleton
    ScenarioBackend scenarioBackend() {
        return new ScenarioBackend();
    }

    @Produces
    @Singleton
    ScenarioListener scenarioListener() {
        return new ScenarioListener();
    }

    @Produces
    @Singleton
    ScenarioApi scenarioApi(ResilienceRegistry registry, ScenarioBackend backend, ScenarioCalls calls,
            ScenarioListener listener) {
        return new ScenarioApi(registry, backend, calls, listener);
    }
}
