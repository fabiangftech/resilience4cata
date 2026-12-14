package dev.resilience4cata.examples.docs.adaptivelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.resilience4cata.AdaptiveLimitConfig;
import dev.resilience4cata.AdaptiveLimitFullException;
import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.Resilient;
import dev.resilience4cata.testkit.ManualClock;
import dev.resilience4cata.testkit.ResilienceTesting;
import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/** The "From simple to complete" steps of {@code docs/en/policies/adaptive-limit.md}. */
class AdaptiveLimitStepsTest {

    private final ManualClock clock = new ManualClock();
    private final ResilienceRegistry registry = ResilienceTesting.registry(clock).build();
    private final AtomicInteger calls = new AtomicInteger();

    @Test
    void step1TheDefaultsStartAt20() {
        AtomicReference<StockLookup> self = new AtomicReference<>();
        AtomicReference<Throwable> rejected = new AtomicReference<>();
        self.set(Resilient.of(StockLookup.class, sku -> {
            int depth = calls.incrementAndGet();
            if (depth <= 20) {
                try {
                    self.get().stock(sku);   // one more call while this one still holds its slot
                } catch (AdaptiveLimitFullException e) {
                    rejected.set(e);
                }
            }
            return depth;
        }, registry));

        self.get().stock("sku-1");
        assertThat(calls).hasValue(20);   // 20 calls ran at once; the 21st was rejected at once
        assertThat(rejected.get()).isInstanceOf(AdaptiveLimitFullException.class);

        AdaptiveLimitConfig config = registry.adaptiveLimit("stock").config();
        assertThat(config.algorithm()).isEqualTo(AdaptiveLimitConfig.Algorithm.GRADIENT2);
        assertThat(config.minLimit()).isEqualTo(1);
        assertThat(config.maxLimit()).isEqualTo(200);
        assertThat(config.window()).isEqualTo(Duration.ofSeconds(1));
    }

    @Test
    void step2TheTunedValues() {
        Resilient.of(PricingClient.class, sku -> 100L, registry).price("sku-1");
        AdaptiveLimitConfig config = registry.adaptiveLimit("pricing").config();
        assertThat(config.algorithm()).isEqualTo(AdaptiveLimitConfig.Algorithm.AIMD);
        assertThat(config.initialLimit()).isEqualTo(8);
        assertThat(config.minLimit()).isEqualTo(2);
        assertThat(config.maxLimit()).isEqualTo(50);
        assertThat(config.window()).isEqualTo(Duration.ofSeconds(2));
        assertThat(config.ignoreOn()).containsExactly(IllegalArgumentException.class);
        assertThat(registry.adaptiveLimit("pricing").limit()).isEqualTo(8);
    }

    @Test
    void step3TheRetryRetriesIoErrorsButNotTheLimitsRejection() throws IOException {
        GeoClient flaky = Resilient.of(GeoClient.class, address -> {
            if (calls.incrementAndGet() < 3) {
                throw new IOException("connection reset");
            }
            return "-33.45,-70.66";
        }, registry);
        assertThat(flaky.locate("Plaza de Armas")).isEqualTo("-33.45,-70.66");
        assertThat(calls).hasValue(3);

        ResilienceRegistry oneAtATime = ResilienceTesting.registry(clock)
                .adaptiveLimitInstance("geo", a -> a.initialLimit(1)).build();
        AtomicReference<GeoClient> self = new AtomicReference<>();
        AtomicInteger inner = new AtomicInteger();
        AtomicReference<Throwable> rejected = new AtomicReference<>();
        self.set(Resilient.of(GeoClient.class, address -> {
            if (address.equals("outer")) {
                try {
                    self.get().locate("inner");
                } catch (AdaptiveLimitFullException e) {
                    rejected.set(e);
                }
            } else {
                inner.incrementAndGet();
            }
            return address;
        }, oneAtATime));
        Duration before = clock.elapsed();
        self.get().locate("outer");
        assertThat(rejected.get()).isInstanceOf(AdaptiveLimitFullException.class);
        assertThat(inner).hasValue(0);                        // rejected, and not retried
        assertThat(clock.elapsed()).isEqualTo(before);        // no wait for the retry's delay
    }
}
