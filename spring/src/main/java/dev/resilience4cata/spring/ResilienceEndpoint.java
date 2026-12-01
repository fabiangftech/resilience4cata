package dev.resilience4cata.spring;

import dev.resilience4cata.CircuitBreakerHandle;
import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.ResilienceSnapshot;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.actuate.endpoint.Access;
import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.boot.actuate.endpoint.annotation.ReadOperation;
import org.springframework.boot.actuate.endpoint.annotation.Selector;
import org.springframework.boot.actuate.endpoint.annotation.WriteOperation;
import org.springframework.boot.actuate.endpoint.web.WebEndpointResponse;

/**
 * The {@code resilience4cata} actuator endpoint: {@link ResilienceRegistry#snapshot()} of every policy instance
 * ({@code GET /actuator/resilience4cata}), or of one instance id ({@code GET /actuator/resilience4cata/{instance}}).
 * Expose it like any endpoint, for example with {@code management.endpoints.web.exposure.include=health,resilience4cata}.
 * It reads snapshots when queried and keeps no history.
 *
 * <p>One write operation forces a circuit breaker open or resets it
 * ({@code POST /actuator/resilience4cata/{instance}} with {@code {"circuitBreaker": "force-open"}} or
 * {@code "reset"}). Access is read-only by default, so it answers only once the endpoint's access is
 * {@code management.endpoint.resilience4cata.access=unrestricted}.
 */
@Endpoint(id = "resilience4cata", defaultAccess = Access.READ_ONLY)
public final class ResilienceEndpoint {

    private final ResilienceRegistry registry;

    /**
     * Creates the endpoint.
     *
     * @param registry the registry to report
     */
    public ResilienceEndpoint(ResilienceRegistry registry) {
        this.registry = Objects.requireNonNull(registry, "registry");
    }

    /**
     * Returns the state of every policy instance, as {@link ResilienceSnapshot#toMap()}.
     *
     * @return the registry's snapshot
     */
    @ReadOperation
    public Map<String, @Nullable Object> snapshot() {
        return registry.snapshot().toMap();
    }

    /**
     * Returns the state of the policies of one instance id, a policy's {@code name} or the derived
     * {@code <type>#<method>(<parameter types>)}, as {@link ResilienceSnapshot#toMap()}.
     *
     * @param instance the instance id
     * @return the snapshot restricted to that id, or {@code null} (404) when no policy has it
     */
    @ReadOperation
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
     * @param circuitBreaker what to do: {@code force-open} or {@code reset}
     * @return the snapshot of the policies of that id after the change, or 404 when no circuit breaker has it
     */
    @WriteOperation
    public WebEndpointResponse<Map<String, @Nullable Object>> circuitBreaker(@Selector String instance,
            CircuitBreakerOperation circuitBreaker) {
        CircuitBreakerHandle handle;
        try {
            handle = registry.circuitBreaker(instance);
        } catch (IllegalArgumentException noSuchBreaker) {
            return new WebEndpointResponse<>(WebEndpointResponse.STATUS_NOT_FOUND);
        }
        switch (circuitBreaker) {
            case FORCE_OPEN -> handle.forceOpen();
            case RESET -> handle.reset();
        }
        return new WebEndpointResponse<>(registry.snapshot().only(instance).toMap());
    }

    /** What {@link #circuitBreaker} does, written {@code force-open} or {@code reset} in the request. */
    public enum CircuitBreakerOperation {
        /** {@link CircuitBreakerHandle#forceOpen()}. */
        FORCE_OPEN,
        /** {@link CircuitBreakerHandle#reset()}. */
        RESET
    }
}
