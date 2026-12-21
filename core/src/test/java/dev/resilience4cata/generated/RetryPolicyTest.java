package dev.resilience4cata.generated;

import static org.assertj.core.api.Assertions.assertThat;

import dev.resilience4cata.CallNotPermittedException;
import dev.resilience4cata.Classifier;
import dev.resilience4cata.RetryConfig;
import dev.resilience4cata.event.EventListener;
import dev.resilience4cata.event.ResilienceEvent;
import dev.resilience4cata.event.RetryEvent;
import dev.resilience4cata.internal.Deadlines;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class RetryPolicyTest {

    private final AtomicLong now = new AtomicLong(1_000);
    private final List<Long> sleeps = new ArrayList<>();

    @AfterEach
    void clearInterrupt() {
        Thread.interrupted();
    }

    private RetryPolicy policy(RetryConfig.Builder builder) {
        return new RetryPolicy(builder.build(), now::get, sleeps::add);
    }

    private static RetryConfig.Builder noJitter() {
        return RetryConfig.builder().jitter(RetryConfig.Jitter.NONE);
    }

    @Test
    void retriesUntilMaxAttempts() {
        RetryPolicy retry = policy(noJitter().maxAttempts(3));
        IOException failure = new IOException("boom");

        assertThat(retry.onFailure(1, failure, retry.start())).isGreaterThanOrEqualTo(0);
        assertThat(retry.onFailure(2, failure, retry.start())).isGreaterThanOrEqualTo(0);
        assertThat(retry.onFailure(3, failure, retry.start())).isEqualTo(RetryPolicy.NO_RETRY);
    }

    @Test
    void exponentialBackoffIsCappedByMaxDelay() {
        RetryPolicy retry = policy(noJitter().maxAttempts(10).delay(Duration.ofMillis(100))
                .multiplier(2).maxDelay(Duration.ofMillis(500)));

        assertThat(retry.baseDelay(1)).isEqualTo(Duration.ofMillis(100).toNanos());
        assertThat(retry.baseDelay(2)).isEqualTo(Duration.ofMillis(200).toNanos());
        assertThat(retry.baseDelay(3)).isEqualTo(Duration.ofMillis(400).toNanos());
        assertThat(retry.baseDelay(4)).isEqualTo(Duration.ofMillis(500).toNanos());
        assertThat(retry.baseDelay(60)).isEqualTo(Duration.ofMillis(500).toNanos());
    }

    @Test
    void fixedBackoffKeepsTheSameDelay() {
        RetryPolicy retry = policy(noJitter().backoff(RetryConfig.Backoff.FIXED).delay(Duration.ofMillis(50)));

        assertThat(retry.baseDelay(1)).isEqualTo(retry.baseDelay(5)).isEqualTo(Duration.ofMillis(50).toNanos());
    }

    @Test
    void fullJitterStaysWithinTheComputedDelay() {
        RetryPolicy retry = policy(RetryConfig.builder().jitter(RetryConfig.Jitter.FULL).maxAttempts(1000)
                .backoff(RetryConfig.Backoff.FIXED).delay(Duration.ofMillis(10)));

        for (int attempt = 1; attempt < 1000; attempt++) {
            assertThat(retry.onFailure(attempt, new IOException(), 0)).isBetween(0L, Duration.ofMillis(10).toNanos());
        }
    }

    @Test
    void everyJitterHandlesTheLongestDelay() {
        Duration longest = Duration.ofNanos(Long.MAX_VALUE);
        for (RetryConfig.Jitter jitter : RetryConfig.Jitter.values()) {
            RetryPolicy retry = policy(RetryConfig.builder().jitter(jitter).maxAttempts(200)
                    .backoff(RetryConfig.Backoff.FIXED).delay(longest).maxDelay(longest));

            for (int attempt = 1; attempt < 200; attempt++) {
                assertThat(retry.onFailure(attempt, new IOException(), retry.start())).as("%s", jitter)
                        .isBetween(jitter == RetryConfig.Jitter.EQUAL ? Long.MAX_VALUE / 2 : 0L, Long.MAX_VALUE);
            }
        }
    }

    @Test
    void aDelayThatWouldOverflowTheElapsedTimeStillRespectsMaxDuration() {
        Duration longest = Duration.ofNanos(Long.MAX_VALUE);
        RetryPolicy retry = policy(noJitter().maxAttempts(5).backoff(RetryConfig.Backoff.FIXED)
                .delay(longest).maxDelay(longest).maxDuration(Duration.ofHours(1)));
        long start = retry.start();

        now.addAndGet(1);

        assertThat(retry.onFailure(1, new IOException(), start)).isEqualTo(RetryPolicy.NO_RETRY);
    }

    @Test
    void aDelayThatEndsExactlyAtMaxDurationIsStillAllowed() {
        RetryPolicy retry = policy(noJitter().maxAttempts(5).backoff(RetryConfig.Backoff.FIXED)
                .delay(Duration.ofNanos(40)).maxDelay(Duration.ofNanos(40)).maxDuration(Duration.ofNanos(100)));
        long start = retry.start();

        now.addAndGet(60);
        assertThat(retry.onFailure(1, new IOException(), start)).isEqualTo(40);

        now.addAndGet(1);
        assertThat(retry.onFailure(2, new IOException(), start)).isEqualTo(RetryPolicy.NO_RETRY);
    }

    @Test
    void abortOnWinsOverRetryOn() {
        RetryPolicy retry = policy(noJitter()
                .retryOn(List.of(Exception.class))
                .abortOn(List.of(IllegalArgumentException.class)));

        assertThat(retry.onFailure(1, new IllegalStateException(), 0)).isGreaterThanOrEqualTo(0);
        assertThat(retry.onFailure(1, new IllegalArgumentException(), 0)).isEqualTo(RetryPolicy.NO_RETRY);
    }

    @Test
    void anOpenBreakerIsNeverRetriedWhateverTheListsSay() {
        CallNotPermittedException rejected = new CallNotPermittedException("cb");

        assertThat(RetryConfig.DEFAULTS.abortOn()).as("an implicit rule, not a list entry").isEmpty();
        assertThat(policy(noJitter()).onFailure(1, rejected, 0)).isEqualTo(RetryPolicy.NO_RETRY);
        // A custom abortOn replaces the default list but keeps the implicit abort.
        assertThat(policy(noJitter().abortOn(List.of(IllegalArgumentException.class))).onFailure(1, rejected, 0))
                .isEqualTo(RetryPolicy.NO_RETRY);
        // Even naming it in retryOn does not retry it.
        assertThat(policy(noJitter().retryOn(List.of(CallNotPermittedException.class, RuntimeException.class)))
                .onFailure(1, rejected, 0)).isEqualTo(RetryPolicy.NO_RETRY);
        assertThat(policy(noJitter().abortOn(List.of())).onFailure(1, rejected, 0)).isEqualTo(RetryPolicy.NO_RETRY);
        assertThat(sleeps).isEmpty();
    }

    @Test
    void errorsAreNotRetriedByDefault() {
        RetryPolicy retry = policy(noJitter());

        assertThat(retry.onFailure(1, new StackOverflowError(), 0)).isEqualTo(RetryPolicy.NO_RETRY);
        assertThat(retry.onFailure(1, new UncheckedIOException(new IOException()), 0)).isGreaterThanOrEqualTo(0);
    }

    @Test
    void disabledNeverRetries() {
        RetryPolicy retry = policy(noJitter().enabled(false));

        assertThat(retry.onFailure(1, new IOException(), 0)).isEqualTo(RetryPolicy.NO_RETRY);
    }

    @Test
    void maxDurationStopsRetriesThatWouldExceedTheBudget() {
        RetryPolicy retry = policy(noJitter().maxAttempts(10).backoff(RetryConfig.Backoff.FIXED)
                .delay(Duration.ofMillis(100)).maxDuration(Duration.ofMillis(250)));
        long start = retry.start();
        assertThat(start).isEqualTo(1_000);

        now.addAndGet(Duration.ofMillis(100).toNanos());
        assertThat(retry.onFailure(1, new IOException(), start)).isEqualTo(Duration.ofMillis(100).toNanos());

        now.addAndGet(Duration.ofMillis(100).toNanos());
        assertThat(retry.onFailure(2, new IOException(), start)).isEqualTo(RetryPolicy.NO_RETRY);
    }

    @Test
    void startDoesNotReadTheClockWithoutMaxDuration() {
        RetryPolicy retry = policy(noJitter());

        assertThat(retry.start()).isZero();
    }

    @Test
    void interruptedThreadsAreNotRetried() {
        RetryPolicy retry = policy(noJitter());

        assertThat(retry.onFailure(1, new InterruptedException(), 0)).isEqualTo(RetryPolicy.NO_RETRY);
        Thread.currentThread().interrupt();
        assertThat(retry.onFailure(1, new IOException(), 0)).isEqualTo(RetryPolicy.NO_RETRY);
    }

    @Test
    void pauseSleepsAndReportsInterrupts() {
        RetryPolicy retry = policy(noJitter());
        assertThat(retry.pause(42)).isTrue();
        assertThat(sleeps).containsExactly(42L);

        RetryPolicy interrupted = new RetryPolicy(noJitter().build(), now::get, nanos -> {
            throw new InterruptedException();
        });
        assertThat(interrupted.pause(42)).isFalse();
        assertThat(Thread.currentThread().isInterrupted()).isTrue();
    }

    // ---- the call's deadline

    private final List<ResilienceEvent> events = new ArrayList<>();

    private RetryPolicy listened(RetryConfig.Builder builder) {
        PolicyEnvironment environment = PolicyEnvironment.forTest(now::get, sleeps::add).withEvents(EventDispatcher.of(
                List.of(new EventDispatcher.Subscription(ResilienceEvent.class, null,
                        (EventListener<ResilienceEvent>) events::add))));
        return new RetryPolicy("r", builder.build(), environment);
    }

    /** A deadline {@code nanos} from now on the test's clock. */
    private Deadlines.Expiry deadlineIn(long nanos) {
        return new Deadlines.Expiry(now::get, now.get() + nanos, "deadline");
    }

    @Test
    void aRetryWhoseDelayWouldUseUpTheDeadlineGivesUpCountsTheCallAndSaysWhy() {
        RetryPolicy retry = listened(noJitter().maxAttempts(5).backoff(RetryConfig.Backoff.FIXED)
                .delay(Duration.ofNanos(100)).recordCalls(true).recordAttempts(true));
        IOException failure = new IOException("down");
        long start = retry.start();

        assertThat(retry.onFailure(1, failure, start, start, Classifier.Outcome.FAILURE, deadlineIn(101)))
                .as("one nanosecond left for the next attempt").isEqualTo(100);
        assertThat(retry.onFailure(2, failure, start, start, Classifier.Outcome.FAILURE, deadlineIn(100)))
                .as("no time left once the delay has passed").isEqualTo(RetryPolicy.NO_RETRY);

        assertThat(events).last().isEqualTo(new RetryEvent.GaveUp("r", now.get(), 2, RetryEvent.Reason.DEADLINE,
                failure));
        assertThat(retry.callStats().count("failure_with_retry")).isOne();
        assertThat(retry.attemptStats().count("2", "failure")).isOne();
    }

    @Test
    void aRejectedResultPastTheDeadlineIsNotRetriedEither() {
        RetryPolicy retry = listened(noJitter().maxAttempts(5).backoff(RetryConfig.Backoff.FIXED)
                .delay(Duration.ofNanos(100)));

        assertThat(retry.onFailedResult(1, retry.start(), 0L, deadlineIn(100))).isEqualTo(RetryPolicy.NO_RETRY);
        assertThat(events).containsExactly(new RetryEvent.GaveUp("r", now.get(), 1, RetryEvent.Reason.DEADLINE, null));
    }

    @Test
    void anExhaustedBudgetGivesUpCountsTheCallAndSaysWhy() {
        RetryPolicy retry = listened(noJitter().maxAttempts(5).delay(Duration.ofNanos(100)).recordCalls(true)
                .budgetPercent(10).budgetMinRetriesPerSecond(0));
        IOException failure = new IOException("down");
        long start = retry.start();

        assertThat(retry.onFailure(1, failure, start)).isEqualTo(RetryPolicy.NO_RETRY);

        assertThat(events).containsExactly(new RetryEvent.GaveUp("r", now.get(), 1,
                RetryEvent.Reason.BUDGET_EXHAUSTED, failure));
        assertThat(retry.callStats().count("failure_without_retry")).isOne();
    }

    // ---- jitter and pauses

    @Test
    void jitterDrawsFromTheGivenGeneratorWithinItsBounds() {
        long delay = Duration.ofMillis(10).toNanos();
        for (RetryConfig.Jitter jitter : List.of(RetryConfig.Jitter.FULL, RetryConfig.Jitter.EQUAL)) {
            RecordingRandom random = new RecordingRandom();
            RetryPolicy retry = new RetryPolicy("r", RetryConfig.builder().jitter(jitter).maxAttempts(3)
                    .backoff(RetryConfig.Backoff.FIXED).delay(Duration.ofNanos(delay)).build(),
                    PolicyEnvironment.of(null, random));

            random.next = 0;
            long lowest = retry.onFailure(1, new IOException(), 0);
            random.next = -1; // the largest value below the bound
            long highest = retry.onFailure(1, new IOException(), 0);

            long floor = jitter == RetryConfig.Jitter.FULL ? 0 : delay / 2;
            assertThat(lowest).as("%s", jitter).isEqualTo(floor);
            assertThat(highest).as("%s: the bound is inclusive", jitter).isEqualTo(delay);
            assertThat(random.bounds).as("%s", jitter).containsExactly(delay - floor + 1, delay - floor + 1);
        }
    }

    @Test
    void noJitterReturnsTheDelayAndAZeroDelayDrawsNothing() {
        RecordingRandom random = new RecordingRandom();
        RetryPolicy none = new RetryPolicy("r", noJitter().maxAttempts(3).delay(Duration.ofNanos(70)).build(),
                PolicyEnvironment.of(null, random));
        RetryPolicy zero = new RetryPolicy("r", RetryConfig.builder().jitter(RetryConfig.Jitter.FULL).maxAttempts(3)
                .delay(Duration.ZERO).build(), PolicyEnvironment.of(null, random));

        assertThat(none.onFailure(1, new IOException(), 0)).isEqualTo(70);
        assertThat(zero.onFailure(1, new IOException(), 0)).isZero();
        assertThat(random.bounds).isEmpty();
    }

    @Test
    void aNegativePauseDoesNotSleep() {
        assertThat(policy(noJitter()).pause(-1)).isTrue();
        assertThat(policy(noJitter()).pause(RetryPolicy.NO_RETRY)).isTrue();
        assertThat(sleeps).isEmpty();
    }

    @Test
    void anInterruptedPauseCountsTheCallAsFailed() {
        RetryPolicy retry = new RetryPolicy("r", noJitter().recordCalls(true).build(),
                PolicyEnvironment.forTest(now::get, nanos -> {
                    throw new InterruptedException();
                }));

        assertThat(retry.pause(42, 2, retry.start())).isZero();

        assertThat(Thread.currentThread().isInterrupted()).isTrue();
        assertThat(retry.callStats().count("failure_with_retry")).isOne();
    }

    @Test
    void aPauseWithoutCountersOrDelayReturnsOneWithoutSleeping() {
        assertThat(policy(noJitter()).pause(0, 1, 0)).isOne();
        assertThat(policy(noJitter()).pause(42, 1, 0)).isOne();
        assertThat(sleeps).containsExactly(42L);
    }

    @Test
    void aZeroPauseOfATimedRetryStartsTheNextAttemptAtTheClockWithoutSleeping() {
        RetryPolicy retry = policy(noJitter().recordAttempts(true).recordLatency(true));
        long start = retry.start();
        now.addAndGet(25);

        assertThat(retry.pause(0, 1, start)).isEqualTo(1_025);
        assertThat(sleeps).isEmpty();
    }

    @Test
    void maxDurationAloneReadsTheClockAtTheStart() {
        RetryPolicy retry = policy(noJitter().budgetPercent(0).maxDuration(Duration.ofSeconds(1)));

        assertThat(retry.start()).isEqualTo(1_000);
    }

    /** Returns {@code next} modulo the bound, and records each bound it was given. */
    private static final class RecordingRandom implements java.util.random.RandomGenerator {
        final List<Long> bounds = new ArrayList<>();
        long next;

        @Override
        public long nextLong() {
            return next;
        }

        @Override
        public long nextLong(long bound) {
            bounds.add(bound);
            return Math.floorMod(next, bound);
        }
    }

    @Test
    void zeroPauseDoesNotSleep() {
        assertThat(policy(noJitter()).pause(0)).isTrue();
        assertThat(sleeps).isEmpty();
    }
}
