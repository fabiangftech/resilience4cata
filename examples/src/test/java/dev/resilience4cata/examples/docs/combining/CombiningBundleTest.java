package dev.resilience4cata.examples.docs.combining;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.resilience4cata.CallNotPermittedException;
import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.Resilient;
import dev.resilience4cata.testkit.ManualClock;
import dev.resilience4cata.testkit.ResilienceTesting;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * The bundle step of {@code docs/en/guides/combining.md}. Apart from {@link CombiningPageTest} because the bundle uses
 * {@code @TimeBudget}, added in 1.4.0 (listed in generated-code-exclusions.txt).
 */
class CombiningBundleTest {

    private final ManualClock clock = new ManualClock();
    private final ResilienceRegistry registry = ResilienceTesting.registry(clock).build();
    private final AtomicInteger calls = new AtomicInteger();

    @Test
    void theBundleGivesEveryMethodTheSameStack() {
        PaymentsApi payments = Resilient.of(PaymentsApi.class, new PaymentsApi() {
            @Override
            public String status(String paymentId) {
                return "settled";
            }

            @Override
            public String charge(String orderId) {
                calls.incrementAndGet();
                throw new IllegalStateException("card declined");
            }

            @Override
            public String refund(String paymentId) {
                return "refunded";
            }
        }, registry);

        assertThat(payments.status("p-1")).isEqualTo("settled");
        assertThatThrownBy(() -> payments.charge("o-1")).isInstanceOf(IllegalStateException.class);
        assertThat(calls).hasValue(1);   // the charge was not repeated

        registry.circuitBreaker("partner").forceOpen();   // one breaker for the partner, shared by the three methods
        assertThat(payments.status("p-1")).isEqualTo("pending");
        assertThatThrownBy(() -> payments.refund("p-1")).isInstanceOf(CallNotPermittedException.class);
        assertThatThrownBy(() -> payments.charge("o-2")).isInstanceOf(CallNotPermittedException.class);
        assertThat(calls).hasValue(1);
    }
}
