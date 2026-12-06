package dev.resilience4cata.generated;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.resilience4cata.CircuitBreakerConfig;
import dev.resilience4cata.CircuitBreakerState;
import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

/** {@code waitInOpenMultiplier} and {@code maxWaitInOpen}: the wait of each opening, on a fixed clock. */
class CircuitBreakerOpenBackoffTest {

    private static final long SECOND = 1_000_000_000L;
    private static final IOException FAILURE = new IOException("down");

    private final AtomicLong now = new AtomicLong(1_000 * SECOND);

    private CircuitBreakerPolicy breaker(CircuitBreakerConfig.Builder config) {
        return new CircuitBreakerPolicy("cb", config.build(), PolicyEnvironment.forTest(now::get, nanos -> { }));
    }

    /** One failure opens it; one probe; 10 s open, doubled at each opening from half-open, up to 35 s. */
    private static CircuitBreakerConfig.Builder growing() {
        return CircuitBreakerConfig.builder().windowSize(1).minimumCalls(1).failureRateThreshold(100).halfOpenCalls(1)
                .waitInOpen(Duration.ofSeconds(10)).waitInOpenMultiplier(2).maxWaitInOpen(Duration.ofSeconds(35));
    }

    private static void fail(CircuitBreakerPolicy breaker, long token) {
        assertThat(token).isNotNegative();
        breaker.onFailure(token, breaker.startTimer(), FAILURE);
    }

    /** Asserts that the breaker stays open for {@code seconds}, then lets one probe through, and returns its token. */
    private long openFor(CircuitBreakerPolicy breaker, long seconds) {
        now.addAndGet(seconds * SECOND - 1);
        assertThat(breaker.acquire()).as("still open just before %ss", seconds).isEqualTo(CircuitBreakerPolicy.REJECTED);
        now.addAndGet(1);
        long probe = breaker.acquire();
        assertThat(probe).as("a probe after %ss", seconds).isNotNegative();
        return probe;
    }

    @Test
    void eachOpeningFromHalfOpenWaitsLongerUpToTheLimit() {
        CircuitBreakerPolicy breaker = breaker(growing());
        fail(breaker, breaker.acquire());

        fail(breaker, openFor(breaker, 10));
        fail(breaker, openFor(breaker, 20));
        fail(breaker, openFor(breaker, 35)); // 40 s, capped
        long probe = openFor(breaker, 35);
        breaker.onSuccess(probe, breaker.startTimer());

        assertThat(breaker.state()).isEqualTo(CircuitBreakerState.CLOSED);
    }

    @Test
    void closingBringsTheWaitBackToWaitInOpen() {
        CircuitBreakerPolicy breaker = breaker(growing());
        fail(breaker, breaker.acquire());
        fail(breaker, openFor(breaker, 10));
        long probe = openFor(breaker, 20);
        breaker.onSuccess(probe, breaker.startTimer()); // closed

        fail(breaker, breaker.acquire()); // opens from closed
        openFor(breaker, 10);
    }

    @Test
    void resetBringsTheWaitBackToWaitInOpen() {
        CircuitBreakerPolicy breaker = breaker(growing());
        fail(breaker, breaker.acquire());
        fail(breaker, openFor(breaker, 10)); // the next wait would be 20 s
        breaker.reset();

        fail(breaker, breaker.acquire());
        openFor(breaker, 10);
    }

    @Test
    void probesThatTakeTooLongAlsoMakeTheNextWaitLonger() {
        CircuitBreakerPolicy breaker = breaker(growing().maxWaitInHalfOpen(Duration.ofSeconds(5)));
        fail(breaker, breaker.acquire());
        openFor(breaker, 10); // a probe that never completes

        now.addAndGet(5 * SECOND);
        assertThat(breaker.acquire()).isEqualTo(CircuitBreakerPolicy.REJECTED); // half-open timed out: open again
        assertThat(breaker.state()).isEqualTo(CircuitBreakerState.OPEN);
        openFor(breaker, 20);
    }

    @Test
    void theDefaultMultiplierKeepsTheWaitFixed() {
        CircuitBreakerPolicy breaker = breaker(growing().waitInOpenMultiplier(1).maxWaitInOpen(Duration.ZERO));
        fail(breaker, breaker.acquire());

        fail(breaker, openFor(breaker, 10));
        fail(breaker, openFor(breaker, 10));
        openFor(breaker, 10);
    }

    @Test
    void withoutALimitAWaitThatWouldOverflowStaysAtTheLongestOne() {
        Duration century = Duration.ofDays(36_500); // about 3.2e18 ns: ten times that overflows a long
        CircuitBreakerPolicy breaker = breaker(growing().waitInOpen(century).waitInOpenMultiplier(10)
                .maxWaitInOpen(Duration.ZERO));
        fail(breaker, breaker.acquire());
        now.addAndGet(century.toNanos());
        fail(breaker, breaker.acquire()); // opens again, for Long.MAX_VALUE ns

        now.addAndGet(century.toNanos());
        assertThat(breaker.acquire()).isEqualTo(CircuitBreakerPolicy.REJECTED); // not a negative, already-over wait
    }

    @Test
    void theConfigurationChecksTheValues() {
        assertThatThrownBy(() -> growing().waitInOpenMultiplier(0.5).build())
                .hasMessageContaining("waitInOpenMultiplier must be a finite number >= 1, was 0.5");
        assertThatThrownBy(() -> growing().waitInOpenMultiplier(Double.NaN).build())
                .hasMessageContaining("waitInOpenMultiplier must be a finite number >= 1");
        assertThatThrownBy(() -> growing().waitInOpenMultiplier(Double.POSITIVE_INFINITY).build())
                .hasMessageContaining("waitInOpenMultiplier must be a finite number >= 1");
        assertThatThrownBy(() -> growing().maxWaitInOpen(Duration.ofSeconds(5)).build())
                .hasMessageContaining("maxWaitInOpen (PT5S) must not be shorter than waitInOpen (PT10S)");
        assertThatThrownBy(() -> growing().maxWaitInOpen(Duration.ofSeconds(-1)).build())
                .hasMessageContaining("maxWaitInOpen must not be negative");
        assertThat(growing().maxWaitInOpen(Duration.ZERO).build().maxWaitInOpen()).isZero();
        assertThat(growing().maxWaitInOpen(Duration.ofSeconds(10)).build().maxWaitInOpen()).hasSeconds(10);
        assertThat(CircuitBreakerConfig.DEFAULTS.waitInOpenMultiplier()).isOne();
        assertThat(CircuitBreakerConfig.DEFAULTS.maxWaitInOpen()).isZero();
    }
}
