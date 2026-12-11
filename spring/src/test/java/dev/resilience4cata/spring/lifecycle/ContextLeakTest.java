package dev.resilience4cata.spring.lifecycle;

import static org.assertj.core.api.Assertions.assertThat;

import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.spring.autoconfigure.ResilienceAutoConfiguration;
import dev.resilience4cata.spring.autoconfigure.ResilienceMetricsAutoConfiguration;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.lang.ref.WeakReference;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/**
 * What a context leaves behind once closed, as DevTools restarts and Spring's test context cache close them while the
 * JVM keeps running: none of its meters in a {@link MeterRegistry} that outlives it, and nothing that keeps its
 * registry from being collected, not even a call that was still waiting for its retry when the context closed. On the
 * system clock (no {@code ManualClock}).
 */
class ContextLeakTest {

    private static final int CONTEXTS = 20;

    /** Outlives the contexts, like {@code Metrics.globalRegistry} or a DevTools parent context's registry. */
    private final SimpleMeterRegistry shared = new SimpleMeterRegistry();

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ResilienceAutoConfiguration.class,
                    ResilienceMetricsAutoConfiguration.class))
            // not the context's to close: no destroy method
            .withBean("meters", MeterRegistry.class, () -> shared, definition -> definition.setDestroyMethodName(""))
            .withBean(Ledger.class);

    @Test
    void closedContextsLeaveNoMetersInARegistryThatOutlivesThem() throws Exception {
        for (int i = 0; i < CONTEXTS; i++) {
            runner.run(context -> {
                callEveryInstance(context.getBean(Ledger.class));
                assertThat(libraryMeters()).as("the calls registered meters").isNotEmpty();
            });
            assertThat(libraryMeters()).as("after context %d closed", i).isEmpty();
        }
        assertThat(shared.isClosed()).isFalse();
    }

    @Test
    void closedContextsCanBeCollected() throws Exception {
        List<WeakReference<ResilienceRegistry>> registries = new ArrayList<>();
        AtomicReference<CompletableFuture<String>> pending = new AtomicReference<>();
        for (int i = 0; i < CONTEXTS; i++) {
            boolean closeWhileWaiting = i == CONTEXTS / 2;
            runner.run(context -> {
                registries.add(new WeakReference<>(context.getBean(ResilienceRegistry.class)));
                Ledger ledger = context.getBean(Ledger.class);
                callEveryInstance(ledger);
                if (closeWhileWaiting) {
                    pending.set(ledger.postLater("late").toCompletableFuture());
                }
            });
        }
        assertThat(pending.get().get(5, TimeUnit.SECONDS)).as("finished after its context closed").isEqualTo("posted late");
        pending.set(null);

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
    static void awaitCollected(List<? extends WeakReference<?>> references) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (references.stream().anyMatch(r -> r.get() != null) && System.nanoTime() - deadline < 0) {
            System.gc();
            Thread.sleep(50);
        }
        assertThat(references.stream().filter(r -> r.get() != null).count()).as("registries of closed contexts still reachable")
                .isZero();
    }
}
