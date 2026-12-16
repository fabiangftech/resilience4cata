package dev.resilience4cata.quarkus.deadlines;

import dev.resilience4cata.annotation.Backoff;
import dev.resilience4cata.annotation.Jitter;
import dev.resilience4cata.annotation.Retry;
import dev.resilience4cata.annotation.Timeout;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.concurrent.CompletionStage;

/** An annotated bean that {@link QuoteResource} calls inside the request's deadline. */
@ApplicationScoped
public class QuoteService {

    @Inject
    QuoteBackend backend;

    @Retry(name = "deadline-quotes", maxAttempts = 3, delay = "1s", backoff = Backoff.FIXED, jitter = Jitter.NONE)
    @Timeout("1s")
    public String quote(String sku) {
        return backend.quote(sku);
    }

    @Retry(name = "deadline-quotes-async", maxAttempts = 3, delay = "10ms", backoff = Backoff.FIXED,
            jitter = Jitter.NONE)
    public CompletionStage<String> quoteAsync(String sku) {
        return backend.quoteAsync(sku);
    }
}
