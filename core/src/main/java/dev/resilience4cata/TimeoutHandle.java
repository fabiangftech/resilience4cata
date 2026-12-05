package dev.resilience4cata;

import org.jspecify.annotations.Nullable;

/**
 * Inspects one timeout, for operations and tests. Obtained from {@link ResilienceRegistry#timeout(String)} once the
 * annotated interface has been wrapped. Timeouts hold no state shared between calls, so every call site has its
 * own; when several call sites share a {@code name}, the handle is the first one's, as in
 * {@link ResilienceRegistry#snapshot()}.
 *
 * <p>Implemented by the library only, not meant to be implemented or mocked: methods may be added in minor versions.
 */
public interface TimeoutHandle {

    /**
     * The timeout's id: its {@code name}, or the derived
     * {@code <type>#<method>(<parameter types>)}: the qualified name of the annotated interface or class (nested types joined by {@code .}), then the method name and its erased parameter types, fully qualified and separated by commas without spaces, for example {@code com.acme.PaymentClient#charge(java.lang.String,int)}.
     */
    String id();

    /** The configuration the timeout was created from. */
    TimeoutConfig config();

    /** Reads the current state into a record. */
    TimeoutSnapshot snapshot();

    /**
     * The calls this instance has counted, by outcome, when its configuration's {@code recordCalls} or
     * {@code recordLatency} is on. Call sites that share a timeout's {@code name} each have their own timeout, but
     * count their calls together: the first call site's keys decide whether they are counted and timed.
     *
     * @return the counts (and durations), or {@code null} when both are off
     * @since 1.4.0
     */
    default @Nullable CallStats callStats() {
        return null;
    }
}
