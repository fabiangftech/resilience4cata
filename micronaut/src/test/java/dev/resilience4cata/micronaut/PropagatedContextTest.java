package dev.resilience4cata.micronaut;

import static org.assertj.core.api.Assertions.assertThat;

import dev.resilience4cata.ContextPropagator;
import dev.resilience4cata.Pipeline;
import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.testkit.ManualClock;
import io.micronaut.context.ApplicationContext;
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.core.propagation.PropagatedContextElement;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The {@link ContextPropagator} the integration registers for Micronaut's {@link PropagatedContext}: an element of
 * the caller's context reaches a retry's next attempt, which runs, after the first attempt failed on a thread that has
 * another request's context, on the thread that advances the {@link ManualClock} and has a context of its own. Turned
 * off, or with scoped-value propagation, there is no such bean.
 */
@SuppressWarnings({"deprecation", "try"}) // propagate(): the thread-local mode these tests run in; scopes unread
class PropagatedContextTest {

    /** The element that travels. */
    record Request(String id) implements PropagatedContextElement {
    }

    @Test
    void theNextAttemptOfAnAsynchronousRetrySeesTheCallersContext() throws Exception {
        try (ApplicationContext context = ApplicationContext.run()) {
            assertThat(context.getBeansOfType(ContextPropagator.class))
                    .contains(PropagatedContextBinding.PropagatedContextPropagator.INSTANCE);
            assertThat(secondAttemptSees(context)).isEqualTo("request-1");
        }
    }

    @Test
    void turnedOffThereIsNoPropagatorAndTheAttemptSeesNoContext() throws Exception {
        try (ApplicationContext context = ApplicationContext.run(
                Map.of("resilience4cata.micronaut.context-propagation.enabled", "false"))) {
            assertThat(context.getBeansOfType(ContextPropagator.class)).isEmpty();
            assertThat(secondAttemptSees(context)).as("no propagator: the clock thread's own").isEqualTo("clock");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"scoped-value", "scoped_value", "SCOPED_VALUE", "SCOPED-VALUE", "scopedValue", "ScopedValue",
            "Scoped-Value", "scoped.value"})
    void withScopedValuePropagationThereIsNoPropagator(String mode) {
        try (ApplicationContext context = ApplicationContext.run(Map.of("micronaut.propagation", mode))) {
            assertThat(context.getBeansOfType(ContextPropagator.class)).as(mode).isEmpty();
        } finally {
            // Micronaut 5 sets the mode JVM-wide when a context starts: put the default back for the other tests.
            ApplicationContext.run(Map.of("micronaut.propagation", "thread-local")).close();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"thread-local", "threadLocal", "THREAD_LOCAL"})
    void withThreadLocalPropagationSetThePropagatorStays(String mode) {
        try (ApplicationContext context = ApplicationContext.run(Map.of("micronaut.propagation", mode))) {
            assertThat(context.getBeansOfType(ContextPropagator.class)).as(mode).hasSize(1);
        }
    }

    @Test
    void aCallerWithoutAContextCapturesTheSharedEmptySnapshot() {
        ContextPropagator propagator = PropagatedContextBinding.PropagatedContextPropagator.INSTANCE;
        assertThat(PropagatedContext.exists()).isFalse();
        assertThat(propagator.capture()).isSameAs(propagator.capture());

        try (PropagatedContext.Scope ignored = PropagatedContext.getOrEmpty().plus(new Request("r")).propagate()) {
            ContextPropagator.Snapshot snapshot = propagator.capture();
            assertThat(snapshot).isNotSameAs(propagator.capture());
        }
    }

    @Test
    void closeGivesTheThreadItsOwnContextBack() {
        ContextPropagator propagator = PropagatedContextBinding.PropagatedContextPropagator.INSTANCE;
        ContextPropagator.Snapshot snapshot;
        try (PropagatedContext.Scope ignored = PropagatedContext.getOrEmpty().plus(new Request("caller")).propagate()) {
            snapshot = propagator.capture();
        }
        try (PropagatedContext.Scope ignored = PropagatedContext.getOrEmpty().plus(new Request("own")).propagate()) {
            ContextPropagator.Scope scope = snapshot.restore();
            assertThat(seen()).isEqualTo("caller");
            scope.close();
            assertThat(seen()).isEqualTo("own");
        }
        assertThat(PropagatedContext.exists()).isFalse();
    }

    private static String seen() {
        return PropagatedContext.find().flatMap(c -> c.find(Request.class)).map(Request::id).orElse("none");
    }

    /**
     * Calls a retry with {@code request-1} in the context, fails the first attempt from a thread that has
     * {@code request-2}, starts the second by advancing the clock in a context that has {@code clock}, and returns
     * what it sees.
     */
    private static String secondAttemptSees(ApplicationContext context) throws Exception {
        Pipeline<String> pipeline = Pipeline.builder(context.getBean(ResilienceRegistry.class), "p", String.class)
                .retry(r -> r.maxAttempts(2).delay(Duration.ofSeconds(1))).build();
        CompletableFuture<String> first = new CompletableFuture<>();
        AtomicInteger attempts = new AtomicInteger();
        CompletableFuture<String> result;
        try (PropagatedContext.Scope ignored = PropagatedContext.getOrEmpty().plus(new Request("request-1")).propagate()) {
            result = pipeline.executeAsync(() -> attempts.incrementAndGet() == 1 ? first
                    : CompletableFuture.completedFuture(seen()));
        }
        Thread client = Thread.ofPlatform().start(() -> {
            try (PropagatedContext.Scope ignored = PropagatedContext.getOrEmpty().plus(new Request("request-2"))
                    .propagate()) {
                first.completeExceptionally(new IllegalStateException("boom"));
            }
        });
        client.join();
        try (PropagatedContext.Scope ignored = PropagatedContext.getOrEmpty().plus(new Request("clock")).propagate()) {
            context.getBean(ManualClock.class).advance(Duration.ofSeconds(1));
            assertThat(seen()).as("put back after the attempt").isEqualTo("clock");
        }
        return result.get(5, TimeUnit.SECONDS);
    }
}
