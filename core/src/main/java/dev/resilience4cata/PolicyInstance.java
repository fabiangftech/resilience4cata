package dev.resilience4cata;

import java.util.Objects;

/**
 * A policy instance a {@link ResilienceRegistry} created, as {@link ResilienceRegistry#addInstanceListener} reports
 * it: its kind and its id, enough to look up its handle (for example {@code registry.circuitBreaker(id)}).
 *
 * @param kind the kind of policy
 * @param id the instance's id: its {@code name}, or the derived {@code <type>#<method>(<parameter types>)}
 */
public record PolicyInstance(PolicyKind kind, String id) {

    /** Checks that nothing is null. */
    public PolicyInstance {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(id, "id");
    }
}
