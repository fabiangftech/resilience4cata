package dev.resilience4cata.spring.features;

import dev.resilience4cata.CallTimeoutException;
import dev.resilience4cata.annotation.Fallback;
import dev.resilience4cata.annotation.Timeout;
import dev.resilience4cata.spring.features.Backends.RatesClient;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Service;

// tag::spring-feature-timeout[]
@Service
public class ExchangeRates {

    private final RatesClient client;
    private final Map<String, String> lastKnown = new ConcurrentHashMap<>();

    public ExchangeRates(RatesClient client) {
        this.client = client;
    }

    @Timeout("2s")
    @Fallback(method = "lastKnownRate")
    public String rate(String currency) {
        String rate = client.fetch(currency);
        lastKnown.put(currency, rate);
        return rate;
    }

    // takes CallTimeoutException: only a timeout falls back, other failures reach the caller
    protected String lastKnownRate(String currency, CallTimeoutException timeout) {
        return lastKnown.getOrDefault(currency, "unavailable");
    }

    @Timeout("2s")
    public CompletableFuture<String> rateAsync(String currency) {
        return client.fetchAsync(currency);   // fails with CallTimeoutException, no thread is interrupted
    }
}
// end::spring-feature-timeout[]
