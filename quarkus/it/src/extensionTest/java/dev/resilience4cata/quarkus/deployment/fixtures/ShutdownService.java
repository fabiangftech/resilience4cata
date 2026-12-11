package dev.resilience4cata.quarkus.deployment.fixtures;

import dev.resilience4cata.annotation.Backoff;
import dev.resilience4cata.annotation.Jitter;
import dev.resilience4cata.annotation.Retry;
import io.quarkus.runtime.ShutdownEvent;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicInteger;

/** An annotated class of ShutdownTest: the application stops while its retry waits for the second attempt. */
@ApplicationScoped
public class ShutdownService {

    private final AtomicInteger attempts = new AtomicInteger();
    private volatile boolean stopped;

    void onStop(@Observes ShutdownEvent event) {
        stopped = true;
    }

    /**
     * Fails its first attempt; the second comes three seconds later and says whether the application had stopped by
     * then.
     */
    @Retry(maxAttempts = 2, delay = "3s", backoff = Backoff.FIXED, jitter = Jitter.NONE)
    public CompletionStage<String> post(String entry) {
        return attempts.incrementAndGet() == 1 ? CompletableFuture.failedFuture(new IllegalStateException("first"))
                : CompletableFuture.completedFuture("posted " + entry + (stopped ? " after the stop" : " before the stop"));
    }
}
