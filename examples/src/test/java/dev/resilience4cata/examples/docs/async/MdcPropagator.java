package dev.resilience4cata.examples.docs.async;

import dev.resilience4cata.ContextPropagator;
import java.util.Map;
import org.slf4j.MDC;

/** The MDC propagator of docs/{en,es,pt,zh}/guides/async.md#context. */
// tag::context-mdc[]
public final class MdcPropagator implements ContextPropagator {

    @Override
    public Snapshot capture() {
        Map<String, String> captured = MDC.getCopyOfContextMap();     // on the caller's thread
        return () -> {
            Map<String, String> previous = MDC.getCopyOfContextMap(); // on the thread that runs the work
            set(captured);
            return () -> set(previous);                               // after the work, on the same thread
        };
    }

    private static void set(Map<String, String> values) {
        if (values == null) {
            MDC.clear();
        } else {
            MDC.setContextMap(values);
        }
    }
}
// end::context-mdc[]
