package dev.resilience4cata.micronaut;

import dev.resilience4cata.CircuitBreakerHandle;
import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.ResilienceSnapshot;
import io.micronaut.context.annotation.Requires;
import io.micronaut.http.HttpResponse;
import io.micronaut.management.endpoint.annotation.Endpoint;
import io.micronaut.management.endpoint.annotation.Read;
import io.micronaut.management.endpoint.annotation.Selector;
import io.micronaut.management.endpoint.annotation.Sensitive;
import io.micronaut.management.endpoint.annotation.Write;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * The {@code resilience4cata} management endpoint: {@link ResilienceRegistry#snapshot()} of every policy instance
 * ({@code GET /resilience4cata}), or of one instance id ({@code GET /resilience4cata/{instance}}), when
 * {@code micronaut-management} is on the class path. Like Micronaut's own endpoints it is sensitive by default:
 * enable and expose it with {@code endpoints.resilience4cata.enabled} and {@code endpoints.resilience4cata.sensitive}.
 * It reads snapshots when queried and keeps no history.
 *
 * <p>One write operation forces a circuit breaker open or resets it ({@code POST /resilience4cata/{instance}} with
 * {@code {"circuitBreaker": "force-open"}} or {@code "reset"}). Like the write operation of Micronaut's
 * {@code loggers} endpoint, it stays sensitive when the reads are not, until
 * {@code endpoints.resilience4cata.write-sensitive} is {@code false}.
 */
@Endpoint(id = "resilience4cata", defaultSensitive = true)
@Requires(classes = Endpoint.class)
public final class ResilienceEndpoint {

    private final ResilienceRegistry registry;

    /**
     * Creates the endpoint.
     *
     * @param registry the registry to report
     */
    @dev.resilience4cata.annotation.Internal // public for Micronaut, which creates the bean
    public ResilienceEndpoint(ResilienceRegistry registry) {
        this.registry = Objects.requireNonNull(registry, "registry");
    }

    /**
     * Returns the state of every policy instance, as {@link ResilienceSnapshot#toMap()}.
     *
     * @return the registry's snapshot, one list per policy kind
     */
    @Read
    public Map<String, @Nullable Object> snapshot() {
        return registry.snapshot().toMap();
    }

    /**
     * Returns the state of the policies of one instance id, a policy's {@code name} or the derived
     * {@code <type>#<method>(<parameter types>)}.
     *
     * @param instance the instance id
     * @return the snapshot restricted to that id, or {@code null} (404) when no policy has it
     */
    @Read
    public @Nullable Map<String, @Nullable Object> instance(@Selector String instance) {
        ResilienceSnapshot one = registry.snapshot().only(instance);
        return one.isEmpty() ? null : one.toMap();
    }

    /**
     * Forces the circuit breaker of one instance id open, or resets it: {@link CircuitBreakerHandle#forceOpen()},
     * which rejects every call until a reset, or {@link CircuitBreakerHandle#reset()}, back to the initial state
     * with an empty window.
     *
     * @param instance the instance id of the circuit breaker
     * @param circuitBreaker what to do, a {@link CircuitBreakerOperation}: {@code force-open} or {@code reset}
     *     (case and {@code -} or {@code _} do not matter, as in Spring Boot's endpoint)
     * @return the snapshot of the policies of that id after the change; 404 when no circuit breaker has that id,
     *     400 when {@code circuitBreaker} is missing or names no operation
     */
    @Write
    @Sensitive(property = "write-sensitive")
    public HttpResponse<?> circuitBreaker(@Selector String instance, @Nullable String circuitBreaker) {
        CircuitBreakerOperation operation = CircuitBreakerOperation.parse(circuitBreaker);
        if (operation == null) {
            return HttpResponse.badRequest(Map.of("message", "circuitBreaker must be force-open or reset, was "
                    + (circuitBreaker == null ? "missing" : "'" + circuitBreaker + "'")));
        }
        CircuitBreakerHandle handle;
        try {
            handle = registry.circuitBreaker(instance);
        } catch (IllegalArgumentException noSuchBreaker) {
            return HttpResponse.notFound();
        }
        switch (operation) {
            case FORCE_OPEN -> handle.forceOpen();
            case RESET -> handle.reset();
        }
        return HttpResponse.ok(registry.snapshot().only(instance).toMap());
    }

    /** What {@link #circuitBreaker} does, written {@code force-open} or {@code reset} in the request. */
    public enum CircuitBreakerOperation {
        /** {@link CircuitBreakerHandle#forceOpen()}. */
        FORCE_OPEN,
        /** {@link CircuitBreakerHandle#reset()}. */
        RESET;

        private static @Nullable CircuitBreakerOperation parse(@Nullable String value) {
            if (value == null) {
                return null;
            }
            String name = value.strip().replace('-', '_').toUpperCase(java.util.Locale.ROOT);
            for (CircuitBreakerOperation operation : values()) {
                if (operation.name().equals(name)) {
                    return operation;
                }
            }
            return null;
        }
    }
}
