package dev.resilience4cata.spring;

import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.event.EventHistory;
import java.util.Map;
import java.util.Objects;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.actuate.endpoint.Access;
import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.boot.actuate.endpoint.annotation.ReadOperation;
import org.springframework.boot.actuate.endpoint.annotation.Selector;

/**
 * The {@code resilience4cataevents} actuator endpoint: the last events of every policy instance
 * ({@code GET /actuator/resilience4cataevents}), or of one instance id
 * ({@code GET /actuator/resilience4cataevents/{instance}}), oldest first, as {@link EventHistory#toMap()}. It exists
 * when {@code resilience4cata.spring.events.buffer-size} is above 0, the events kept per instance. Expose it like any
 * endpoint, for example with {@code management.endpoints.web.exposure.include=health,resilience4cataevents}.
 *
 * @since 1.4.0
 */
@Endpoint(id = "resilience4cataevents", defaultAccess = Access.READ_ONLY)
public final class ResilienceEventsEndpoint {

    private static final Log LOG = LogFactory.getLog(ResilienceEventsEndpoint.class);

    private final EventHistory history;
    private final ResilienceRegistry registry;

    /**
     * Creates the endpoint.
     *
     * @param history the history it serves, registered as a listener of {@code registry}
     * @param registry the registry, to tell an instance with no event yet from an unknown id
     */
    public ResilienceEventsEndpoint(EventHistory history, ResilienceRegistry registry) {
        this.history = Objects.requireNonNull(history, "history");
        this.registry = Objects.requireNonNull(registry, "registry");
        if (!registry.hasListener(history)) {
            LOG.warn("The resilience4cataevents endpoint serves an EventHistory that the ResilienceRegistry bean does not"
                    + " call: that registry was built without it, so it stays empty. The integration registers it when"
                    + " it builds the registry; an application that builds its own must register it:"
                    + " builder.listen(ResilienceEvent.class, history).");
        }
    }

    /**
     * Returns the last events of every policy instance.
     *
     * @return {@code {"events": [...]}}, oldest first
     */
    @ReadOperation
    public Map<String, @Nullable Object> events() {
        return history.toMap();
    }

    /**
     * Returns the last events of one instance id, a policy's {@code name} or the derived
     * {@code <type>#<method>(<parameter types>)}.
     *
     * @param instance the instance id
     * @return {@code {"events": [...]}}, oldest first, or {@code null} (404) when no policy has that id
     */
    @ReadOperation
    public @Nullable Map<String, @Nullable Object> instance(@Selector String instance) {
        if (!history.ids().contains(instance) && registry.snapshot().only(instance).isEmpty()) {
            return null;
        }
        return history.toMap(instance);
    }
}
