package dev.resilience4cata;

import static org.assertj.core.api.Assertions.assertThat;

import dev.resilience4cata.generated.AdaptiveLimitPolicy;
import dev.resilience4cata.generated.Elements;
import dev.resilience4cata.generated.PolicyEnvironment;
import java.time.Duration;
import org.junit.jupiter.api.Test;

class AdaptiveLimitStreamSampleTest {

    @Test
    void anEmptyStreamEndingDuringSubscriptionContributesALatencySample() {
        ManualTestTicker clock = new ManualTestTicker();
        Duration window = Duration.ofSeconds(1);
        AdaptiveLimitPolicy policy = new AdaptiveLimitPolicy("test",
                AdaptiveLimitConfig.builder().initialLimit(1).minLimit(1)
                        .window(window).minWindowSamples(1).build(),
                PolicyEnvironment.of(clock, null));

        Elements noElements = (listener, everyElement) -> {};
        var result = policy.executeStreamAsync(() -> {
            clock.advance(window);
            return Elements.ended();
        }, noElements);

        assertThat(result).isCompletedWithValue(null);
        assertThat(policy.concurrentCalls()).isZero();
        assertThat(policy.snapshot().windowLatency()).isEqualTo(window);
    }
}
