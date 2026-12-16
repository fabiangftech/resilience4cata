package dev.resilience4cata.spring.deadlines;

import dev.resilience4cata.Deadline;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.stereotype.Component;

/** The remote service behind {@link QuoteService}: it fails its first calls, and records the deadline each call saw. */
@Component
class QuoteBackend {

    final AtomicInteger failuresLeft = new AtomicInteger();
    /** The time left at each call, empty for a call made without a deadline. */
    final List<Optional<Duration>> seen = new CopyOnWriteArrayList<>();

    String quote(String sku) {
        seen.add(Optional.ofNullable(Deadline.current()).map(Deadline::remaining));
        if (failuresLeft.getAndDecrement() > 0) {
            throw new IllegalStateException("quote service unavailable");
        }
        return "quote for " + sku;
    }

    CompletableFuture<String> quoteAsync(String sku) {
        try {
            return CompletableFuture.completedFuture(quote(sku));
        } catch (IllegalStateException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    void reset() {
        failuresLeft.set(0);
        seen.clear();
    }
}
