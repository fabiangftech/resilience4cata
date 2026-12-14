package dev.resilience4cata.examples.docs.timeout;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.resilience4cata.CallTimeoutException;
import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.Resilient;
import dev.resilience4cata.testkit.ManualClock;
import dev.resilience4cata.testkit.ResilienceTesting;
import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** The "From simple to complete" steps of {@code docs/en/policies/timeout.md}. */
class TimeoutStepsTest {

    private final ManualClock clock = new ManualClock();
    private final AtomicInteger calls = new AtomicInteger();

    @AfterEach
    void clearInterrupt() {
        Thread.interrupted();
    }

    private void sleep(Duration duration) {
        try {
            clock.sleep(duration);
        } catch (InterruptedException e) {
            throw new IllegalStateException("interrupted", e);
        }
    }

    @Test
    void step1TheDefaultIsOneSecond() {
        ResilienceRegistry registry = ResilienceTesting.registry(clock).build();
        PingApi fast = Resilient.of(PingApi.class, () -> {
            sleep(Duration.ofMillis(900));
            return true;
        }, registry);
        assertThat(fast.ping()).isTrue();

        PingApi slow = Resilient.of(PingApi.class, () -> {
            sleep(Duration.ofSeconds(5));
            return true;
        }, ResilienceTesting.registry(clock).build());
        assertThatThrownBy(slow::ping).isInstanceOf(CallTimeoutException.class)
                .satisfies(e -> assertThat(((CallTimeoutException) e).timeout()).isEqualTo(Duration.ofSeconds(1)));
    }

    @Test
    void step2TheDurationComesFromTheNamedConfig() {
        ResilienceRegistry registry = ResilienceTesting.registry(clock)
                .timeout("exports", t -> t.timeout(Duration.ofSeconds(30)))
                .build();
        ExportApi exports = Resilient.of(ExportApi.class, id -> {
            sleep(Duration.ofSeconds(calls.incrementAndGet() == 1 ? 20 : 40));
            return "export " + id;
        }, registry);

        assertThat(exports.export("e-1")).isEqualTo("export e-1");   // 20 s: within the 30 s of "exports"
        assertThatThrownBy(() -> exports.export("e-2")).isInstanceOf(CallTimeoutException.class)
                .satisfies(e -> assertThat(((CallTimeoutException) e).timeout()).isEqualTo(Duration.ofSeconds(30)));
    }

    @Test
    void step3IoErrorsAreRetriedTimeoutsGoToTheFallback() throws IOException {
        ResilienceRegistry registry = ResilienceTesting.registry(clock).build();
        RenderApi flaky = Resilient.of(RenderApi.class, id -> {
            if (calls.incrementAndGet() < 3) {
                throw new IOException("connection reset");
            }
            return "report " + id;
        }, registry);
        assertThat(flaky.render("r-1")).isEqualTo("report r-1");
        assertThat(calls).hasValue(3);   // the I/O errors were retried

        calls.set(0);
        RenderApi slow = Resilient.of(RenderApi.class, id -> {
            calls.incrementAndGet();
            sleep(Duration.ofSeconds(10));
            return "report " + id;
        }, ResilienceTesting.registry(clock).build());
        assertThat(slow.render("r-2")).isEqualTo("report r-2 will be emailed when ready");
        assertThat(calls).hasValue(1);   // the timeout was not retried

        calls.set(0);
        RenderApi broken = Resilient.of(RenderApi.class, id -> {
            calls.incrementAndGet();
            throw new IOException("disk full");
        }, ResilienceTesting.registry(clock).build());
        assertThatThrownBy(() -> broken.render("r-3")).isInstanceOf(IOException.class);   // no overload takes it
        assertThat(calls).hasValue(3);
    }
}
