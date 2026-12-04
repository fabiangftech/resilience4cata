package dev.resilience4cata.micrometer;

import dev.resilience4cata.ContextPropagator;
import io.micrometer.context.ContextRegistry;
import io.micrometer.context.ContextSnapshot;
import io.micrometer.context.ContextSnapshotFactory;
import java.util.Objects;

/**
 * A {@link ContextPropagator} backed by Micrometer's context propagation library
 * ({@code io.micrometer:context-propagation}): it carries every thread-local value that library knows, through the
 * {@code ThreadLocalAccessor}s of its {@link ContextRegistry} (Micrometer's observations and tracing, the SLF4J MDC
 * when its accessor is registered, the application's own), into the work the policies start later on another thread.
 *
 * <pre>{@code
 * ResilienceRegistry registry = ResilienceRegistry.builder()
 *         .contextPropagator(MicrometerContextPropagator.create())
 *         .build();
 * }</pre>
 *
 * <p>The library is an optional dependency of this module: add {@code io.micrometer:context-propagation} to use
 * this class. Spring Boot, Micronaut and Reactor applications usually have it already.
 *
 * @since 1.4.0
 */
public final class MicrometerContextPropagator implements ContextPropagator {

    private final ContextSnapshotFactory factory;

    private MicrometerContextPropagator(ContextSnapshotFactory factory) {
        this.factory = factory;
    }

    /**
     * Carries the values of every accessor of the global {@link ContextRegistry#getInstance()}.
     *
     * @return the propagator
     */
    public static MicrometerContextPropagator create() {
        return create(ContextSnapshotFactory.builder().build());
    }

    /**
     * Carries what {@code factory} captures: another {@link ContextRegistry}, or {@code clearMissing(true)} so that
     * the work sees no value the caller did not have.
     *
     * @param factory captures on the caller's thread
     * @return the propagator
     */
    @SuppressWarnings("exports") // context-propagation is optional: whoever calls this has it on the module path
    public static MicrometerContextPropagator create(ContextSnapshotFactory factory) {
        return new MicrometerContextPropagator(Objects.requireNonNull(factory, "factory"));
    }

    @Override
    public Snapshot capture() {
        ContextSnapshot snapshot = factory.captureAll();
        return () -> {
            ContextSnapshot.Scope scope = snapshot.setThreadLocals();
            return scope::close;
        };
    }
}
