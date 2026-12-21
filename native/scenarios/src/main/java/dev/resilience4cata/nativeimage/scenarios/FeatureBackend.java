package dev.resilience4cata.nativeimage.scenarios;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

/**
 * What the 1.4.0 features' policies protect ({@link FeatureCalls}): it fails the next {@link #fail(int) failures} calls
 * and counts every call. Its own type, apart from {@link ScenarioBackend}, so that each framework injects each one
 * without qualifiers.
 */
public final class FeatureBackend {

    private final AtomicInteger failures = new AtomicInteger();
    private final AtomicInteger calls = new AtomicInteger();
    private volatile @Nullable Thread firstAttempt;

    /** Answers {@code value}, unless one of the next failures is due. */
    public String call(String value) {
        calls.incrementAndGet();
        if (failures.getAndUpdate(n -> Math.max(0, n - 1)) > 0) {
            throw new IllegalStateException("backend down");
        }
        return value;
    }

    /**
     * A failed stage while a failure is due, on the caller's thread; then a stage that answers what the attempt sees:
     * {@link FeatureContext#current()}, whether it runs on another thread than the failed attempt did, and the
     * framework's own {@code extra}.
     */
    public CompletableFuture<String> contextual(Supplier<String> extra) {
        calls.incrementAndGet();
        if (failures.getAndUpdate(n -> Math.max(0, n - 1)) > 0) {
            firstAttempt = Thread.currentThread();
            return CompletableFuture.failedFuture(new IllegalStateException("first attempt fails"));
        }
        return CompletableFuture.completedFuture("thread-local=" + FeatureContext.current()
                + " other-thread=" + (Thread.currentThread() != firstAttempt) + " " + extra.get());
    }

    public void fail(int count) {
        failures.set(count);
    }

    /** The calls since the last read. */
    public int calls() {
        return calls.getAndSet(0);
    }

    void reset() {
        failures.set(0);
        calls.set(0);
        firstAttempt = null;
    }
}
