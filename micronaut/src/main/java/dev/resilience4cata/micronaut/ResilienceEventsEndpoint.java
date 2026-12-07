package dev.resilience4cata.micronaut;

import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.event.EventHistory;
import io.micronaut.context.annotation.Requires;
import io.micronaut.management.endpoint.annotation.Endpoint;
import io.micronaut.management.endpoint.annotation.Read;
import io.micronaut.management.endpoint.annotation.Selector;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The {@code resilience4cataevents} management endpoint: the last events of every policy instance
 * ({@code GET /resilience4cataevents}), or of one instance id ({@code GET /resilience4cataevents/{instance}}), oldest
 * first, as {@link EventHistory#toMap()}. It exists when {@code resilience4cata.micronaut.events.buffer-size} is above
 * 0, the events kept per instance. Sensitive by default, like the {@code resilience4cata} endpoint:
 * {@code endpoints.resilience4cataevents.sensitive: false} opens it.
 *
 * @since 1.4.0
 */
@Endpoint(id = "resilience4cataevents", defaultSensitive = true)
@Requires(classes = Endpoint.class)
@Requires(beans = EventHistory.class)
public final class ResilienceEventsEndpoint {

    private static final Logger LOG = LoggerFactory.getLogger(ResilienceEventsEndpoint.class);

    private final EventHistory history;
    private final ResilienceRegistry registry;

    /**
     * Creates the endpoint.
     *
     * @param history the history it serves, registered as a listener of {@code registry}
     * @param registry the registry, to tell an instance with no event yet from an unknown id
     */
    @dev.resilience4cata.annotation.Internal // public for Micronaut, which creates the bean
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
    @Read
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
    @Read
    public @Nullable Map<String, @Nullable Object> instance(@Selector String instance) {
        if (!history.ids().contains(instance) && registry.snapshot().only(instance).isEmpty()) {
            return null;
        }
        return history.toMap(instance);
    }
}
