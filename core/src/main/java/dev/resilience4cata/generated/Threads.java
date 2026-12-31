package dev.resilience4cata.generated;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.locks.LockSupport;
import org.jspecify.annotations.Nullable;

/**
 * The threads the library starts. Its own threads (the timers, the watchdog) live as long as the JVM, or until
 * {@code Resilient.shutdownThreads} stops them: they inherit no
 * {@code InheritableThreadLocal} values and hold the library's class loader, not the application's of the moment
 * (after a reload in dev mode, Spring DevTools' or Quarkus's, they would keep the old application alive and hand it
 * to the work they start). Work the library runs later on a caller's behalf (a delay's task, an async timeout that
 * fires, a queued bulkhead call that gets its slot) runs on a new virtual thread with the context class loader of
 * the thread that started the call, captured when the call started ({@link CallContext}), and inherits no
 * thread-local values: the thread that starts it belongs to some other call (a timer, the call that freed a slot).
 * The registry's {@link dev.resilience4cata.ContextPropagator}s carry the values a call needs.
 */
final class Threads {

    private static final ClassLoader LIBRARY = Threads.class.getClassLoader();
    /** Every platform thread of the library, started or not, so that {@link #stop} can wait for them. */
    private static final List<Thread> PLATFORM = new CopyOnWriteArrayList<>();
    /** What {@link #stop} runs to end the library's executors. */
    private static final List<Runnable> STOPPERS = new CopyOnWriteArrayList<>();
    private static volatile boolean stopping;

    private Threads() {
    }

    /** An unstarted daemon platform thread of the library. */
    static Thread daemon(String name, Runnable body) {
        Thread thread = Thread.ofPlatform().daemon().name(name).inheritInheritableThreadLocals(false).unstarted(body);
        thread.setContextClassLoader(LIBRARY);
        PLATFORM.add(thread);
        return thread;
    }

    /** Whether {@link #stop} was called: the library's thread loops end when it is. Read once per loop, never per call. */
    static boolean stopping() {
        return stopping;
    }

    /** Registers what ends one of the library's executors when {@link #stop} is called. */
    static void onStop(Runnable stopper) {
        STOPPERS.add(stopper);
        if (stopping) {
            stopper.run(); // created after stop(): end it at once
        }
    }

    /**
     * Stops the library's platform threads: their loops end, the executors shut down, and this waits up to
     * {@code timeoutNanos} for them to end. Calls made afterwards are not timed out or delayed any more.
     *
     * @return whether every thread ended in time
     */
    static boolean stop(long timeoutNanos) throws InterruptedException {
        stopping = true;
        STOPPERS.forEach(Runnable::run);
        long deadline = System.nanoTime() + timeoutNanos;
        for (Thread thread : PLATFORM) {
            LockSupport.unpark(thread);
            long left = deadline - System.nanoTime();
            if (left > 0) {
                thread.join(Duration.ofNanos(left));
            }
        }
        PLATFORM.removeIf(thread -> !thread.isAlive());
        return PLATFORM.isEmpty();
    }

    /** A factory of {@link #daemon} threads, for an executor. */
    static ThreadFactory daemons(String name) {
        return body -> daemon(name, body);
    }

    /** The context class loader to run work later with: the current thread's. */
    static @Nullable ClassLoader callers() {
        return Thread.currentThread().getContextClassLoader();
    }

    /**
     * Starts {@code task} on a new virtual thread with a call's captured context ({@link CallContext}): its context
     * class loader, and the propagators' snapshot around the task when there is one.
     */
    static void startVirtual(String name, @Nullable Object context, Runnable task) {
        Thread thread = Thread.ofVirtual().name(name).inheritInheritableThreadLocals(false)
                .unstarted(CallContext.around(context, task));
        thread.setContextClassLoader(CallContext.loader(context));
        thread.start();
    }

    /** Whether {@link #startVirtual} started {@code thread}: by its name, which is all a virtual thread carries. */
    static boolean ownVirtual(Thread thread) {
        return thread.isVirtual() && thread.getName().startsWith("resilience4cata-");
    }
}
