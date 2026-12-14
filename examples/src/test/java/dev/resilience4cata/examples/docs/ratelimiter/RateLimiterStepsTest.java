package dev.resilience4cata.examples.docs.ratelimiter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.resilience4cata.CircuitBreakerState;
import dev.resilience4cata.RateLimitExceededException;
import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.Resilient;
import dev.resilience4cata.testkit.ManualClock;
import dev.resilience4cata.testkit.ResilienceTesting;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** The "From simple to complete" ladder of {@code docs/en/policies/rate-limiter.md}. */
class RateLimiterStepsTest {

    private final ManualClock clock = new ManualClock();
    private final ResilienceRegistry registry = ResilienceTesting.registry(clock).build();
    private final AtomicInteger calls = new AtomicInteger();

    @Test
    void step1TheDefaults() {
        LookupApi lookups = Resilient.of(LookupApi.class, id -> "found " + id, registry);
        for (int i = 0; i < 50; i++) {
            lookups.lookup("id");                                           // a burst of 50
        }
        assertThatThrownBy(() -> lookups.lookup("id")).isInstanceOf(RateLimitExceededException.class);
        assertThat(clock.elapsed()).isZero();                               // rejected at once
        clock.advance(Duration.ofMillis(20));                               // 1s / 50
        assertThat(lookups.lookup("id")).isEqualTo("found id");
    }

    @Test
    void step2TwoMethodsShareOneQuota() {
        CrmApi crm = Resilient.of(CrmApi.class, new CrmApi() {
            @Override
            public String findContact(String email) {
                return "contact";
            }

            @Override
            public String updateContact(String email, String phone) {
                return "updated";
            }
        }, registry);
        for (int i = 0; i < 60; i++) {
            crm.findContact("a@example.com");
            crm.updateContact("a@example.com", "+1 555 0100");
        }
        assertThat(clock.elapsed()).isZero();                               // 120 permits used, by both methods
        assertThat(crm.findContact("a@example.com")).isEqualTo("contact");
        assertThat(clock.elapsed()).isEqualTo(Duration.ofMillis(500));      // waited for the next permit: 60s / 120
        assertThat(crm.updateContact("a@example.com", "+1 555 0100")).isEqualTo("updated");
        assertThat(clock.elapsed()).isEqualTo(Duration.ofMillis(1000));
    }

    @Test
    void step3AnOpenBreakerSpendsNoPermitsAndALimitRejectionIsNotAFailure() {
        PushApi push = Resilient.of(PushApi.class, (deviceId, message) -> {
            calls.incrementAndGet();
            return "sent";
        }, registry);

        registry.circuitBreaker("push").forceOpen();
        for (int i = 0; i < 300; i++) {
            assertThat(push.send("d", "m")).isEqualTo("deferred");          // the breaker rejected them
        }
        assertThat(calls).hasValue(0);

        registry.circuitBreaker("push").reset();
        for (int i = 0; i < 100; i++) {
            assertThat(push.send("d", "m")).isEqualTo("sent");              // every permit is still there
        }
        assertThat(push.send("d", "m")).isEqualTo("deferred");              // the 101st: no permit
        assertThat(calls).hasValue(100);
        assertThat(registry.circuitBreaker("push").snapshot().failedCalls()).isZero();
        assertThat(registry.circuitBreaker("push").state()).isEqualTo(CircuitBreakerState.CLOSED);
    }
}
