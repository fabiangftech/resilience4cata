package dev.resilience4cata.micronaut.fixtures;

import dev.resilience4cata.ContextPropagator;
import io.micronaut.context.annotation.Factory;
import io.micronaut.context.annotation.Requires;
import io.micronaut.core.annotation.Order;
import jakarta.inject.Singleton;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** Two {@link ContextPropagator} beans, declared out of their order; each records its captures. */
@Factory
@Requires(env = "propagators")
public class Propagators {

    /** The names of the propagators that captured, in the order they did. */
    public static final List<String> CAPTURED = new CopyOnWriteArrayList<>();

    private static ContextPropagator named(String name) {
        return () -> {
            CAPTURED.add(name);
            return () -> () -> { };
        };
    }

    @Singleton
    @Order(2)
    ContextPropagator second() {
        return named("second");
    }

    @Singleton
    @Order(1)
    ContextPropagator first() {
        return named("first");
    }
}
