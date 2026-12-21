package dev.resilience4cata.nativeimage.scenarios;

import dev.resilience4cata.ContextPropagator;
import org.jspecify.annotations.Nullable;

/**
 * A thread-local of the application's own and its {@link ContextPropagator}, as the async guide's MDC propagator: each
 * application registers {@link #PROPAGATOR} the framework's way (on the builder, or as a bean), and the second attempt
 * of an asynchronous retry, on another thread, sees the caller's value.
 */
public final class FeatureContext {

    private static final ThreadLocal<String> VALUE = new ThreadLocal<>();

    /** Captures {@link #current()} on the caller's thread and restores it around the work started later. */
    public static final ContextPropagator PROPAGATOR = () -> {
        String captured = VALUE.get();
        return () -> {
            String previous = VALUE.get();
            set(captured);
            return () -> set(previous);
        };
    };

    private FeatureContext() {
    }

    /** The value on this thread, or {@code none}. */
    public static String current() {
        String value = VALUE.get();
        return value == null ? "none" : value;
    }

    static void set(@Nullable String value) {
        if (value == null) {
            VALUE.remove();
        } else {
            VALUE.set(value);
        }
    }
}
