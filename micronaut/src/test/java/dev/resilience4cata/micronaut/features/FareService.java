package dev.resilience4cata.micronaut.features;

import dev.resilience4cata.CallNotPermittedException;
import dev.resilience4cata.annotation.CircuitBreaker;
import dev.resilience4cata.annotation.Fallback;
import dev.resilience4cata.annotation.Hedge;
import io.micronaut.context.annotation.Requires;
import jakarta.inject.Singleton;
import java.util.concurrent.CompletableFuture;

@Requires(env = "features")
// tag::micronaut-feature-hedge-combined[]
@Singleton
public class FareService {

    private final RemoteApi replicas;

    public FareService(RemoteApi replicas) {
        this.replicas = replicas;
    }

    @Hedge(delay = "100ms")
    @CircuitBreaker(name = "fares") // each attempt, the hedge included, goes through the breaker
    @Fallback(method = "faresPaused")
    public CompletableFuture<String> fare(String route) {
        return replicas.getAsync("/fares/" + route);
    }

    protected CompletableFuture<String> faresPaused(String route, CallNotPermittedException open) {
        return CompletableFuture.completedFuture("fares are paused");
    }
}
// end::micronaut-feature-hedge-combined[]
