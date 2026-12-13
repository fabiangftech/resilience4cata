package dev.resilience4cata.quarkus.deployment.soak;

import io.opentelemetry.context.Context;
import io.opentelemetry.context.ContextKey;
import io.opentelemetry.context.Scope;
import org.jspecify.annotations.Nullable;

/** The request's mark, a value of OpenTelemetry's context. */
final class Marks {

    private static final ContextKey<String> MARK = ContextKey.named("r4c.soak.mark");

    private Marks() {
    }

    /** Makes the current context, with the mark if there is one, current until the scope closes. */
    static Scope with(@Nullable String mark) {
        Context context = Context.current();
        return (mark == null ? context : context.with(MARK, mark)).makeCurrent();
    }

    static @Nullable String current() {
        return Context.current().get(MARK);
    }
}
