package dev.resilience4cata.generated;

import dev.resilience4cata.ContextPropagator;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * What the library carries from a caller's thread to the work it starts later for the call, on another thread
 * ({@link Threads#startVirtual}): the caller's context class loader, and the snapshot of the registry's
 * {@link ContextPropagator}s when it has any.
 *
 * <p>A captured context is an {@code Object}: the class loader alone (possibly {@code null}) when the registry has no
 * propagator, so that a call allocates nothing for it, or a {@code CallContext} otherwise. It is captured once, on the
 * caller's thread when the call starts, and kept in the call's own state: never on the thread that completes an
 * attempt, which may belong to another request (an HTTP client's I/O thread).
 */
final class CallContext {

    /**
     * Work that can end its call when the context cannot be restored, instead of running without it. Work that is
     * not {@code Bound} (a timeout that fires, a bulkhead wait that expires) only ends a call: it runs anyway, and the
     * failure goes to the thread's uncaught exception handler.
     */
    interface Bound {

        /** The snapshot's {@code restore()} threw {@code failure}: end the call with it, starting nothing. */
        void contextFailed(Throwable failure);
    }

    final @Nullable ClassLoader loader;
    private final ContextPropagator.Snapshot snapshot;

    private CallContext(@Nullable ClassLoader loader, ContextPropagator.Snapshot snapshot) {
        this.loader = loader;
        this.snapshot = snapshot;
    }

    /** Captures the current thread's context: its class loader alone without a propagator. */
    static @Nullable Object capture(@Nullable ContextPropagator propagator) {
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        if (propagator == null) {
            return loader;
        }
        return new CallContext(loader, Objects.requireNonNull(propagator.capture(), "ContextPropagator.capture()"));
    }

    /** The class loader of a captured context. */
    static @Nullable ClassLoader loader(@Nullable Object context) {
        return context instanceof CallContext captured ? captured.loader : (ClassLoader) context;
    }

    /** {@code task}, run inside the captured snapshot if there is one. */
    static Runnable around(@Nullable Object context, Runnable task) {
        return context instanceof CallContext captured ? () -> captured.run(task) : task;
    }

    /** Runs {@code task} between the snapshot's restore and the scope's close. */
    // java:S1181: a propagator is user code; whatever it throws must end the call or reach the handler, not vanish.
    @SuppressWarnings("java:S1181")
    void run(Runnable task) {
        ContextPropagator.Scope scope;
        try {
            scope = snapshot.restore();
        } catch (Throwable failure) {
            restoreFailed(task, failure);
            return;
        }
        try {
            task.run();
        } finally {
            close(scope);
        }
    }

    private static void restoreFailed(Runnable task, Throwable failure) {
        if (task instanceof Bound bound) {
            bound.contextFailed(failure);
            return;
        }
        try {
            task.run();
        } finally {
            report(failure);
        }
    }

    @SuppressWarnings("java:S1181") // see run
    private static void close(ContextPropagator.@Nullable Scope scope) {
        if (scope == null) {
            return;
        }
        try {
            scope.close();
        } catch (Throwable failure) {
            report(failure);
        }
    }

    /** Hands {@code failure} to the current thread's uncaught exception handler; the work itself goes on. */
    static void report(Throwable failure) {
        Thread thread = Thread.currentThread();
        thread.getUncaughtExceptionHandler().uncaughtException(thread, failure);
    }

    /** The registry's propagators as one: {@code null} for none, the propagator itself for one. */
    static @Nullable ContextPropagator compose(List<ContextPropagator> propagators) {
        return switch (propagators.size()) {
            case 0 -> null;
            case 1 -> propagators.get(0);
            default -> new Composite(propagators.toArray(ContextPropagator[]::new));
        };
    }

    /**
     * Several propagators: captured and restored in registration order, closed in reverse order. A restore that
     * throws closes the scopes already opened, in reverse order, before the failure is passed on.
     */
    private static final class Composite implements ContextPropagator {
        private final ContextPropagator[] propagators;

        Composite(ContextPropagator[] propagators) {
            this.propagators = propagators;
        }

        @Override
        public Snapshot capture() {
            ContextPropagator[] all = propagators;
            Snapshot[] snapshots = new Snapshot[all.length];
            for (int i = 0; i < all.length; i++) {
                snapshots[i] = Objects.requireNonNull(all[i].capture(), "ContextPropagator.capture()");
            }
            return () -> restoreAll(snapshots);
        }

        @SuppressWarnings("java:S1181") // see CallContext.run
        private static Scope restoreAll(Snapshot[] snapshots) {
            Scope[] scopes = new Scope[snapshots.length];
            for (int i = 0; i < snapshots.length; i++) {
                try {
                    scopes[i] = snapshots[i].restore();
                } catch (Throwable failure) {
                    for (int open = i - 1; open >= 0; open--) {
                        close(scopes[open]);
                    }
                    throw failure;
                }
            }
            return () -> {
                for (int open = scopes.length - 1; open >= 0; open--) {
                    close(scopes[open]);
                }
            };
        }
    }
}
