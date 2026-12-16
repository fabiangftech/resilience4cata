package dev.resilience4cata.quarkus.deadlines;

import dev.resilience4cata.Deadline;
import jakarta.enterprise.context.ApplicationScoped;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/** The remote service behind {@link QuoteService}: it fails its first calls, and records the deadline each call saw. */
@ApplicationScoped
public class QuoteBackend {

    private final AtomicInteger failuresLeft = new AtomicInteger();
    private final List<Optional<Duration>> seen = new CopyOnWriteArrayList<>();

    String quote(String sku) {
        seen.add(Optional.ofNullable(Deadline.current()).map(Deadline::remaining));
        if (failuresLeft.getAndDecrement() > 0) {
            throw new IllegalStateException("quote service unavailable");
        }
        return "quote for " + sku;
    }

    CompletionStage<String> quoteAsync(String sku) {
        try {
            return CompletableFuture.completedFuture(quote(sku));
        } catch (IllegalStateException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    /** Fails the next {@code calls} calls. */
    public void fail(int calls) {
        failuresLeft.set(calls);
    }

    /** The time left at each call, empty for a call made without a deadline. */
    public List<Optional<Duration>> seen() {
        return List.copyOf(seen);
    }

    public void reset() {
        failuresLeft.set(0);
        seen.clear();
    }
}
