package dev.resilience4cata.quarkus.scenarios;

import dev.resilience4cata.ContextPropagator;
import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.nativeimage.scenarios.FeatureApi;
import dev.resilience4cata.nativeimage.scenarios.FeatureBackend;
import dev.resilience4cata.nativeimage.scenarios.FeatureCalls;
import dev.resilience4cata.nativeimage.scenarios.FeatureContext;
import jakarta.enterprise.inject.Produces;
import jakarta.inject.Singleton;

/**
 * The 1.4.0 features' beans. The context propagator is a {@link ContextPropagator} bean, which the extension registers
 * on the registry as it does every such bean.
 */
public class FeatureBeans {

    @Produces
    @Singleton
    FeatureBackend featureBackend() {
        return new FeatureBackend();
    }

    @Produces
    @Singleton
    ContextPropagator featureContextPropagator() {
        return FeatureContext.PROPAGATOR;
    }

    @Produces
    @Singleton
    FeatureApi featureApi(ResilienceRegistry registry, FeatureBackend backend, FeatureCalls calls) {
        return new FeatureApi(registry, backend, calls);
    }
}
