package dev.resilience4cata.nativeimage.springboot3.features;

import dev.resilience4cata.ContextPropagator;
import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.nativeimage.scenarios.FeatureApi;
import dev.resilience4cata.nativeimage.scenarios.FeatureBackend;
import dev.resilience4cata.nativeimage.scenarios.FeatureCalls;
import dev.resilience4cata.nativeimage.scenarios.FeatureContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The 1.4.0 features' beans. The context propagator is a {@link ContextPropagator} bean, which the integration
 * registers on the registry it builds.
 */
@Configuration(proxyBeanMethods = false)
public class FeatureConfiguration {

    @Bean
    FeatureBackend featureBackend() {
        return new FeatureBackend();
    }

    @Bean
    ContextPropagator featureContextPropagator() {
        return FeatureContext.PROPAGATOR;
    }

    @Bean
    FeatureApi featureApi(ResilienceRegistry registry, FeatureBackend backend, FeatureCalls calls) {
        return new FeatureApi(registry, backend, calls);
    }
}
