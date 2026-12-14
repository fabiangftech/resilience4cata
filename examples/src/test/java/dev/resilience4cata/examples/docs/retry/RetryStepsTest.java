package dev.resilience4cata.examples.docs.retry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.resilience4cata.CallNotPermittedException;
import dev.resilience4cata.CallTimeoutException;
import dev.resilience4cata.CircuitBreakerState;
import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.Resilient;
import dev.resilience4cata.testkit.ManualClock;
import dev.resilience4cata.testkit.ResilienceTesting;
import java.io.IOException;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** The "From simple to complete" section of {@code docs/en/policies/retry.md}. */
class RetryStepsTest {

    private final ManualClock clock = new ManualClock();
    private final ResilienceRegistry registry = ResilienceTesting.registry(clock).build();
    private final AtomicInteger calls = new AtomicInteger();

    @AfterEach
    void clearInterrupt() {
        Thread.interrupted();
    }

    @Test
    void step1TheDefaultsMakeThreeAttemptsOnAnyException() {
        CurrencyApi rates = Resilient.of(CurrencyApi.class, currency -> {
            if (calls.incrementAndGet() < 3) {
                throw new IllegalStateException("upstream busy");
            }
            return "1.08";
        }, registry);

        assertThat(rates.exchangeRate("EUR")).isEqualTo("1.08");
        assertThat(calls).hasValue(3);
        assertThat(clock.elapsed()).isLessThanOrEqualTo(Duration.ofMillis(600));   // at most 200 ms + 400 ms
    }

    @Test
    void step1ThreeFailuresAreTheEnd() {
        CurrencyApi rates = Resilient.of(CurrencyApi.class, currency -> {
            calls.incrementAndGet();
            throw new IllegalStateException("upstream down");
        }, registry);

        assertThatThrownBy(() -> rates.exchangeRate("EUR")).isInstanceOf(IllegalStateException.class);
        assertThat(calls).hasValue(3);
    }

    @Test
    void step1AnErrorIsNotRetried() {
        CurrencyApi rates = Resilient.of(CurrencyApi.class, currency -> {
            calls.incrementAndGet();
            throw new AssertionError("bug");
        }, registry);

        assertThatThrownBy(() -> rates.exchangeRate("EUR")).isInstanceOf(AssertionError.class);
        assertThat(calls).hasValue(1);
    }

    @Test
    void step2IoErrorsAreRetriedWithinTwoSeconds() {
        LabelApi labels = Resilient.of(LabelApi.class, parcel -> {
            calls.incrementAndGet();
            throw new IOException("connection reset");
        }, registry);

        assertThatThrownBy(() -> labels.label("p-1")).isInstanceOf(IOException.class);
        assertThat(calls.get()).isBetween(2, 6);
        assertThat(clock.elapsed()).isLessThanOrEqualTo(Duration.ofSeconds(2));   // no attempt starts after 2 s
    }

    @Test
    void step2SucceedsAfterTwoIoErrors() throws IOException {
        LabelApi labels = Resilient.of(LabelApi.class, parcel -> {
            if (calls.incrementAndGet() < 3) {
                throw new IOException("connection reset");
            }
            return new byte[] {1};
        }, registry);

        assertThat(labels.label("p-1")).containsExactly(1);
        assertThat(calls).hasValue(3);
    }

    @Test
    void step2AnUnknownHostAndOtherExceptionsFailAtOnce() {
        LabelApi unknownHost = Resilient.of(LabelApi.class, parcel -> {
            calls.incrementAndGet();
            throw new UnknownHostException("labels.example");
        }, registry);
        assertThatThrownBy(() -> unknownHost.label("p-1")).isInstanceOf(UnknownHostException.class);
        assertThat(calls).hasValue(1);   // an IOException, but abortOn wins

        calls.set(0);
        LabelApi bug = Resilient.of(LabelApi.class, parcel -> {
            calls.incrementAndGet();
            throw new IllegalStateException("bad parcel");
        }, ResilienceTesting.registry(clock).build());
        assertThatThrownBy(() -> bug.label("p-1")).isInstanceOf(IllegalStateException.class);
        assertThat(calls).hasValue(1);   // not in retryOn
    }

    @Test
    void step3TimeoutsAreRetriedUntilTheBreakerOpens() {
        RatesApi rates = Resilient.of(RatesApi.class, currency -> {
            calls.incrementAndGet();
            try {
                clock.sleep(Duration.ofSeconds(10));   // the rate service hangs
            } catch (InterruptedException e) {
                throw new IllegalStateException("interrupted", e);
            }
            return "1.08";
        }, registry);

        assertThatThrownBy(() -> rates.rate("EUR")).isInstanceOf(CallTimeoutException.class);
        assertThat(calls).hasValue(3);   // three attempts, each cut at 800 ms

        assertThatThrownBy(() -> rates.rate("EUR")).isInstanceOf(CallNotPermittedException.class);
        assertThat(calls).hasValue(5);   // the fifth timeout opened the breaker, and the retry stopped
        assertThat(registry.circuitBreaker("rates").state()).isEqualTo(CircuitBreakerState.OPEN);

        Duration before = clock.elapsed();
        assertThatThrownBy(() -> rates.rate("EUR")).isInstanceOf(CallNotPermittedException.class);
        assertThat(calls).hasValue(5);
        assertThat(clock.elapsed()).isEqualTo(before);   // fails at once
    }
}
