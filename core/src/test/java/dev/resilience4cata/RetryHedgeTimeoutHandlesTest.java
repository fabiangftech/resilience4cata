package dev.resilience4cata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.resilience4cata.generated.Policies;
import java.time.Duration;
import org.junit.jupiter.api.Test;

/** {@link ResilienceRegistry#retry}, {@link ResilienceRegistry#hedge} and {@link ResilienceRegistry#timeout}. */
class RetryHedgeTimeoutHandlesTest {

    private final ResilienceRegistry registry = ResilienceRegistry.builder().build();

    @Test
    void aRetryHandleShowsItsConfigAndTheSnapshotsRow() {
        Policies.retry(registry, "Payments#charge()", "payments", "", r -> r.maxAttempts(5), false);
        RetryHandle retry = registry.retry("payments");
        assertThat(retry.id()).isEqualTo("payments");
        assertThat(retry.config().maxAttempts()).isEqualTo(5);
        assertThat(retry.snapshot()).isEqualTo(registry.snapshot().retries().get(0));
        assertThat(retry.snapshot().budget()).as("no retry budget").isNull();
    }

    @Test
    void aRetryWithABudgetShowsItsWindow() {
        Policies.retry(registry, "Payments#charge()", "", "", r -> r.budgetPercent(20), false);
        assertThat(registry.retry("Payments#charge()").snapshot().budget()).isNotNull();
    }

    @Test
    void aHedgeHandleShowsItsConfigAndTheSnapshotsRow() {
        Policies.hedge(registry, "Quotes#get()", "quotes", "", h -> h.delay(Duration.ofMillis(20)), false);
        HedgeHandle hedge = registry.hedge("quotes");
        assertThat(hedge.id()).isEqualTo("quotes");
        assertThat(hedge.config().delay()).isEqualTo(Duration.ofMillis(20));
        assertThat(hedge.snapshot()).isEqualTo(registry.snapshot().hedges().get(0));
    }

    @Test
    void aTimeoutHandleIsTheFirstCallSiteWithItsId() {
        Policies.timeout(registry, "Orders#place()", "orders", "", t -> t.timeout(Duration.ofSeconds(2)), false);
        Policies.timeout(registry, "Orders#cancel()", "orders", "", t -> t.timeout(Duration.ofSeconds(2)), false);
        TimeoutHandle timeout = registry.timeout("orders");
        assertThat(timeout.id()).isEqualTo("orders");
        assertThat(timeout.config().timeout()).isEqualTo(Duration.ofSeconds(2));
        assertThat(timeout.snapshot()).isEqualTo(registry.snapshot().timeouts().get(0));
        assertThat(registry.snapshot().timeouts()).hasSize(1);
    }

    @Test
    void anUnknownIdNamesTheKnownOnesWithItsCode() {
        Policies.retry(registry, "Payments#charge()", "payments", "", null, false);
        assertThatThrownBy(() -> registry.retry("payment"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("R4C-").hasMessageContaining("No retry 'payment'").hasMessageContaining("payments");
        assertThatThrownBy(() -> registry.hedge("nobody")).hasMessageContaining("No hedge 'nobody'");
        assertThatThrownBy(() -> registry.timeout("nobody")).hasMessageContaining("No timeout 'nobody'");
    }
}
