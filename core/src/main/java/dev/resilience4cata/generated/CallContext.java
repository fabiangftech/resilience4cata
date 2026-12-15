package dev.resilience4cata.generated;

import dev.resilience4cata.ContextPropagator;
import dev.resilience4cata.internal.Deadlines;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * What the library carries from a caller's thread to the work it starts later for the call, on another thread
 * ({@link Threads#startVirtual}): the caller's context class loader, the snapshot of the registry's
 * {@link ContextPropagator}s when it has any, and the caller's {@link dev.resilience4cata.Deadline} when it has one.
 *
 * <p>A captured context is an {@code Object}: the class loader alone (possibly {@code null}) when the registry has no
 * propagator and the call no deadline, so that a call allocates nothing for it, or a {@code CallContext} otherwise. It is captured once, on the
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
    /** {@code null} when the registry has no propagator and only a deadline is carried. */
    private final ContextPropagator.@Nullable Snapshot snapshot;
    /** The caller's {@link dev.resilience4cata.Deadline}, or {@code null}. */
    private final Deadlines.@Nullable Expiry deadline;

    private CallContext(@Nullable ClassLoader loader, ContextPropagator.@Nullable Snapshot snapshot,
            Deadlines.@Nullable Expiry deadline) {
        this.loader = loader;
        this.snapshot = snapshot;
        this.deadline = deadline;
    }

    /**
     * Captures the current thread's context: its class loader alone without a propagator and without a deadline, so
     * that a call allocates nothing for it.
     */
    static @Nullable Object capture(@Nullable ContextPropagator propagator) {
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        Deadlines.Expiry deadline = Deadlines.current();
        if (propagator == null && deadline == null) {
            return loader;
        }
        return new CallContext(loader,
                propagator == null ? null : Objects.requireNonNull(propagator.capture(), "ContextPropagator.capture()"),
                deadline);
    }

    /**
     * {@link #capture} without the deadline, for a call that adds it with {@link #withDeadline} only once it needs
     * the context: a retry whose first attempt has already succeeded does not, and skips the thread-local.
     */
    static @Nullable Object captureWithoutDeadline(@Nullable ContextPropagator propagator) {
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        if (propagator == null) {
            return loader;
        }
        return new CallContext(loader, Objects.requireNonNull(propagator.capture(), "ContextPropagator.capture()"),
                null);
    }

    /**
     * {@code context}, from {@link #captureWithoutDeadline}, with the current thread's deadline if it has one. A
     * deadline is installed and restored around the work that uses it, so after an attempt has returned the thread
     * has the same deadline as before it.
     */
    static @Nullable Object withDeadline(@Nullable Object context) {
        Deadlines.Expiry deadline = Deadlines.current();
        if (deadline == null) {
            return context;
        }
        return context instanceof CallContext captured
                ? new CallContext(captured.loader, captured.snapshot, deadline)
                : new CallContext((ClassLoader) context, null, deadline);
    }

    /** The class loader of a captured context. */
    static @Nullable ClassLoader loader(@Nullable Object context) {
        return context instanceof CallContext captured ? captured.loader : (ClassLoader) context;
    }

    /** The deadline of a captured context, or {@code null}: for decisions made on another thread than the caller's. */
    static Deadlines.@Nullable Expiry deadline(@Nullable Object context) {
        return context instanceof CallContext captured ? captured.deadline : null;
    }

    /** {@code task}, run inside the captured deadline and snapshot if there are any. */
    static Runnable around(@Nullable Object context, Runnable task) {
        return context instanceof CallContext captured ? () -> captured.run(task) : task;
    }

    /**
     * Runs {@code task} with the caller's deadline, between the snapshot's restore and the scope's close; puts back
     * the deadline this thread had afterwards (a manual ticker runs tasks on the thread that advances it).
     */
    void run(Runnable task) {
        Deadlines.Expiry previous = Deadlines.install(deadline);
        try {
            ContextPropagator.Snapshot captured = snapshot;
            if (captured == null) {
                task.run();
            } else {
                restoreAndRun(captured, task);
            }
        } finally {
            Deadlines.restore(previous);
        }
    }

    /** Runs {@code task} between the snapshot's restore and the scope's close. */
    // java:S1181: a propagator is user code; whatever it throws must end the call or reach the handler, not vanish.
    @SuppressWarnings("java:S1181")
    private static void restoreAndRun(ContextPropagator.Snapshot snapshot, Runnable task) {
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
