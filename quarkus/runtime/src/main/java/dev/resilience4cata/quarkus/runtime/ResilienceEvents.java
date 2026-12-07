package dev.resilience4cata.quarkus.runtime;

import dev.resilience4cata.event.EventHistory;
import org.jspecify.annotations.Nullable;

/**
 * The event history of {@code quarkus.resilience4cata.events.buffer-size}, or none: a bean in either case, so that
 * the registry and the Dev UI can depend on it. Inject it to read the history in your own code.
 *
 * @since 1.4.0
 */
public final class ResilienceEvents {

    private final @Nullable EventHistory history;

    ResilienceEvents(@Nullable EventHistory history) {
        this.history = history;
    }

    /**
     * The history, registered on the registry for every event.
     *
     * @return the history, or {@code null} when {@code quarkus.resilience4cata.events.buffer-size} is 0
     */
    public @Nullable EventHistory history() {
        return history;
    }
}
