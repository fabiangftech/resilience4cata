package dev.resilience4cata.nativeimage.spring.feign;

import dev.resilience4cata.annotation.CircuitBreaker;
import dev.resilience4cata.annotation.Fallback;
import dev.resilience4cata.annotation.Retry;
import dev.resilience4cata.annotation.Timeout;
import feign.FeignException.FeignClientException;
import feign.RetryableException;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

/** A Spring Cloud OpenFeign client with policies, calling this application's own {@link FeignBackend}. */
@FeignClient(name = "feign-prices", url = "http://localhost") // the port: SelfTarget
public interface FeignPrices {

    @GetMapping("/feign-backend/prices/{sku}")
    @Retry(maxAttempts = 3, delay = "0", abortOn = FeignClientException.class)
    @CircuitBreaker(name = "feign-prices", ignoreOn = FeignClientException.class)
    @Timeout("3s")
    @Fallback(method = "unknown")
    String price(@PathVariable("sku") String sku);

    /** No answer, even after the retries: a default method, run by Feign's proxy. */
    default String unknown(String sku, RetryableException unreachable) {
        return "unknown";
    }
}
