package dev.resilience4cata.micronaut.features;

import dev.resilience4cata.CallNotPermittedException;
import dev.resilience4cata.CallTimeoutException;
import dev.resilience4cata.annotation.CircuitBreaker;
import dev.resilience4cata.annotation.Fallback;
import dev.resilience4cata.annotation.Timeout;
import io.micronaut.context.annotation.Requires;
import jakarta.inject.Singleton;

@Requires(env = "features")
// tag::micronaut-feature-fallback-combined[]
@Singleton
public class ProfileService {

    private final RemoteApi profiles;

    public ProfileService(RemoteApi profiles) {
        this.profiles = profiles;
    }

    @Fallback(method = "degraded")
    @CircuitBreaker(name = "profiles")
    @Timeout("1s")
    public String profile(String user) {
        return profiles.get("/profiles/" + user);
    }

    protected String degraded(String user, CallTimeoutException slow) {
        return "basic profile of " + user;        // the service is slow: a smaller answer
    }

    protected String degraded(String user, CallNotPermittedException open) {
        return "profiles are paused";             // the breaker is open: say so
    }
}
// end::micronaut-feature-fallback-combined[]
