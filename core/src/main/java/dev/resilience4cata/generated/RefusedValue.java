package dev.resilience4cata.generated;

import org.jspecify.annotations.Nullable;

/**
 * A stage that hears when the value it completed with reached nobody: the timeout, another hedge attempt or the
 * caller's cancel ended the call first. The value goes back inwards, layer by layer, to the attempt that produced it,
 * which may have to free what it holds (Reactor's discard hook). A value is refused at most once: the layers complete
 * outwards, and only the first completion that fails refuses it.
 *
 * <p>For {@code resilience4cata-reactor}, not for applications.
 *
 * @since 1.4.0
 */
@FunctionalInterface
public interface RefusedValue {

    /**
     * The call ended without {@code value}. Ignored by a stage that did not complete with this very object.
     *
     * @param value what an attempt completed with
     */
    void refused(Object value);

    /**
     * Gives {@code value} back to what a layer waited for: does nothing if that does not take values back.
     *
     * @param inner a stage, a policy's hook, a timer, or {@code null}
     * @param value the refused value; {@code null} holds nothing
     */
    static void giveBack(@Nullable Object inner, @Nullable Object value) {
        if (value != null && inner instanceof RefusedValue stage) {
            stage.refused(value);
        }
    }

    /**
     * Whether this thread is one the library started, as every attempt after the first runs on: only there can a call
     * end while an attempt is still starting, so an attempt that completes at once must keep a way back for its value.
     * The first one runs on the caller's thread, before the caller has anything to cancel and before any timer.
     *
     * @return {@code true} on the library's threads
     */
    static boolean onLaterAttempt() {
        return Threads.ownVirtual(Thread.currentThread());
    }
}
