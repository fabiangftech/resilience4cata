package dev.resilience4cata.quarkus.deployment;

import dev.resilience4cata.Pipeline;
import dev.resilience4cata.ResilienceRegistry;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.ContextKey;
import io.opentelemetry.context.Scope;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** What a retry's next attempt sees of the OpenTelemetry context its caller had. */
final class ContextAttempts {

    static final ContextKey<String> REQUEST = ContextKey.named("request");

    private ContextAttempts() {
    }

    /**
     * Calls a retry with {@code request-1} in the context, fails the first attempt from a thread whose context has
     * {@code request-2}, and returns the request the second attempt sees, on the new virtual thread it starts on.
     */
    @SuppressWarnings("try") // scopes held only to be closed
    static String secondAttemptSees(ResilienceRegistry registry) throws Exception {
        Pipeline<String> pipeline = Pipeline.builder(registry, "context", String.class)
                .retry(r -> r.maxAttempts(2).delay(Duration.ofMillis(1))).build();
        CompletableFuture<String> first = new CompletableFuture<>();
        AtomicInteger attempts = new AtomicInteger();
        CompletableFuture<String> result;
        try (Scope ignored = Context.root().with(REQUEST, "request-1").makeCurrent()) {
            result = pipeline.executeAsync(() -> attempts.incrementAndGet() == 1 ? first
                    : CompletableFuture.completedFuture(String.valueOf(Context.current().get(REQUEST))));
        }
        Thread client = Thread.ofPlatform().start(() -> {
            try (Scope ignored = Context.root().with(REQUEST, "request-2").makeCurrent()) {
                first.completeExceptionally(new IllegalStateException("boom"));
            }
        });
        client.join();
        return result.get(5, TimeUnit.SECONDS);
    }
}
