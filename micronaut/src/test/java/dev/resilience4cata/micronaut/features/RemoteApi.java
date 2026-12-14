package dev.resilience4cata.micronaut.features;

import dev.resilience4cata.testkit.ManualClock;
import io.micronaut.context.annotation.Requires;
import jakarta.inject.Singleton;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;

/**
 * What the beans of the guide call: an HTTP API in a real application, a fake here that the test steers. It fails the
 * next {@link #fail(int) failures} calls, takes {@link #delay(Duration) a delay} on the test's clock, holds calls until
 * the test {@link #release() releases} them, and leaves the next {@link #leavePending(int) async calls} pending, so
 * that every behaviour is deterministic.
 */
@Singleton
@Requires(env = "features")
public class RemoteApi {

    private final ManualClock clock;
    private final AtomicInteger failures = new AtomicInteger();
    private final AtomicInteger calls = new AtomicInteger();
    private final AtomicInteger pendingNext = new AtomicInteger();
    private final Semaphore entered = new Semaphore(0);
    private final List<CompletableFuture<String>> pending = new CopyOnWriteArrayList<>();
    private volatile @Nullable Duration delay;
    private volatile Function<String, RuntimeException> failure = RemoteApi::badGateway;
    private volatile boolean holding;
    private volatile CountDownLatch release = new CountDownLatch(1);

    public RemoteApi(ManualClock clock) {
        this.clock = clock;
    }

    /** Answers {@code "<path> ok"}, unless told to fail, wait or hold. */
    public String get(String path) {
        calls.incrementAndGet();
        if (holding) {
            CountDownLatch latch = release;
            entered.release();
            try {
                if (!latch.await(30, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("never released");
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrupted", e);
            }
        }
        Duration wait = delay;
        if (wait != null) {
            try {
                clock.sleep(wait); // a slow answer, on the test's clock: a timeout interrupts it
            } catch (InterruptedException e) {
                throw new IllegalStateException("interrupted", e);
            }
        }
        if (failures.getAndUpdate(n -> Math.max(0, n - 1)) > 0) {
            throw failure.apply(path);
        }
        return path + " ok";
    }

    /** As {@link #get}, as a future; each of the next {@link #leavePending(int)} calls stays pending instead. */
    public CompletableFuture<String> getAsync(String path) {
        if (pendingNext.getAndUpdate(n -> Math.max(0, n - 1)) > 0) {
            calls.incrementAndGet();
            CompletableFuture<String> future = new CompletableFuture<>();
            pending.add(future);
            return future;
        }
        try {
            return CompletableFuture.completedFuture(get(path));
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    void fail(int count) {
        failures.set(count);
    }

    /** Fails the next {@code count} calls with what {@code failure} makes of the path. */
    void fail(int count, Function<String, RuntimeException> failure) {
        this.failure = failure;
        failures.set(count);
    }

    private static RuntimeException badGateway(String path) {
        return new UncheckedIOException(new IOException(path + ": 502 Bad Gateway"));
    }

    void delay(@Nullable Duration wait) {
        delay = wait;
    }

    void leavePending(int count) {
        pendingNext.set(count);
    }

    /** The futures left pending, in the order they were returned. */
    List<CompletableFuture<String>> pending() {
        return List.copyOf(pending);
    }

    void hold() {
        holding = true;
    }

    /** Waits until {@code count} held calls have arrived. */
    boolean awaitHeld(int count) throws InterruptedException {
        return entered.tryAcquire(count, 10, TimeUnit.SECONDS);
    }

    void release() {
        holding = false;
        CountDownLatch latch = release;
        release = new CountDownLatch(1);
        latch.countDown();
    }

    int calls() {
        return calls.get();
    }

    void reset() {
        release();
        entered.drainPermits();
        failures.set(0);
        failure = RemoteApi::badGateway;
        calls.set(0);
        pendingNext.set(0);
        delay = null;
        pending.forEach(future -> future.complete("late"));
        pending.clear();
    }
}
