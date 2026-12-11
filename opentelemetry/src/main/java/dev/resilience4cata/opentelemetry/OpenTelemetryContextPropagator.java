package dev.resilience4cata.opentelemetry;

import dev.resilience4cata.ContextPropagator;
import io.opentelemetry.context.Context;

/**
 * A {@link ContextPropagator} for OpenTelemetry's {@link Context}: the current span, baggage and every other value
 * in it reach the work the policies start later on another thread, such as an asynchronous retry's next attempt, so
 * that the spans it starts have the caller's as their parent.
 *
 * <pre>{@code
 * ResilienceRegistry registry = ResilienceRegistry.builder()
 *         .contextPropagator(OpenTelemetryContextPropagator.create())
 *         .build();
 * }</pre>
 *
 * <p>It reads {@link Context#current()}, so it follows whatever context storage the application uses (the Java
 * agent's, Quarkus's). A caller whose context is {@link Context#root()} captures a shared empty snapshot: nothing is
 * allocated, and the work's thread is left as it is.
 *
 * @since 1.4.0
 */
public final class OpenTelemetryContextPropagator implements ContextPropagator {

    private static final OpenTelemetryContextPropagator INSTANCE = new OpenTelemetryContextPropagator();
    private static final Scope NOTHING_TO_UNDO = () -> { };
    private static final Snapshot NO_CONTEXT = () -> NOTHING_TO_UNDO;

    private OpenTelemetryContextPropagator() {
    }

    /**
     * The propagator. It holds no state, so one instance serves every registry.
     *
     * @return the propagator
     */
    public static OpenTelemetryContextPropagator create() {
        return INSTANCE;
    }

    @Override
    public Snapshot capture() {
        Context captured = Context.current();
        if (captured == Context.root()) {
            return NO_CONTEXT;
        }
        return () -> captured.makeCurrent()::close;
    }
}
