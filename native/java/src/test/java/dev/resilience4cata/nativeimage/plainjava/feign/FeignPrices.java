package dev.resilience4cata.nativeimage.plainjava.feign;

import dev.resilience4cata.annotation.CircuitBreaker;
import dev.resilience4cata.annotation.Fallback;
import dev.resilience4cata.annotation.Retry;
import dev.resilience4cata.annotation.Timeout;
import feign.FeignException.FeignClientException;
import feign.Param;
import feign.RequestLine;
import feign.RetryableException;
import java.util.concurrent.CompletableFuture;

/** A Feign client with policies, as in docs/en/guides/http-calls.md#feign: built by Feign, wrapped by Resilient.of. */
public interface FeignPrices {

    @RequestLine("GET /prices/{sku}")
    @Retry(maxAttempts = 3, delay = "0", abortOn = FeignClientException.class)
    @CircuitBreaker(name = "feign-prices", ignoreOn = FeignClientException.class)
    @Timeout("2s")
    @Fallback(method = "unknown")
    String price(@Param("sku") String sku);

    /** No answer, even after the retries: a default method, run by Feign's proxy. */
    default String unknown(String sku, RetryableException unreachable) {
        return "unknown";
    }

    /** The same request through AsyncFeign. */
    interface Async {

        @RequestLine("GET /prices/{sku}")
        @Retry(maxAttempts = 3, delay = "0", abortOn = FeignClientException.class)
        @Fallback(method = "unknown")
        CompletableFuture<String> price(@Param("sku") String sku);

        default String unknown(String sku, RetryableException unreachable) {
            return "unknown";
        }
    }
}
