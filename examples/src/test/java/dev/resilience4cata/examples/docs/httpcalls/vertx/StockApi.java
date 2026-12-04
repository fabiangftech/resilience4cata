package dev.resilience4cata.examples.docs.httpcalls.vertx;

// tag::http-calls-vertx-interface[]
import dev.resilience4cata.annotation.CircuitBreaker;
import dev.resilience4cata.annotation.Retry;
import dev.resilience4cata.annotation.Timeout;
import dev.resilience4cata.examples.docs.httpcalls.InventoryClient.ClientError;
import java.util.concurrent.CompletionStage;

public interface StockApi {

    @Retry(maxAttempts = 3, delay = "200ms", abortOn = ClientError.class)
    @CircuitBreaker(name = "stock", ignoreOn = ClientError.class)
    @Timeout("2s")
    CompletionStage<Integer> stock(String sku);
}
// end::http-calls-vertx-interface[]
