package dev.resilience4cata.spring.soak;

import io.micrometer.context.ContextRegistry;
import org.jspecify.annotations.Nullable;

/** The request's mark, in a thread local that Micrometer's context propagation carries. */
final class Marks {

    private static final ThreadLocal<String> MARK = new ThreadLocal<>();

    static {
        ContextRegistry.getInstance().registerThreadLocalAccessor("r4c.soak.mark", MARK::get, MARK::set, MARK::remove);
    }

    private Marks() {
    }

    static void set(@Nullable String mark) {
        if (mark == null) {
            MARK.remove();
        } else {
            MARK.set(mark);
        }
    }

    static @Nullable String current() {
        return MARK.get();
    }
}
