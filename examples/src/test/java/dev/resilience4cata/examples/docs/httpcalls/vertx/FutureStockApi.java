package dev.resilience4cata.examples.docs.httpcalls.vertx;

import dev.resilience4cata.annotation.Retry;
import io.vertx.core.Future;

/** What not to do: Vert.x's Future is not a CompletionStage, so the retry sees only that a Future was returned. */
public interface FutureStockApi {

    @Retry(maxAttempts = 3, delay = "10ms")
    Future<String> stock(String sku);
}
