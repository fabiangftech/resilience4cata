package dev.resilience4cata;

/**
 * Carries a thread's context (MDC, a tracing span, a security or locale thread-local) into the work the library
 * starts later, on another thread, for an asynchronous call: a retry's next attempt, a hedge, a rate limiter's delayed
 * start, a queued bulkhead call that gets its slot, an asynchronous timeout that fires. That work runs on a new virtual
 * thread, which inherits no thread-local values; without a propagator, the attempt, the fallback and the caller's
 * dependent stages that complete there see none of the caller's.
 *
 * <p>Register propagators with {@link ResilienceRegistry.Builder#contextPropagator(ContextPropagator)}. For each
 * asynchronous call that may start work later, every propagator {@linkplain #capture() captures} on the caller's
 * thread when the call starts; the work then runs between {@link Snapshot#restore()} and {@link Scope#close()} on
 * the thread that runs it. Synchronous calls never start work on another thread, and capture nothing.
 *
 * <pre>{@code
 * ContextPropagator mdc = () -> {
 *     Map<String, String> captured = MDC.getCopyOfContextMap();
 *     return () -> {
 *         Map<String, String> previous = MDC.getCopyOfContextMap();
 *         setMdc(captured);
 *         return () -> setMdc(previous); // the thread may be one that runs other work afterwards
 *     };
 * };
 *
 * static void setMdc(Map<String, String> values) {
 *     if (values == null) {
 *         MDC.clear();
 *     } else {
 *         MDC.setContextMap(values);
 *     }
 * }
 * }</pre>
 *
 * <p>Failures:
 * <ul>
 *   <li>{@link #capture()} throws: the call fails with that exception, as if the method had thrown it.</li>
 *   <li>{@link Snapshot#restore()} throws: no attempt of the call starts without its context; the call fails with that
 *       exception. Work that only ends a call (an asynchronous timeout that fires, a bulkhead wait that expires) still
 *       ends it, and the exception goes to the thread's uncaught exception handler.</li>
 *   <li>{@link Scope#close()} throws: the work is done, so the exception goes to the thread's uncaught exception
 *       handler.</li>
 * </ul>
 *
 * @since 1.4.0
 */
@FunctionalInterface
public interface ContextPropagator {

    /**
     * Reads the context on the caller's thread, when an asynchronous call starts. The snapshot may never be
     * restored (the call ends before it starts any work later, or is cancelled), so it must not hold anything that
     * needs releasing.
     *
     * @return the captured context
     */
    Snapshot capture();

    /** A context captured on a caller's thread. */
    @FunctionalInterface
    interface Snapshot {

        /**
         * Applies the captured context to the current thread, before the work that runs on it.
         *
         * @return what undoes it, closed on the same thread after the work
         */
        Scope restore();
    }

    /** Undoes a {@link Snapshot#restore()}: puts back what the thread had before. */
    @FunctionalInterface
    interface Scope extends AutoCloseable {

        /** Undoes the restore. Called once, on the thread that restored. */
        @Override
        void close();
    }
}
