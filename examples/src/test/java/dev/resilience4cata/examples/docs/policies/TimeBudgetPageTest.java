package dev.resilience4cata.examples.docs.policies;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.Resilient;
import java.time.Duration;
import org.junit.jupiter.api.Test;

/** The time budget of docs/en/policies/README.md#time-budget. */
class TimeBudgetPageTest {

    private static final String QUOTE = QuoteApi.class.getName() + "#quote(java.lang.String)";

    @Test
    void theExampleFitsItsBudget() {
        Resilient.of(QuoteApi.class, symbol -> "42", ResilienceRegistry.builder().build());
    }

    @Test
    void aLongerConfiguredTimeoutFailsTheCreation() {
        ResilienceRegistry registry = ResilienceRegistry.builder()
                .timeoutInstance(QUOTE, timeout -> timeout.timeout(Duration.ofSeconds(1)))
                .build();

        assertThatThrownBy(() -> Resilient.of(QuoteApi.class, symbol -> "42", registry))
                .hasMessageStartingWith("[R4C-REG-010] " + QUOTE + " has @TimeBudget(\"3s\"), but with its policies as"
                        + " configured a call can take 3.6s:");
    }
}
