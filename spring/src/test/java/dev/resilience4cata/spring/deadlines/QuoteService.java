package dev.resilience4cata.spring.deadlines;

import dev.resilience4cata.annotation.Backoff;
import dev.resilience4cata.annotation.Jitter;
import dev.resilience4cata.annotation.Retry;
import dev.resilience4cata.annotation.Timeout;
import java.util.concurrent.CompletableFuture;
import org.springframework.stereotype.Service;

/** An annotated bean that {@link QuoteController} calls inside the request's deadline. */
@Service
public class QuoteService {

    private final QuoteBackend backend;

    public QuoteService(QuoteBackend backend) {
        this.backend = backend;
    }

    @Retry(name = "deadline-quotes", maxAttempts = 3, delay = "1s", backoff = Backoff.FIXED, jitter = Jitter.NONE)
    @Timeout("1s")
    public String quote(String sku) {
        return backend.quote(sku);
    }

    @Retry(name = "deadline-quotes-async", maxAttempts = 3, delay = "10ms", backoff = Backoff.FIXED,
            jitter = Jitter.NONE)
    public CompletableFuture<String> quoteAsync(String sku) {
        return backend.quoteAsync(sku);
    }
}
