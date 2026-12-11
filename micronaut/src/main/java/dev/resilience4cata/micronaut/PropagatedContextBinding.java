package dev.resilience4cata.micronaut;

import dev.resilience4cata.ContextPropagator;
import io.micronaut.context.annotation.Factory;
import io.micronaut.context.annotation.Requires;
import io.micronaut.core.propagation.PropagatedContext;
import jakarta.inject.Singleton;

/**
 * Carries Micronaut's {@link PropagatedContext} (where its tracing, its MDC propagation and the application's own
 * elements live) into the work that policies start later on another thread: a {@link ContextPropagator} bean, which
 * the registry picks up with the application's others. {@code PropagatedContext} is in Micronaut's core, so it needs
 * no dependency. {@code resilience4cata.micronaut.context-propagation.enabled=false} turns it off.
 *
 * <p>Not with {@code micronaut.propagation=scoped-value} (Micronaut 5): a scoped value is bound only around code that
 * runs inside it, and a {@code ContextPropagator} restores before the work and closes after it, so there
 * {@link PropagatedContext#propagate()} throws. Leaving the bean out keeps those applications as they were: the work
 * runs without the caller's context rather than failing.
 */
@Factory
@Requires(property = MicronautSettings.PREFIX + ".context-propagation.enabled", notEquals = "false")
// The spellings Micronaut converts to its SCOPED_VALUE mode (lower or upper case, with a hyphen or an underscore).
@Requires(property = "micronaut.propagation", notEquals = "scoped-value")
@Requires(property = "micronaut.propagation", notEquals = "scoped_value")
@Requires(property = "micronaut.propagation", notEquals = "SCOPED_VALUE")
@Requires(property = "micronaut.propagation", notEquals = "SCOPED-VALUE")
final class PropagatedContextBinding {

    @Singleton
    ContextPropagator resiliencePropagatedContext() {
        return PropagatedContextPropagator.INSTANCE;
    }

    /**
     * Captures the caller's context, if it has one, and propagates it around the work. A caller without one
     * captures the shared empty snapshot: nothing is allocated and the work's thread is left as it is.
     */
    static final class PropagatedContextPropagator implements ContextPropagator {

        static final PropagatedContextPropagator INSTANCE = new PropagatedContextPropagator();

        private static final Scope NOTHING_TO_UNDO = () -> { };
        private static final Snapshot NO_CONTEXT = () -> NOTHING_TO_UNDO;

        private PropagatedContextPropagator() {
        }

        @Override
        @SuppressWarnings("deprecation") // Micronaut 5 keeps propagate() for thread-local propagation, the only mode used
        public Snapshot capture() {
            if (!PropagatedContext.exists()) {
                return NO_CONTEXT;
            }
            PropagatedContext captured = PropagatedContext.get();
            return () -> captured.propagate()::close;
        }
    }
}
