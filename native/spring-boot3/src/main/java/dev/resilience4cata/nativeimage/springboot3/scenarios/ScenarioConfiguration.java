package dev.resilience4cata.nativeimage.springboot3.scenarios;

import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.nativeimage.scenarios.ScenarioApi;
import dev.resilience4cata.nativeimage.scenarios.ScenarioBackend;
import dev.resilience4cata.nativeimage.scenarios.ScenarioCalls;
import dev.resilience4cata.nativeimage.scenarios.ScenarioListener;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The shared scenarios' beans; the listener is registered with the registry as every EventListener bean is. */
@Configuration(proxyBeanMethods = false)
public class ScenarioConfiguration {

    @Bean
    ScenarioBackend scenarioBackend() {
        return new ScenarioBackend();
    }

    @Bean
    ScenarioListener scenarioListener() {
        return new ScenarioListener();
    }

    @Bean
    ScenarioApi scenarioApi(ResilienceRegistry registry, ScenarioBackend backend, ScenarioCalls calls,
            ScenarioListener listener) {
        return new ScenarioApi(registry, backend, calls, listener);
    }
}
