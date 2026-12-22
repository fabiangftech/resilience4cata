package dev.resilience4cata.nativeimage.micronaut4.features;

import dev.resilience4cata.ContextPropagator;
import dev.resilience4cata.DeadlineExceededException;
import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.nativeimage.scenarios.FeatureApi;
import dev.resilience4cata.nativeimage.scenarios.FeatureBackend;
import dev.resilience4cata.nativeimage.scenarios.FeatureCalls;
import dev.resilience4cata.nativeimage.scenarios.FeatureContext;
import io.micronaut.context.annotation.Factory;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.server.exceptions.ExceptionHandler;
import jakarta.inject.Singleton;

/**
 * The 1.4.0 features' beans. The context propagator is a {@link ContextPropagator} bean, which the integration
 * registers on the registry next to its own propagator of {@code PropagatedContext}; and the guide's 504 for a request
 * out of time.
 */
@Factory
public class FeatureFactory {

    @Singleton
    FeatureBackend featureBackend() {
        return new FeatureBackend();
    }

    @Singleton
    ContextPropagator featureContextPropagator() {
        return FeatureContext.PROPAGATOR;
    }

    @Singleton
    FeatureApi featureApi(ResilienceRegistry registry, FeatureBackend backend, FeatureCalls calls) {
        return new FeatureApi(registry, backend, calls);
    }

    @Singleton // a subclass of CallRejectedException: closer than its 503 handler
    ExceptionHandler<DeadlineExceededException, HttpResponse<?>> outOfTime() {
        return (request, e) -> HttpResponse.status(HttpStatus.GATEWAY_TIMEOUT).body(e.getMessage());
    }
}
