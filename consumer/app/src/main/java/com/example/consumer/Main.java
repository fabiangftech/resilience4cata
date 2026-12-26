package com.example.consumer;

import dev.resilience4cata.AttemptStats;
import dev.resilience4cata.CircuitBreakerSnapshot;
import dev.resilience4cata.ContextPropagator;
import dev.resilience4cata.Deadline;
import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.Resilient;
import dev.resilience4cata.config.ResilienceConfig;
import dev.resilience4cata.event.EventHistory;
import dev.resilience4cata.event.ResilienceEvent;
import dev.resilience4cata.event.RetryEvent;
import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Uses resilience4cata as installed from its published artifacts (consumer/check.sh): generated code for an
 * interface and a class, an async method, configuration read from the class path, and the features 1.4.0 added
 * (Quotes, with an event history and a context propagator on the registry). Fails with an exception, so a
 * non-zero exit, when something does not behave as documented.
 */
public final class Main {

    private static final ThreadLocal<String> CONTEXT = new ThreadLocal<>();

    /** Carries {@link #CONTEXT} to the work an asynchronous retry starts later, on another thread. */
    private static final ContextPropagator CONTEXT_PROPAGATOR = () -> {
        String captured = CONTEXT.get();
        return () -> {
            String previous = CONTEXT.get();
            CONTEXT.set(captured);
            return () -> CONTEXT.set(previous);
        };
    };

    private Main() {
    }

    public static void main(String[] args) throws Exception {
        ResilienceConfig config = ResilienceConfig.load();
        EventHistory history = EventHistory.create(20);
        ResilienceRegistry registry = config.applyTo(ResilienceRegistry.builder())
                .listen(ResilienceEvent.class, history)
                .contextPropagator(CONTEXT_PROPAGATOR)
                .build();

        AtomicInteger attempts = new AtomicInteger();
        Inventory down = Resilient.of(Inventory.class, new Inventory() {
            @Override
            public int stock(String sku) throws IOException {
                attempts.incrementAndGet();
                throw new IOException("down");
            }

            @Override
            public CompletableFuture<Integer> stockAsync(String sku) {
                return attempts.incrementAndGet() % 2 == 1
                        ? CompletableFuture.failedFuture(new IOException("down"))
                        : CompletableFuture.completedFuture(7);
            }
        }, registry);
        check(down.stock("a") == -1, "the fallback answers after the retries");
        check(attempts.get() == 4, "resilience4cata.properties sets 4 attempts, got " + attempts.get());

        attempts.set(0);
        int async = down.stockAsync("a").get();
        check(async == 7 && attempts.get() == 2, "the async retry succeeds on attempt 2, got " + attempts.get());

        Warehouse warehouse = Resilient.create(Warehouse.class, registry, "north");
        check(!warehouse.getClass().equals(Warehouse.class), "Resilient.create returns the generated subclass");
        check(warehouse.reserve("b").equals("north:b") && warehouse.calls() == 3, "the class's retry runs 3 attempts");

        check(registry.circuitBreaker("inventory") != null, "the breaker is in the registry");

        checkFeatures14(registry, history);
        System.out.println("consumer OK (" + (Main.class.getModule().isNamed() ? "module path" : "class path") + ")");
    }

    /** The features 1.4.0 added (Quotes): each backend call fails while {@code failures} is above 0. */
    private static void checkFeatures14(ResilienceRegistry registry, EventHistory history) throws Exception {
        AtomicInteger calls = new AtomicInteger();
        AtomicInteger failures = new AtomicInteger();
        Quotes quotes = Resilient.of(Quotes.class, new Quotes() {
            private String call(String value) throws IOException {
                calls.incrementAndGet();
                if (failures.getAndDecrement() > 0) {
                    throw new IOException("down");
                }
                return value;
            }

            @Override
            public String deadlineRetry() throws IOException {
                return call("deadline");
            }

            @Override
            public String total() throws IOException {
                return call("total");
            }

            @Override
            public String ordered() throws IOException {
                return call("ordered");
            }

            @Override
            public String attempts() throws IOException {
                return call("attempts");
            }

            @Override
            public CompletableFuture<String> contextRetry() {
                calls.incrementAndGet();
                return failures.getAndDecrement() > 0
                        ? CompletableFuture.failedFuture(new IOException("down"))
                        : CompletableFuture.completedFuture("context=" + CONTEXT.get());
            }
        }, registry);

        failures.set(100);
        try {
            Deadline.after(Duration.ofMinutes(1)).call(quotes::deadlineRetry);
            check(false, "the retry under a deadline fails");
        } catch (IOException expected) {
            check(calls.get() == 1, "a delay of an hour does not fit in a deadline of a minute: 1 attempt, got "
                    + calls.get());
        }
        check(history.events("quotes-deadline").stream().anyMatch(event -> event instanceof RetryEvent.GaveUp gaveUp
                && gaveUp.reason() == RetryEvent.Reason.DEADLINE), "the history keeps the retry's GaveUp (DEADLINE)");

        calls.set(0);
        check(quotes.total().equals("fallback: IOException") && calls.get() == 1,
                "the total of a minute leaves no time for the delay of an hour: 1 attempt, got " + calls.get());
        calls.set(0);
        String expired = Deadline.after(Duration.ZERO).call(quotes::total);
        check(expired.equals("fallback: DeadlineExceededException") && calls.get() == 0,
                "past the caller's deadline the fallback answers without an attempt, got " + expired);

        calls.set(0);
        try {
            quotes.ordered();
            check(false, "the ordered retry fails");
        } catch (IOException expected) {
            CircuitBreakerSnapshot breaker = registry.circuitBreaker("quotes-order").snapshot();
            check(calls.get() == 3 && breaker.bufferedCalls() == 1,
                    "the breaker outside the retry sees 1 call for 3 attempts, got " + breaker.bufferedCalls());
        }

        failures.set(2);
        check(quotes.attempts().equals("attempts"), "the counted retry succeeds on attempt 3");
        AttemptStats stats = registry.retry("quotes-attempts").attemptStats();
        check(stats != null && stats.count("1", "failure") == 1 && stats.count("2", "failure") == 1
                && stats.count("3", "success") == 1, "resilience4cata.properties turns recordAttempts on: " + stats);

        failures.set(1);
        CompletableFuture<String> stage;
        CONTEXT.set("request-7");
        try {
            stage = quotes.contextRetry();
        } finally {
            CONTEXT.remove();
        }
        String context = stage.get();
        check(context.equals("context=request-7"), "the async retry's next attempt sees the caller's context, got "
                + context);
    }

    private static void check(boolean condition, String what) {
        if (!condition) {
            throw new AssertionError(what);
        }
    }
}
