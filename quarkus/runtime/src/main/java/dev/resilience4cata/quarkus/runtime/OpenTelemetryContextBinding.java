package dev.resilience4cata.quarkus.runtime;

import dev.resilience4cata.ContextPropagator;
import dev.resilience4cata.opentelemetry.OpenTelemetryContextPropagator;
import jakarta.enterprise.inject.Produces;
import jakarta.inject.Singleton;

/**
 * Carries OpenTelemetry's current context into the work that policies start later on another thread: an
 * {@link OpenTelemetryContextPropagator} bean, which the registry picks up with the application's other
 * {@link ContextPropagator} beans. Registered by the deployment module when {@code quarkus-opentelemetry}, with its
 * tracing on, and {@code resilience4cata-opentelemetry} are present, unless
 * {@code quarkus.resilience4cata.context-propagation.enabled=false}. On the new virtual thread there is no Vert.x
 * context, so Quarkus's context storage keeps the context in a thread-local, and it also puts the trace and span ids
 * in the MDC.
 *
 * @since 1.4.0
 */
@Singleton
public class OpenTelemetryContextBinding {

    /** Created by ArC. */
    public OpenTelemetryContextBinding() {
    }

    /**
     * The propagator.
     *
     * @return OpenTelemetry's context propagator
     */
    @Produces
    @Singleton
    ContextPropagator resilienceOpenTelemetryContext() {
        return OpenTelemetryContextPropagator.create();
    }
}
