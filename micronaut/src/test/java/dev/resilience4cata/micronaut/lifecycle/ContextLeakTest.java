package dev.resilience4cata.micronaut.lifecycle;

import static org.assertj.core.api.Assertions.assertThat;

import dev.resilience4cata.ResilienceRegistry;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micronaut.context.ApplicationContext;
import java.lang.ref.WeakReference;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/**
 * What a context leaves behind once closed, as tests that start contexts one after another do while the JVM keeps
 * running: none of its meters in a {@link MeterRegistry} that outlives it, and nothing that keeps its registry from
 * being collected, not even a call that was still waiting for its retry when the context closed. On the system clock
 * (environment {@code lifecycle}).
 */
class ContextLeakTest {

    private static final int CONTEXTS = 20;

    /** Outlives the contexts, like {@code Metrics.globalRegistry}. */
    private final SimpleMeterRegistry shared = new SimpleMeterRegistry();

    /** A context whose only {@code MeterRegistry} is {@link #shared} (Micronaut's own metrics off). */
    private ApplicationContext start() {
        return ApplicationContext.builder("lifecycle")
                .properties(Map.of("micronaut.metrics.enabled", "false"))
                .singletons(shared)
                .start();
    }

    @Test
    void closedContextsLeaveNoMetersInARegistryThatOutlivesThem() throws Exception {
        for (int i = 0; i < CONTEXTS; i++) {
            try (ApplicationContext context = start()) {
                assertThat(context.getBean(MeterRegistry.class)).isSameAs(shared);
                callEveryInstance(context.getBean(Ledger.class));
                assertThat(libraryMeters()).as("the calls registered meters").isNotEmpty();
            }
            assertThat(libraryMeters()).as("after context %d closed", i).isEmpty();
        }
        assertThat(shared.isClosed()).isFalse();
    }

    @Test
    void closedContextsCanBeCollected() throws Exception {
        List<WeakReference<ResilienceRegistry>> registries = new ArrayList<>();
        CompletableFuture<String> pending = null;
        for (int i = 0; i < CONTEXTS; i++) {
            try (ApplicationContext context = start()) {
                registries.add(new WeakReference<>(context.getBean(ResilienceRegistry.class)));
                Ledger ledger = context.getBean(Ledger.class);
                callEveryInstance(ledger);
                if (i == CONTEXTS / 2) {
                    pending = ledger.postLater("late").toCompletableFuture();
                }
            }
        }
        assertThat(pending).isNotNull();
        assertThat(pending.get(5, TimeUnit.SECONDS)).as("finished after its context closed").isEqualTo("posted late");
        pending = null;

        awaitCollected(registries);
    }

    private static void callEveryInstance(Ledger ledger) throws Exception {
        assertThat(ledger.post("a")).isEqualTo("posted a");
        assertThat(ledger.postLater("b").toCompletableFuture().get(5, TimeUnit.SECONDS)).isEqualTo("posted b");
    }

    private List<Meter.Id> libraryMeters() {
        return shared.getMeters().stream().map(Meter::getId).filter(id -> id.getName().startsWith("r4c.")).toList();
    }

    /**
     * Waits up to 10 s, collecting garbage, for every registry to be collected. A delay or timeout task still queued
     * holds its call for as long as it is due (a timeout up to two seconds here), so a registry may outlive its context
     * that long; one held for longer is held by something that never lets go.
     */
    private static void awaitCollected(List<? extends WeakReference<?>> references) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (references.stream().anyMatch(r -> r.get() != null) && System.nanoTime() - deadline < 0) {
            System.gc();
            Thread.sleep(50);
        }
        assertThat(references.stream().filter(r -> r.get() != null).count())
                .as("registries of closed contexts still reachable").isZero();
    }
}
