package dev.resilience4cata.examples.docs.fallback;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.Resilient;
import dev.resilience4cata.testkit.ManualClock;
import dev.resilience4cata.testkit.ResilienceTesting;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** The "From simple to complete" steps of {@code docs/en/policies/fallback.md}. */
class FallbackStepsTest {

    private final ManualClock clock = new ManualClock();
    private final ResilienceRegistry registry = ResilienceTesting.registry(clock).build();
    private final AtomicInteger calls = new AtomicInteger();

    @AfterEach
    void clearInterrupt() {
        Thread.interrupted();
    }

    @Test
    void step1WithNoExceptionParameterItAnswersEveryFailure() {
        RecommendationApi failing = Resilient.of(RecommendationApi.class, id -> {
            throw new IllegalStateException("recommender down");
        }, registry);
        assertThat(failing.recommendations("c-1")).isEmpty();

        RecommendationApi broken = Resilient.of(RecommendationApi.class, id -> {
            throw new AssertionError("a bug");
        }, ResilienceTesting.registry(clock).build());
        assertThat(broken.recommendations("c-1")).isEmpty();   // Errors too
    }

    @Test
    void step2OnlyRuntimeExceptionsThatAreNotSkipped() {
        assertThat(Resilient.of(ProfileApi.class, id -> {
            throw new IllegalStateException("profile service down");
        }, registry).profile("u-1")).isEqualTo("guest");

        ProfileApi badInput = Resilient.of(ProfileApi.class, id -> {
            throw new IllegalArgumentException("no such user");
        }, ResilienceTesting.registry(clock).build());
        assertThatThrownBy(() -> badInput.profile("?")).isInstanceOf(IllegalArgumentException.class);   // skipOn wins

        ProfileApi bug = Resilient.of(ProfileApi.class, id -> {
            throw new AssertionError("a bug");
        }, ResilienceTesting.registry(clock).build());
        assertThatThrownBy(() -> bug.profile("u-1")).isInstanceOf(AssertionError.class);   // not a RuntimeException
    }

    @Test
    void step3TimeoutsAfterTheRetriesGetOneAnswer() {
        FxRatesApi rates = Resilient.of(FxRatesApi.class, currency -> {
            calls.incrementAndGet();
            try {
                clock.sleep(Duration.ofSeconds(1));   // slower than the 300 ms timeout
            } catch (InterruptedException e) {
                throw new IllegalStateException("interrupted", e);
            }
            return "1 EUR = 1.08 USD";
        }, registry);

        assertThat(rates.rates("EUR")).isEqualTo("rates delayed, showing the last published ones");
        assertThat(calls).hasValue(2);   // after both attempts timed out
    }

    @Test
    void step3AnOpenBreakerGetsTheOtherAnswer() {
        FxRatesApi rates = Resilient.of(FxRatesApi.class, currency -> {
            calls.incrementAndGet();
            return "1 EUR = 1.08 USD";
        }, registry);
        registry.circuitBreaker("fx-rates").forceOpen();

        assertThat(rates.rates("EUR")).isEqualTo("rates paused");
        assertThat(calls).hasValue(0);
    }

    @Test
    void step3AFailureNoOverloadTakesIsRethrown() {
        FxRatesApi rates = Resilient.of(FxRatesApi.class, currency -> {
            calls.incrementAndGet();
            throw new IllegalStateException("bad response");
        }, registry);

        assertThatThrownBy(() -> rates.rates("EUR")).isInstanceOf(IllegalStateException.class);
        assertThat(calls).hasValue(2);   // retried, then rethrown: neither overload takes it
    }
}
