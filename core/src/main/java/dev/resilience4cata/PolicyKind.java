package dev.resilience4cata;

/**
 * The kinds of policy that have instances in a {@link ResilienceRegistry}, as {@link PolicyInstance} names them.
 * Fallbacks hold no state and have no instances.
 *
 * <p>New kinds may be added in minor versions, as new policies are: keep a {@code default} branch in a
 * {@code switch} over it.
 */
public enum PolicyKind {
    /** {@link ResilienceRegistry#retry(String)}. */
    RETRY,
    /** {@link ResilienceRegistry#hedge(String)}. */
    HEDGE,
    /** {@link ResilienceRegistry#circuitBreaker(String)}. */
    CIRCUIT_BREAKER,
    /** {@link ResilienceRegistry#rateLimiter(String)}. */
    RATE_LIMITER,
    /** {@link ResilienceRegistry#adaptiveLimit(String)}. */
    ADAPTIVE_LIMIT,
    /** {@link ResilienceRegistry#timeout(String)}. */
    TIMEOUT,
    /** {@link ResilienceRegistry#bulkhead(String)}. */
    BULKHEAD
}
