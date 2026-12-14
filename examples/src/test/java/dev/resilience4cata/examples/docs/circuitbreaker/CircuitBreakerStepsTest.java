package dev.resilience4cata.examples.docs.circuitbreaker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.resilience4cata.CallNotPermittedException;
import dev.resilience4cata.CallTimeoutException;
import dev.resilience4cata.CircuitBreakerHandle;
import dev.resilience4cata.CircuitBreakerState;
import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.Resilient;
import dev.resilience4cata.testkit.ManualClock;
import dev.resilience4cata.testkit.ResilienceTesting;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** The "From simple to complete" ladder of {@code docs/en/policies/circuit-breaker.md}. */
class CircuitBreakerStepsTest {

    private static final String PROFILE_ID =
            "dev.resilience4cata.examples.docs.circuitbreaker.ProfileApi#profile(java.lang.String)";

    private final ManualClock clock = new ManualClock();
    private final ResilienceRegistry registry = ResilienceTesting.registry(clock).build();
    private final AtomicInteger calls = new AtomicInteger();
    private final AtomicBoolean down = new AtomicBoolean();

    @AfterEach
    void clearInterrupt() {
        Thread.interrupted();
    }

    @Test
    void step1TheDefaults() {
        ProfileApi profiles = Resilient.of(ProfileApi.class, userId -> {
            calls.incrementAndGet();
            if (down.get()) {
                throw new IllegalStateException("profile service down");
            }
            return "profile " + userId;
        }, registry);
        CircuitBreakerHandle breaker = registry.circuitBreaker(PROFILE_ID);   // one breaker for this method

        for (int i = 0; i < 50; i++) {
            profiles.profile("ok");
        }
        down.set(true);
        for (int i = 0; i < 49; i++) {
            assertThatThrownBy(() -> profiles.profile("ko")).isInstanceOf(IllegalStateException.class);
        }
        assertThat(breaker.state()).isEqualTo(CircuitBreakerState.CLOSED);   // 99 calls: not judged yet
        assertThatThrownBy(() -> profiles.profile("ko")).isInstanceOf(IllegalStateException.class);
        assertThat(breaker.state()).isEqualTo(CircuitBreakerState.OPEN);     // 100 calls, 50% failed

        down.set(false);
        clock.advance(Duration.ofSeconds(59));
        assertThatThrownBy(() -> profiles.profile("u")).isInstanceOf(CallNotPermittedException.class);
        clock.advance(Duration.ofSeconds(1));                                // 60 s open
        for (int i = 0; i < 10; i++) {                                       // 10 probes
            profiles.profile("probe");
            if (i < 9) {
                assertThat(breaker.state()).isEqualTo(CircuitBreakerState.HALF_OPEN);
            }
        }
        assertThat(breaker.state()).isEqualTo(CircuitBreakerState.CLOSED);
    }

    @Test
    void step1NinetyNineFailuresInARowAreNotJudged() {
        ProfileApi profiles = Resilient.of(ProfileApi.class, userId -> {
            throw new IllegalStateException("profile service down");
        }, registry);
        for (int i = 0; i < 99; i++) {
            assertThatThrownBy(() -> profiles.profile("ko")).isInstanceOf(IllegalStateException.class);
        }
        assertThat(registry.circuitBreaker(PROFILE_ID).state()).isEqualTo(CircuitBreakerState.CLOSED);
        assertThatThrownBy(() -> profiles.profile("ko")).isInstanceOf(IllegalStateException.class);
        assertThat(registry.circuitBreaker(PROFILE_ID).state()).isEqualTo(CircuitBreakerState.OPEN);
    }

    @Test
    void step2BadInputIsIgnoredAndHalfTheLastCallsFailingOpensIt() {
        AtomicBoolean badInput = new AtomicBoolean(true);
        RecommendationApi api = Resilient.of(RecommendationApi.class, userId -> {
            if (badInput.get()) {
                throw new IllegalArgumentException("unknown user");
            }
            if (down.get()) {
                throw new IllegalStateException("down");
            }
            return List.of("book");
        }, registry);
        CircuitBreakerHandle breaker = registry.circuitBreaker("recommendations");

        for (int i = 0; i < 10; i++) {
            assertThatThrownBy(() -> api.recommendations("?")).isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(breaker.snapshot().bufferedCalls()).isZero();             // counted neither way
        badInput.set(false);
        for (int i = 0; i < 5; i++) {
            api.recommendations("u");
        }
        down.set(true);
        for (int i = 0; i < 4; i++) {
            assertThatThrownBy(() -> api.recommendations("u")).isInstanceOf(IllegalStateException.class);
        }
        assertThat(breaker.state()).isEqualTo(CircuitBreakerState.CLOSED);   // 9 calls: below minimumCalls
        assertThatThrownBy(() -> api.recommendations("u")).isInstanceOf(IllegalStateException.class);
        assertThat(breaker.state()).isEqualTo(CircuitBreakerState.OPEN);     // 5 of 10 failed

        down.set(false);
        clock.advance(Duration.ofSeconds(14));
        assertThatThrownBy(() -> api.recommendations("u")).isInstanceOf(CallNotPermittedException.class);
        clock.advance(Duration.ofSeconds(1));                                // 15 s open
        assertThat(api.recommendations("u")).containsExactly("book");
    }

    @Test
    void step2SlowCallsOpenItToo() {
        AtomicInteger n = new AtomicInteger();
        RecommendationApi api = Resilient.of(RecommendationApi.class, userId -> {
            if (n.incrementAndGet() > 2) {
                clock.advance(Duration.ofSeconds(3));                        // slow, but it answers
            }
            return List.of("book");
        }, registry);
        for (int i = 0; i < 10; i++) {
            assertThat(api.recommendations("u")).containsExactly("book");
        }
        assertThat(registry.circuitBreaker("recommendations").state()).isEqualTo(CircuitBreakerState.OPEN);  // 8 of 10 slow
    }

    @Test
    void step3TimeoutsAreFailuresAndAnOpenBreakerStopsTheRetry() {
        PricingApi pricing = Resilient.of(PricingApi.class, sku -> {
            calls.incrementAndGet();
            if (down.get()) {
                try {
                    clock.sleep(Duration.ofSeconds(5));                     // hangs
                } catch (InterruptedException e) {
                    throw new IllegalStateException("interrupted", e);
                }
            }
            return 990L;
        }, registry);
        CircuitBreakerHandle breaker = registry.circuitBreaker("pricing");

        assertThat(pricing.price("sku")).isEqualTo(990L);
        down.set(true);
        for (int i = 0; i < 4; i++) {
            assertThatThrownBy(() -> pricing.price("sku")).isInstanceOf(CallTimeoutException.class);
        }
        assertThat(calls).hasValue(9);                                       // 1 + 4 calls × 2 attempts
        assertThat(breaker.snapshot().failedCalls()).isEqualTo(8);           // every timeout recorded

        assertThatThrownBy(() -> pricing.price("sku")).isInstanceOf(CallNotPermittedException.class);
        assertThat(calls).hasValue(10);                                      // the 10th call opened it; no 2nd attempt
        assertThat(breaker.state()).isEqualTo(CircuitBreakerState.OPEN);
    }
}
