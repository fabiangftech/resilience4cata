package dev.resilience4cata.quarkus.features;

import jakarta.inject.Singleton;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Stands for the remote service the feature beans call: answers the path it is asked for, and on demand fails the
 * next calls, holds calls until released (a slow dependency, without timing) or leaves the next async calls without
 * an answer. Every call is counted.
 */
@Singleton
public class PartnerApi {

    private final AtomicInteger calls = new AtomicInteger();
    private final AtomicInteger failures = new AtomicInteger();
    private final AtomicInteger unanswered = new AtomicInteger();
    private final AtomicInteger held = new AtomicInteger();
    private volatile boolean holding;
    private volatile CountDownLatch release = new CountDownLatch(1);

    /** Answers {@code path}, after waiting for {@link #release()} while holding, unless one of the next failures is due. */
    public String get(String path) {
        calls.incrementAndGet();
        if (holding) {
            awaitRelease();
        }
        if (failures.getAndUpdate(n -> Math.max(0, n - 1)) > 0) {
            throw new IllegalStateException(path + ": partner unavailable");
        }
        return path;
    }

    /** Answers {@code path} at once, or never for the next {@link #leaveUnanswered(int) unanswered} calls. */
    public CompletableFuture<String> getAsync(String path) {
        calls.incrementAndGet();
        if (unanswered.getAndUpdate(n -> Math.max(0, n - 1)) > 0) {
            return new CompletableFuture<>();
        }
        return CompletableFuture.completedFuture(path);
    }

    private void awaitRelease() {
        CountDownLatch latch = release;
        held.incrementAndGet();
        try {
            if (!latch.await(30, TimeUnit.SECONDS)) {
                throw new IllegalStateException("never released");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted", e);
        } finally {
            held.decrementAndGet();
        }
    }

    public void fail(int count) {
        failures.set(count);
    }

    public void leaveUnanswered(int count) {
        unanswered.set(count);
    }

    /** From now on, calls of {@link #get} wait until {@link #release()}. */
    public void hold() {
        holding = true;
    }

    /** Lets every held call answer, and stops holding. */
    public void release() {
        holding = false;
        CountDownLatch latch = release;
        release = new CountDownLatch(1);
        latch.countDown();
    }

    public int calls() {
        return calls.get();
    }

    /** The calls waiting in {@link #get} now. */
    public int held() {
        return held.get();
    }

    public void reset() {
        release();
        failures.set(0);
        unanswered.set(0);
        calls.set(0);
    }
}
