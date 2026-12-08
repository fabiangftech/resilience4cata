package dev.resilience4cata.generated;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.resilience4cata.AdaptiveLimitConfig;
import dev.resilience4cata.BulkheadConfig;
import dev.resilience4cata.CircuitBreakerConfig;
import dev.resilience4cata.HedgeConfig;
import dev.resilience4cata.RateLimiterConfig;
import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.RetryConfig;
import dev.resilience4cata.TimeoutConfig;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The worst-case arithmetic of {@code @TimeBudget}, layer by layer. That a real call never takes longer is checked
 * against generated code on a manual clock by the examples' {@code TimeBudgetEndToEndTest}.
 */
class WorstCaseTest {

    private static final long MS = 1_000_000L;
    private static final long S = 1_000_000_000L;

    private static TimeoutConfig timeout(long nanos) {
        return TimeoutConfig.builder().timeout(Duration.ofNanos(nanos)).build();
    }

    @Test
    void aMethodAloneHasNoBound() {
        WorstCase worst = WorstCase.of(List.of());

        assertThat(worst.bounded()).isFalse();
        assertThat(worst.nanos()).isEqualTo(WorstCase.UNBOUNDED);
        assertThat(worst.explain()).isEqualTo("  the method: no bound of its own");
        assertThat(worst).hasToString("no bound\n  the method: no bound of its own");
    }

    @Test
    void aTimeoutBoundsEverythingInsideIt() {
        BulkheadConfig waiting = BulkheadConfig.builder().maxWait(Duration.ofMillis(300)).build();

        assertThat(WorstCase.of(List.of(timeout(S), waiting)).nanos()).isEqualTo(S);
        assertThat(WorstCase.of(List.of(waiting, timeout(S))).nanos()).isEqualTo(S + 300 * MS);
    }

    @Test
    void anInnerTimeoutShorterThanAnOuterOneWins() {
        assertThat(WorstCase.of(List.of(timeout(2 * S), timeout(S))).nanos()).isEqualTo(S);
    }

    @Test
    void aRateLimiterAndABulkheadAddTheirWaitsOnlyWhenTheyWait() {
        RateLimiterConfig limiter = RateLimiterConfig.builder().maxWait(Duration.ofMillis(250)).build();
        BulkheadConfig bulkhead = BulkheadConfig.builder().build(); // maxWait 0: rejects at once

        WorstCase worst = WorstCase.of(List.of(limiter, bulkhead, timeout(S)));

        assertThat(worst.nanos()).isEqualTo(S + 250 * MS);
        assertThat(worst.explain()).isEqualTo("""
                  the method: no bound of its own
                  Timeout: at most 1s = 1s
                  Bulkhead: no wait for a slot, adds nothing
                  RateLimiter: waits up to 250ms for a permit + 1s = 1.25s
                """.stripTrailing());
    }

    @Test
    void aCircuitBreakerAndAnAdaptiveLimitAddNothing() {
        WorstCase worst = WorstCase.of(List.of(CircuitBreakerConfig.builder().build(),
                AdaptiveLimitConfig.builder().build(), timeout(S)));

        assertThat(worst.nanos()).isEqualTo(S);
        assertThat(worst.explain()).contains("CircuitBreaker: rejects at once, adds nothing",
                "AdaptiveLimit: rejects at once, adds nothing");
    }

    @Test
    void aDisabledLayerAddsNothingAndADisabledTimeoutBoundsNothing() {
        TimeoutConfig off = TimeoutConfig.builder().timeout(Duration.ofSeconds(1)).enabled(false).build();
        RetryConfig retryOff = RetryConfig.builder().maxAttempts(9).enabled(false).build();

        assertThat(WorstCase.of(List.of(off)).bounded()).isFalse();
        assertThat(WorstCase.of(List.of(retryOff, timeout(S))).nanos()).isEqualTo(S);
        assertThat(WorstCase.of(List.of(retryOff, timeout(S))).explain()).contains("Retry: disabled, adds nothing");
    }

    @Test
    void anExponentialRetryWaitsItsBackoffBeforeJitterUpToMaxDelay() {
        RetryConfig retry = RetryConfig.builder().maxAttempts(5).delay(Duration.ofMillis(100))
                .backoff(RetryConfig.Backoff.EXPONENTIAL).multiplier(3).maxDelay(Duration.ofMillis(1_000)).build();

        WorstCase worst = WorstCase.of(List.of(retry, timeout(S)));

        // 5 × 1s + 100ms + 300ms + 900ms + 1s (capped)
        assertThat(worst.nanos()).isEqualTo(5 * S + 2_300 * MS);
        assertThat(worst.explain()).endsWith("Retry: 5 attempts × 1s + waits 100ms + 300ms + 900ms + 1s = 7.3s");
    }

    @Test
    void aFixedRetryWaitsItsDelayEachTime() {
        RetryConfig retry = RetryConfig.builder().maxAttempts(3).delay(Duration.ofMillis(250))
                .backoff(RetryConfig.Backoff.FIXED).multiplier(5).build();

        assertThat(WorstCase.of(List.of(retry, timeout(S))).nanos()).isEqualTo(3 * S + 500 * MS);
    }

    @Test
    void oneAttemptHasNoWait() {
        RetryConfig retry = RetryConfig.builder().maxAttempts(1).build();

        WorstCase worst = WorstCase.of(List.of(retry, timeout(S)));

        assertThat(worst.nanos()).isEqualTo(S);
        assertThat(worst.explain()).endsWith("Retry: 1 attempt × 1s = 1s");
    }

    @Test
    void manyWaitsAreSummedAfterTheFirstFive() {
        RetryConfig retry = RetryConfig.builder().maxAttempts(10).delay(Duration.ofMillis(100))
                .backoff(RetryConfig.Backoff.FIXED).build();

        assertThat(WorstCase.of(List.of(retry, timeout(S))).explain()).endsWith("Retry: 10 attempts × 1s + waits 100ms"
                + " + 100ms + 100ms + 100ms + 100ms + … (9 waits, 900ms in all) = 10.9s");
    }

    @Test
    void fiveWaitsAreAllListed() {
        RetryConfig retry = RetryConfig.builder().maxAttempts(6).delay(Duration.ofMillis(100))
                .backoff(RetryConfig.Backoff.FIXED).build();

        assertThat(WorstCase.of(List.of(retry, timeout(S))).explain()).endsWith("Retry: 6 attempts × 1s + waits 100ms"
                + " + 100ms + 100ms + 100ms + 100ms = 6.5s");
    }

    @Test
    void aRetryWithoutDelaysIsItsAttempts() {
        RetryConfig retry = RetryConfig.builder().maxAttempts(3).delay(Duration.ZERO)
                .backoff(RetryConfig.Backoff.FIXED).build();

        assertThat(WorstCase.of(List.of(retry, timeout(S))).nanos()).isEqualTo(3 * S);
    }

    @Test
    void maxDurationThatCapsTheRetryAtItsOwnLengthIsNotMentioned() {
        RetryConfig retry = RetryConfig.builder().maxAttempts(2).delay(Duration.ofMillis(200))
                .backoff(RetryConfig.Backoff.FIXED).maxDuration(Duration.ofMillis(1_200)).build();

        WorstCase worst = WorstCase.of(List.of(retry, timeout(S)));

        assertThat(worst.nanos()).isEqualTo(2_200 * MS);
        assertThat(worst.explain()).doesNotContain("maxDuration");
    }

    @Test
    void maxDurationCapsTheRetryAtItPlusOneAttempt() {
        RetryConfig retry = RetryConfig.builder().maxAttempts(5).maxDuration(Duration.ofSeconds(2)).build();

        WorstCase worst = WorstCase.of(List.of(retry, timeout(S)));

        assertThat(worst.nanos()).isEqualTo(3 * S);
        assertThat(worst.explain()).endsWith("; maxDuration 2s + one attempt = 3s");
    }

    @Test
    void maxDurationAboveTheRetryChangesNothing() {
        RetryConfig retry = RetryConfig.builder().maxAttempts(2).maxDuration(Duration.ofMinutes(1)).build();

        WorstCase worst = WorstCase.of(List.of(retry, timeout(S)));

        assertThat(worst.nanos()).isEqualTo(2 * S + 200 * MS);
        assertThat(worst.explain()).doesNotContain("maxDuration");
    }

    @Test
    void maxDurationDoesNotBoundAnUnboundedAttempt() {
        RetryConfig retry = RetryConfig.builder().maxDuration(Duration.ofSeconds(2)).build();

        assertThat(WorstCase.of(List.of(retry)).bounded()).isFalse();
    }

    @Test
    void aHedgeStartsItsLastAttemptAfterTheDelays() {
        HedgeConfig hedge = HedgeConfig.builder().maxAttempts(3).delay(Duration.ofMillis(200)).build();

        WorstCase worst = WorstCase.of(List.of(hedge, timeout(S)));

        assertThat(worst.nanos()).isEqualTo(S + 400 * MS);
        assertThat(worst.explain()).endsWith("Hedge: the last of 3 attempts starts after 2 × 200ms + 1s = 1.4s");
    }

    @Test
    void aHedgeWithoutDelayStartsEveryAttemptAtOnce() {
        HedgeConfig hedge = HedgeConfig.builder().maxAttempts(3).delay(Duration.ZERO).build();

        assertThat(WorstCase.of(List.of(hedge, timeout(S))).nanos()).isEqualTo(S);
    }

    @Test
    void productsThatOverflowHaveNoBound() {
        HedgeConfig hedge = HedgeConfig.builder().maxAttempts(3).delay(Duration.ofNanos(1L << 62)).build();

        // 2 × 2^62 fits in the high word as zero but wraps the low one to a negative number
        assertThat(WorstCase.of(List.of(hedge, timeout(S))).bounded()).isFalse();
        assertThat(WorstCase.of(List.of(RetryConfig.builder().maxAttempts(3).build())).bounded()).isFalse();
    }

    @Test
    void sumsThatOverflowHaveNoBound() {
        RetryConfig retry = RetryConfig.builder().maxAttempts(Integer.MAX_VALUE).delay(Duration.ofDays(365))
                .backoff(RetryConfig.Backoff.FIXED).maxDelay(Duration.ofDays(365)).build();

        assertThat(WorstCase.of(List.of(retry, timeout(S))).bounded()).isFalse();
        assertThat(WorstCase.of(List.of(BulkheadConfig.builder().maxWait(Duration.ofDays(365)).build(),
                timeout(Long.MAX_VALUE - 1))).bounded()).isFalse();
    }

    @Test
    void durationsReadWell() {
        assertThat(WorstCase.format(0)).isEqualTo("0ns");
        assertThat(WorstCase.format(999)).isEqualTo("999ns");
        assertThat(WorstCase.format(1_000)).isEqualTo("1us");
        assertThat(WorstCase.format(1_500)).isEqualTo("1.5us");
        assertThat(WorstCase.format(MS)).isEqualTo("1ms");
        assertThat(WorstCase.format(200 * MS)).isEqualTo("200ms");
        assertThat(WorstCase.format(9_400 * MS)).isEqualTo("9.4s");
        assertThat(WorstCase.format(120 * S)).isEqualTo("120s");
        assertThat(WorstCase.format(WorstCase.UNBOUNDED)).isEqualTo("no bound");
    }

    @Test
    void checkPassesWithinTheBudgetAndOnIt() {
        ResilienceRegistry registry = ResilienceRegistry.builder().build();
        TimeoutPolicy timeout = Policies.timeout(registry, "A#m()", "", "", t -> t.timeout(Duration.ofSeconds(1)), false);

        WorstCase.check("A#m()", S, timeout);
        WorstCase.check("A#m()", 2 * S, timeout);
        assertThatThrownBy(() -> WorstCase.check("A#m()", S - 1, timeout))
                .hasMessage("""
                        [R4C-REG-010] A#m() has @TimeBudget("999.999999ms"), but with its policies as configured a call \
                        can take 1s:
                          the method: no bound of its own
                          Timeout: at most 1s = 1s
                        Lower the policies' values (attempts, delays, timeouts, waits) in the annotations or in the \
                        configuration, or raise the budget.""");
    }

    @Test
    void checkReadsEveryPolicy() {
        ResilienceRegistry registry = ResilienceRegistry.builder().build();

        WorstCase.check("A#m()", 2 * S,
                Policies.retry(registry, "A#m()", "", "", r -> r.maxAttempts(1), false),
                Policies.circuitBreaker(registry, "A#m()", "", "", null, false),
                Policies.rateLimiter(registry, "A#m()", "", "", null, false),
                Policies.adaptiveLimit(registry, "A#m()", "", "", null, false),
                Policies.timeout(registry, "A#m()", "", "", null, false),
                Policies.bulkhead(registry, "A#m()", "", "", null, false));
        WorstCase.check("B#m()", 3 * S, Policies.hedge(registry, "B#m()", "", "", null, false),
                Policies.timeout(registry, "B#m()", "", "", null, false));
        assertThatThrownBy(() -> WorstCase.check("C#m()", S, "not a policy"))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("not a policy: java.lang.String");
    }
}
