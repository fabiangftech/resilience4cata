package dev.resilience4cata.generated;

import dev.resilience4cata.annotation.Internal;

/** Reaches the library's threads from {@code Resilient.shutdownThreads}. Not API. */
@Internal
public final class LibraryThreads {

    private LibraryThreads() {
    }

    /**
     * Stops the library's platform threads and waits up to {@code timeoutNanos} for them to end.
     *
     * @param timeoutNanos how long to wait
     * @return whether every thread ended in time
     * @throws InterruptedException if the calling thread was interrupted while waiting
     */
    public static boolean stop(long timeoutNanos) throws InterruptedException {
        return Threads.stop(timeoutNanos);
    }
}
