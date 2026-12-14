package dev.resilience4cata.micronaut.features;

import dev.resilience4cata.AdaptiveLimitFullException;
import dev.resilience4cata.annotation.AdaptiveLimit;
import dev.resilience4cata.annotation.Fallback;
import dev.resilience4cata.annotation.Timeout;
import io.micronaut.context.annotation.Requires;
import jakarta.inject.Singleton;
import java.util.List;
import java.util.concurrent.CompletableFuture;

@Requires(env = "features")
// tag::micronaut-feature-adaptive-limit-combined[]
@Singleton
public class SuggestionService {

    private final RemoteApi suggester;

    public SuggestionService(RemoteApi suggester) {
        this.suggester = suggester;
    }

    @AdaptiveLimit(name = "suggestions", initialLimit = 2, maxLimit = 50)
    @Timeout("300ms")
    @Fallback(method = "noSuggestions")
    public CompletableFuture<List<String>> suggest(String prefix) {
        return suggester.getAsync("/suggest/" + prefix).thenApply(List::of);
    }

    protected CompletableFuture<List<String>> noSuggestions(String prefix, AdaptiveLimitFullException overloaded) {
        return CompletableFuture.completedFuture(List.of()); // over the limit: an empty list, at once
    }
}
// end::micronaut-feature-adaptive-limit-combined[]
