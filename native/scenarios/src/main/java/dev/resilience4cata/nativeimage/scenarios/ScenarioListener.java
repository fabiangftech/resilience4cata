package dev.resilience4cata.nativeimage.scenarios;

import dev.resilience4cata.event.CircuitBreakerEvent;
import dev.resilience4cata.event.EventListener;
import java.util.concurrent.atomic.AtomicInteger;

/** Counts the transitions of the scenarios' breaker: each application registers it the framework's way. */
public final class ScenarioListener implements EventListener<CircuitBreakerEvent.StateTransition> {

    private final AtomicInteger transitions = new AtomicInteger();

    @Override
    public void onEvent(CircuitBreakerEvent.StateTransition event) {
        if (event.id().equals(ScenarioApi.BREAKER)) {
            transitions.incrementAndGet();
        }
    }

    /** The transitions since the last read. */
    public int transitions() {
        return transitions.getAndSet(0);
    }
}
