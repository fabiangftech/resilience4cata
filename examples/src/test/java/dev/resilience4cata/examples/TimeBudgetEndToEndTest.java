package dev.resilience4cata.examples;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.resilience4cata.CallTimeoutException;
import dev.resilience4cata.PolicyConfig;
import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.Resilient;
import dev.resilience4cata.RetryConfig;
import dev.resilience4cata.TimeoutConfig;
import dev.resilience4cata.generated.WorstCase;
import dev.resilience4cata.testkit.ManualClock;
import dev.resilience4cata.testkit.ResilienceTesting;
import java.time.Duration;
import java.util.List;
import java.util.SplittableRandom;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * {@code @TimeBudget} at run time: the generated constructor checks the worst case again with the configured
 * values, and a call never takes longer than that worst case.
 */
class TimeBudgetEndToEndTest {

    private static final String SEARCH = TimeBudgetClient.class.getName() + "#search(java.lang.String)";
    private static final String PER_ATTEMPT = TimeBudgetClient.class.getName() + "#perAttempt()";
    private static final int SEEDS = 400;

    private final ManualClock clock = new ManualClock();

    @AfterEach
    void clearInterrupt() {
        Thread.interrupted();
    }

    /** Hangs each attempt until the timeout interrupts it, on the manual clock. */
    private TimeBudgetClient hanging(Duration attempt) {
        return new TimeBudgetClient() {
            @Override
            public String search(String query) {
                return hang(attempt);
            }

            @Override
            public String report() {
                return hang(attempt);
            }

            @Override
            public String perAttempt() {
                return hang(attempt);
            }
        };
    }

    private String hang(Duration duration) {
        try {
            clock.sleep(duration);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt(); // as well-behaved code does: an interrupt is not retried
            throw new IllegalStateException("interrupted", e);
        }
        return "late";
    }

    @Test
    void theConfiguredValuesWithinTheBudgetCreateTheInstance() {
        TimeBudgetClient client = Resilient.of(TimeBudgetClient.class, hanging(Duration.ofSeconds(1)),
                ResilienceTesting.registry(clock).build());

        assertThatThrownBy(() -> client.search("java")).isInstanceOf(CallTimeoutException.class);
        assertThat(clock.elapsed()).isEqualTo(Duration.ofMillis(3_600)); // 3 × 1s + 200ms + 400ms: the worst case
    }

    @Test
    void configuredValuesAboveTheBudgetFailTheCreationWithTheSum() {
        ResilienceRegistry registry = ResilienceTesting.registry(clock)
                .retryInstance(SEARCH, retry -> retry.maxAttempts(4))
                .build();

        assertThatThrownBy(() -> Resilient.of(TimeBudgetClient.class, hanging(Duration.ofSeconds(1)), registry))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("""
                        [R4C-REG-010] %s has @TimeBudget("4s"), but with its policies as configured a call can take 5.4s:
                          the method: no bound of its own
                          Timeout: at most 1s = 1s
                          Retry: 4 attempts × 1s + waits 200ms + 400ms + 800ms = 5.4s
                        Lower the policies' values (attempts, delays, timeouts, waits) in the annotations or in the \
                        configuration, or raise the budget.""".formatted(SEARCH));
    }

    @Test
    void aDisabledTimeoutFailsTheCreation() {
        ResilienceRegistry registry = ResilienceTesting.registry(clock)
                .timeoutInstance(SEARCH, timeout -> timeout.enabled(false))
                .build();

        assertThatThrownBy(() -> Resilient.of(TimeBudgetClient.class, hanging(Duration.ofSeconds(1)), registry))
                .hasMessageStartingWith("[R4C-REG-010] " + SEARCH + " has @TimeBudget(\"4s\"), but with its policies as"
                        + " configured nothing bounds a call:")
                .hasMessageContaining("Timeout: disabled, adds nothing");
    }

    @Test
    void aTimeoutAroundTheRetryEndsTheCallAtItsDeadline() {
        TimeBudgetClient client = Resilient.of(TimeBudgetClient.class, hanging(Duration.ofSeconds(2)),
                ResilienceTesting.registry(clock).build());

        assertThatThrownBy(client::report).isInstanceOf(CallTimeoutException.class);
        assertThat(clock.elapsed()).isEqualTo(Duration.ofSeconds(2));
    }

    /**
     * Random retries and timeouts: a call, whose attempts each hang until the timeout or fail sooner, never takes
     * longer than the worst case, and takes exactly that long when every attempt hangs, nothing shortens the waits
     * (no jitter) and no {@code maxDuration} cuts the retry short. Replay a seed with {@code -Ptest.seed=<n>}.
     */
    @Test
    void aCallNeverTakesLongerThanTheWorstCase() {
        String only = System.getProperty("test.seed");
        int exact = 0;
        if (only != null && !only.isBlank()) {
            exact += run(Long.parseLong(only.trim()));
        } else {
            for (long seed = 0; seed < SEEDS; seed++) {
                exact += run(seed);
            }
            assertThat(exact).as("calls that reached the worst case exactly").isGreaterThan(SEEDS / 20);
        }
    }

    /** One seed; 1 if the call had to reach the worst case exactly. */
    private int run(long seed) {
        SplittableRandom random = new SplittableRandom(seed);
        ManualClock seedClock = new ManualClock();
        Duration timeout = Duration.ofMillis(random.nextInt(1, 2_000));
        RetryConfig.Jitter jitter = RetryConfig.Jitter.values()[random.nextInt(3)];
        Duration maxDuration = random.nextBoolean() ? Duration.ZERO : Duration.ofMillis(random.nextInt(1, 5_000));
        int delay = random.nextInt(0, 500);
        Consumer<RetryConfig.Builder> retry = r -> r
                .maxAttempts(random.nextInt(1, 7))
                .delay(Duration.ofMillis(delay))
                .backoff(random.nextBoolean() ? RetryConfig.Backoff.FIXED : RetryConfig.Backoff.EXPONENTIAL)
                .multiplier(1 + random.nextInt(0, 30) / 10.0)
                .maxDelay(Duration.ofMillis(random.nextInt(Math.max(delay, 1), 3_000)))
                .jitter(jitter)
                .maxDuration(maxDuration);
        RetryConfig.Builder retryConfig = RetryConfig.builder();
        retry.accept(retryConfig);
        RetryConfig retried = retryConfig.build();
        List<PolicyConfig> layers = List.of(retried, TimeoutConfig.builder().timeout(timeout).build());
        WorstCase worst = WorstCase.of(layers);
        int hangPercent = random.nextInt(50, 101);
        AtomicBoolean allHung = new AtomicBoolean(true);
        SplittableRandom attempts = random.split();

        ResilienceRegistry registry = ResilienceTesting.registry(seedClock, seed)
                .retryInstance(PER_ATTEMPT, r -> r.maxAttempts(retried.maxAttempts()).delay(retried.delay())
                        .backoff(retried.backoff()).multiplier(retried.multiplier()).maxDelay(retried.maxDelay())
                        .jitter(retried.jitter()).maxDuration(retried.maxDuration()))
                .timeoutInstance(PER_ATTEMPT, t -> t.timeout(timeout))
                .build();
        TimeBudgetClient client = Resilient.of(TimeBudgetClient.class, new TimeBudgetClient() {
            @Override
            public String search(String query) {
                throw new UnsupportedOperationException();
            }

            @Override
            public String report() {
                throw new UnsupportedOperationException();
            }

            @Override
            public String perAttempt() {
                boolean hangs = attempts.nextInt(100) < hangPercent;
                Duration sleep = hangs ? timeout : Duration.ofNanos(attempts.nextLong(timeout.toNanos()));
                allHung.compareAndSet(true, hangs);
                try {
                    seedClock.sleep(sleep);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("interrupted", e);
                }
                throw new IllegalStateException("failed after " + sleep);
            }
        }, registry);

        String setup = "seed " + seed + " (replay with -Ptest.seed=" + seed + "): " + retried + ", timeout " + timeout
                + ", worst case " + worst;
        assertThatThrownBy(client::perAttempt).as(setup).isInstanceOf(RuntimeException.class);
        Thread.interrupted();
        long elapsed = seedClock.elapsed().toNanos();
        assertThat(elapsed).as(setup).isLessThanOrEqualTo(worst.nanos());
        if (allHung.get() && jitter == RetryConfig.Jitter.NONE && maxDuration.isZero()) {
            assertThat(elapsed).as(setup).isEqualTo(worst.nanos());
            return 1;
        }
        return 0;
    }
}
