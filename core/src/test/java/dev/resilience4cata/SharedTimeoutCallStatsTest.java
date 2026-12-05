package dev.resilience4cata;

import static org.assertj.core.api.Assertions.assertThat;

import dev.resilience4cata.generated.TimeoutPolicy;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;

/**
 * Call sites that share a timeout's {@code name} each have their own timeout, but count their calls together, so that
 * {@link ResilienceRegistry#timeout(String)} and the exporters report all of them.
 */
class SharedTimeoutCallStatsTest {

    @Test
    void callSitesThatShareATimeoutsNameCountTogether() {
        ResilienceRegistry registry = ResilienceRegistry.builder().timeoutDefaults(t -> t.recordCalls(true)).build();
        TimeoutPolicy first = registry.timeoutPolicy("A#a()", "shared", "", null, false);
        TimeoutPolicy second = registry.timeoutPolicy("B#b()", "shared", "", null, false);
        assertThat(second).isNotSameAs(first);

        first.executeAsync(() -> CompletableFuture.completedFuture("a"));
        second.executeAsync(() -> CompletableFuture.completedFuture("b"));
        second.executeAsync(() -> CompletableFuture.failedFuture(new IllegalStateException("down")));

        CallStats stats = registry.timeout("shared").callStats();
        assertThat(stats).isSameAs(second.callStats());
        assertThat(stats.count("success")).isEqualTo(2);
        assertThat(stats.count("failure")).isOne();
    }

    @Test
    void theFirstCallSitesKeysDecide() {
        ResilienceRegistry registry = ResilienceRegistry.builder().build();
        TimeoutPolicy first = registry.timeoutPolicy("A#a()", "shared", "", null, false);
        TimeoutPolicy second = registry.timeoutPolicy("B#b()", "shared", "", t -> t.recordLatency(true), false);

        assertThat(first.callStats()).isNull();
        assertThat(second.callStats()).as("counted in the first one's counters, which do not exist").isNull();
    }

    @Test
    void callSitesWithTheirOwnIdsCountApart() {
        ResilienceRegistry registry = ResilienceRegistry.builder().timeoutDefaults(t -> t.recordCalls(true)).build();
        TimeoutPolicy a = registry.timeoutPolicy("A#a()", "", "", null, false);
        TimeoutPolicy b = registry.timeoutPolicy("B#b()", "", "", null, false);

        a.executeAsync(() -> CompletableFuture.completedFuture("a"));

        assertThat(a.callStats().count("success")).isOne();
        assertThat(b.callStats().count("success")).isZero();
    }
}
