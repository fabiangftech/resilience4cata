package dev.resilience4cata.quarkus.deployment;

import static org.assertj.core.api.Assertions.assertThat;

import dev.resilience4cata.ContextPropagator;
import dev.resilience4cata.Pipeline;
import dev.resilience4cata.ResilienceRegistry;
import io.quarkus.test.QuarkusExtensionTest;
import jakarta.annotation.Priority;
import jakarta.enterprise.inject.Produces;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

/** The application's {@link ContextPropagator} beans reach the registry, highest priority first. */
class ContextPropagatorBeansTest {

    @RegisterExtension
    static final QuarkusExtensionTest TEST = new QuarkusExtensionTest()
            .withApplicationRoot(jar -> jar.addClasses(Propagators.class));

    @Inject
    ResilienceRegistry registry;

    @Test
    void theyAreRegisteredInPriorityOrder() throws Exception {
        Pipeline<String> pipeline = Pipeline.builder(registry, "p", String.class)
                .retry(retry -> retry.maxAttempts(2)).build();

        assertThat(pipeline.executeAsync(() -> CompletableFuture.completedFuture("ok")).get()).isEqualTo("ok");
        assertThat(Propagators.CAPTURED).containsExactly("first", "second");
    }

    @Singleton
    public static class Propagators {

        static final List<String> CAPTURED = new CopyOnWriteArrayList<>();

        private static ContextPropagator named(String name) {
            return () -> {
                CAPTURED.add(name);
                return () -> () -> { };
            };
        }

        @Produces
        @Singleton
        @Priority(1)
        ContextPropagator second() {
            return named("second");
        }

        @Produces
        @Singleton
        @Priority(2)
        ContextPropagator first() {
            return named("first");
        }
    }
}
