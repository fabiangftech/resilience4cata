package dev.resilience4cata.micronaut.soak;

import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.core.propagation.PropagatedContextElement;
import org.jspecify.annotations.Nullable;

/** The request's mark, an element of Micronaut's propagated context. */
final class Marks {

    /** The element. */
    record Mark(String id) implements PropagatedContextElement {
    }

    private Marks() {
    }

    /** The current context with the mark, or without one. */
    static PropagatedContext with(@Nullable String mark) {
        PropagatedContext context = PropagatedContext.getOrEmpty();
        return mark == null ? context : context.plus(new Mark(mark));
    }

    static @Nullable String current() {
        return PropagatedContext.getOrEmpty().find(Mark.class).map(Mark::id).orElse(null);
    }
}
