package dev.resilience4cata.nativeimage.scenarios;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * What the scenarios' policies protect: it fails the next {@link #fail(int) failures} calls, counts every call, and
 * can hold calls until the test releases them, so that a test fills a bulkhead or an adaptive limit over HTTP
 * without timing.
 */
public final class ScenarioBackend {

    private final AtomicInteger failures = new AtomicInteger();
    private final AtomicInteger calls = new AtomicInteger();
    private final AtomicInteger held = new AtomicInteger();
    private volatile CountDownLatch release = new CountDownLatch(1);

    /** Answers {@code value}, unless one of the next failures is due. */
    public String call(String value) {
        calls.incrementAndGet();
        if (failures.getAndUpdate(n -> Math.max(0, n - 1)) > 0) {
            throw new IllegalStateException("backend down");
        }
        return value;
    }

    /** Answers {@code value} once the test {@linkplain #release() releases} the held calls (at most 30 s). */
    public String hold(String value) throws InterruptedException {
        calls.incrementAndGet();
        CountDownLatch latch = release;
        held.incrementAndGet();
        try {
            if (!latch.await(30, TimeUnit.SECONDS)) {
                throw new IllegalStateException("never released");
            }
            return value;
        } finally {
            held.decrementAndGet();
        }
    }

    /** The first attempt never answers; any later one answers at once. */
    public CompletableFuture<String> hedged(String value) {
        return calls.incrementAndGet() == 1 ? new CompletableFuture<>() : CompletableFuture.completedFuture(value);
    }

    public void fail(int count) {
        failures.set(count);
    }

    /** The calls since the last read. */
    public int calls() {
        return calls.getAndSet(0);
    }

    /** The calls waiting in {@link #hold}. */
    public int held() {
        return held.get();
    }

    /** Lets every held call answer. */
    public void release() {
        CountDownLatch latch = release;
        release = new CountDownLatch(1);
        latch.countDown();
    }

    void reset() {
        release();
        failures.set(0);
        calls.set(0);
    }
}
