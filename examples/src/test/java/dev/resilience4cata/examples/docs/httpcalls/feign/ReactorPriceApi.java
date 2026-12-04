package dev.resilience4cata.examples.docs.httpcalls.feign;

// tag::http-calls-feign-reactor-interface[]
import dev.resilience4cata.FallbackContext;
import dev.resilience4cata.FallbackHandler;
import dev.resilience4cata.annotation.CircuitBreaker;
import dev.resilience4cata.annotation.Fallback;
import dev.resilience4cata.annotation.Retry;
import dev.resilience4cata.annotation.Timeout;
import feign.FeignException.FeignClientException;
import feign.Param;
import feign.RequestLine;
import feign.RetryableException;
import reactor.core.publisher.Mono;

public interface ReactorPriceApi {

    @RequestLine("GET /prices/{sku}")
    @Retry(maxAttempts = 3, delay = "200ms", abortOn = FeignClientException.class)
    @CircuitBreaker(name = "reactor-prices", ignoreOn = FeignClientException.class)
    @Timeout("2s")
    @Fallback(value = Unknown.class, applyOn = RetryableException.class) // ReactorFeign rejects a String default method
    Mono<String> price(@Param("sku") String sku);

    final class Unknown implements FallbackHandler<String> {
        @Override
        public String apply(FallbackContext context) {
            return "unknown";
        }
    }
}
// end::http-calls-feign-reactor-interface[]
