package dev.resilience4cata;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.function.LongConsumer;

/**
 * A ticker that moves only when a test advances it, and then runs the tasks that came due and the listeners (the
 * registry's watchdog) on the advancing thread: timeouts, retry delays and deadlines with no real time and no other
 * thread involved. {@link #sleep} advances it, so a retry's delay moves it too.
 */
final class ManualTestTicker implements Ticker {

    private record Task(long due, FutureTask<Void> future) {
    }

    private final List<Task> tasks = new ArrayList<>();
    private final List<LongConsumer> listeners = new ArrayList<>();
    private long now = -1_000; // nanoTime values may be negative
    private volatile boolean interruptNextSleep;

    @Override
    public synchronized long read() {
        return now;
    }

    /**
     * Advances by {@code nanos}; throws instead, as {@code Thread.sleep} would, if the thread is interrupted or
     * {@link #interruptNextSleep()} was called.
     */
    @Override
    public void sleep(long nanos) throws InterruptedException {
        if (interruptNextSleep || Thread.interrupted()) {
            interruptNextSleep = false;
            throw new InterruptedException();
        }
        advance(nanos);
    }

    /** Makes the next {@link #sleep} throw as if the thread had been interrupted while it waited. */
    void interruptNextSleep() {
        interruptNextSleep = true;
    }

    @Override
    public synchronized Future<?> schedule(long delayNanos, Runnable task) {
        FutureTask<Void> future = new FutureTask<>(task, null);
        tasks.add(new Task(now + delayNanos, future));
        return future;
    }

    @Override
    public synchronized void onAdvance(LongConsumer listener) {
        listeners.add(listener);
    }

    /** The scheduled tasks that neither ran nor were cancelled. */
    synchronized int pendingTasks() {
        return (int) tasks.stream().filter(task -> !task.future.isDone()).count();
    }

    /**
     * Runs the tasks due now (an asynchronous retry's next attempt with no delay is one) until {@code future} is done,
     * then returns it; fails, rather than letting a {@code join()} hang, if it does not get done without more time.
     */
    <T> CompletableFuture<T> settle(CompletableFuture<T> future) {
        for (int i = 0; i < 1_000 && !future.isDone() && pendingTasks() > 0; i++) {
            advance(0);
        }
        if (!future.isDone()) {
            throw new AssertionError("Not done without moving the ticker: " + future);
        }
        return future;
    }

    void advance(Duration duration) {
        advance(duration.toNanos());
    }

    void advance(long nanos) {
        long target;
        List<LongConsumer> toTell;
        synchronized (this) {
            now += nanos;
            target = now;
            toTell = List.copyOf(listeners);
        }
        while (true) {
            Task due;
            synchronized (this) {
                due = tasks.stream().filter(task -> task.due - target <= 0).findFirst().orElse(null);
                if (due != null) {
                    tasks.remove(due);
                }
            }
            if (due == null) {
                break;
            }
            due.future.run();
        }
        toTell.forEach(listener -> listener.accept(target));
    }
}
