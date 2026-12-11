package dev.resilience4cata.spring;

import static org.assertj.core.api.Assertions.assertThat;

import dev.resilience4cata.ContextPropagator;
import dev.resilience4cata.Pipeline;
import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.micrometer.MicrometerContextPropagator;
import dev.resilience4cata.testkit.ManualClock;
import io.micrometer.context.ContextRegistry;
import io.micrometer.context.ContextSnapshotFactory;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationContext;

/**
 * The {@link MicrometerContextPropagator} the auto-configuration registers when it is turned on: a value of Micrometer's global
 * {@link ContextRegistry} reaches a retry's next attempt, which runs, after the first attempt failed on a thread of
 * another request, on the thread that advances the {@link ManualClock} and has a value of its own. By default, or
 * without the library, nothing is registered and the attempt sees that thread's value.
 */
class ContextPropagationTest {

    private static final String KEY = "r4c.spring.test.request";
    private static final ThreadLocal<String> REQUEST = new ThreadLocal<>();

    private final ApplicationContextRunner runner = Runners.runner();
    private final ApplicationContextRunner enabled =
            runner.withPropertyValues("resilience4cata.spring.context-propagation.enabled=true");

    @BeforeEach
    void register() {
        ContextRegistry.getInstance().registerThreadLocalAccessor(KEY, REQUEST::get, REQUEST::set, REQUEST::remove);
    }

    @AfterEach
    void unregister() {
        ContextRegistry.getInstance().removeThreadLocalAccessor(KEY);
        REQUEST.remove();
    }

    @Test
    void turnedOnTheNextAttemptOfAnAsynchronousRetrySeesTheCallersValue() {
        enabled.run(context -> {
            assertThat(context).hasSingleBean(MicrometerContextPropagator.class);
            assertThat(secondAttemptSees(context)).isEqualTo("request-1");
        });
    }

    @Test
    void nothingIsRegisteredWithoutTheLibraryOrTheMicrometerModule() {
        enabled.withClassLoader(new FilteredClassLoader(ContextSnapshotFactory.class)).run(context ->
                assertThat(context).hasNotFailed().doesNotHaveBean(ContextPropagator.class));
        enabled.withClassLoader(new FilteredClassLoader(MicrometerContextPropagator.class)).run(context ->
                assertThat(context).hasNotFailed().doesNotHaveBean(ContextPropagator.class));
    }

    @Test
    void byDefaultNothingIsRegisteredAndTheAttemptSeesTheThreadsValue() {
        runner.run(context -> {
            assertThat(context).doesNotHaveBean(ContextPropagator.class);
            assertThat(secondAttemptSees(context)).as("no propagator: the clock thread's own").isEqualTo("clock");
        });
    }

    @Test
    void anApplicationsOwnMicrometerPropagatorIsTheOnlyOne() {
        MicrometerContextPropagator own = MicrometerContextPropagator.create();
        enabled.withBean(MicrometerContextPropagator.class, () -> own).run(context ->
                assertThat(context.getBeansOfType(ContextPropagator.class)).containsOnlyKeys(
                        context.getBeanNamesForType(MicrometerContextPropagator.class)[0])
                        .containsValue(own));
    }

    /**
     * Calls a retry with {@code request-1} set, fails the first attempt from a thread that holds {@code request-2},
     * starts the second by advancing the clock from a thread that holds {@code clock}, and returns what it sees.
     */
    private static String secondAttemptSees(ApplicationContext context) throws Exception {
        Pipeline<String> pipeline = Pipeline.builder(context.getBean(ResilienceRegistry.class), "p", String.class)
                .retry(r -> r.maxAttempts(2).delay(Duration.ofSeconds(1))).build();
        CompletableFuture<String> first = new CompletableFuture<>();
        AtomicInteger attempts = new AtomicInteger();
        REQUEST.set("request-1");
        CompletableFuture<String> result = pipeline.executeAsync(() -> attempts.incrementAndGet() == 1 ? first
                : CompletableFuture.completedFuture(String.valueOf(REQUEST.get())));
        REQUEST.remove();
        Thread client = Thread.ofPlatform().start(() -> {
            REQUEST.set("request-2");
            first.completeExceptionally(new IllegalStateException("boom"));
        });
        client.join();
        REQUEST.set("clock");
        context.getBean(ManualClock.class).advance(Duration.ofSeconds(1));
        assertThat(REQUEST.get()).as("put back after the attempt").isEqualTo("clock");
        return result.get(5, TimeUnit.SECONDS);
    }
}
