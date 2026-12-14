package dev.resilience4cata.micronaut.features;

import dev.resilience4cata.RateLimitExceededException;
import dev.resilience4cata.annotation.RateLimiter;
import dev.resilience4cata.annotation.Retry;
import io.micronaut.context.annotation.Requires;
import jakarta.inject.Singleton;

@Requires(env = "features")
// tag::micronaut-feature-rate-limiter-combined[]
@Singleton
public class NotificationService {

    private final RemoteApi provider;

    public NotificationService(RemoteApi provider) {
        this.provider = provider;
    }

    @Retry(maxAttempts = 2, delay = "100ms", abortOn = RateLimitExceededException.class) // over the quota: final
    @RateLimiter(name = "notifications", permits = 3, period = "1s") // inside the retry: every attempt takes a permit
    public String push(String device) {
        return provider.get("/push/" + device);
    }
}
// end::micronaut-feature-rate-limiter-combined[]
