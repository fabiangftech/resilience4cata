package dev.resilience4cata.generated;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.resilience4cata.Deadline;
import dev.resilience4cata.DeadlineExceededException;
import dev.resilience4cata.Ticker;
import dev.resilience4cata.TimeoutConfig;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongConsumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * {@link TimeoutPolicy#openTotal}, {@link TimeoutPolicy#closeTotal} and {@link TimeoutPolicy#executeTotalAsync}: the
 * deadline of {@code @Timeout(total = ...)}, on a clock that moves only when the test moves it, so that a deadline
 * with exactly nothing left is tested as such.
 */
class TimeoutTotalTest {

    private static final Duration TOTAL = Duration.ofSeconds(10);

    /** A clock that moves only when told; nothing here schedules on it. */
    private static final class Clock implements Ticker {
        final AtomicLong now = new AtomicLong(-5_000);

        @Override
        public long read() {
            return now.get();
        }

        @Override
        public void sleep(long nanos) {
            now.addAndGet(nanos);
        }

        @Override
        public Future<?> schedule(long delayNanos, Runnable task) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void onAdvance(LongConsumer listener) {
            // nothing to tell: no synchronous call is timed here
        }
    }

    private final Clock clock = new Clock();
    private final PolicyEnvironment environment = PolicyEnvironment.of(clock, null);

    @AfterEach
    void noDeadlineLeftBehind() {
        assertThat(Deadline.current()).isNull();
    }

    private TimeoutPolicy timeout(TimeoutConfig.Builder config) {
        return new TimeoutPolicy("t", config.build(), environment);
    }

    @Test
    void theTotalOpensFromNowOnThePolicysClockAndClosesBackToNothing() {
        TimeoutPolicy timeout = timeout(TimeoutConfig.builder().total(TOTAL));

        Object opened = timeout.openTotal();
        try {
            assertThat(Deadline.current()).isNotNull()
                    .satisfies(deadline -> assertThat(deadline.remaining()).isEqualTo(TOTAL));
            clock.now.addAndGet(TOTAL.toNanos() - 1);
            assertThat(Deadline.current().remaining()).as("on the policy's clock").isEqualTo(Duration.ofNanos(1));
        } finally {
            timeout.closeTotal(opened);
        }
    }

    @Test
    void theCallersDeadlineAppliesWhenItIsNearerAndAgainAfterTheTotal() {
        TimeoutPolicy timeout = timeout(TimeoutConfig.builder().total(TOTAL));
        Deadline near = Deadline.after(TOTAL.minusNanos(1), clock);
        Deadline far = Deadline.after(TOTAL.plusNanos(1), clock);

        near.run(() -> {
            Object opened = timeout.openTotal();
            assertThat(Deadline.current()).isSameAs(near);
            timeout.closeTotal(opened);
            assertThat(Deadline.current()).isSameAs(near);
        });
        far.run(() -> {
            Object opened = timeout.openTotal();
            assertThat(Deadline.current()).isNotSameAs(far)
                    .satisfies(deadline -> assertThat(deadline.remaining()).isEqualTo(TOTAL));
            timeout.closeTotal(opened);
            assertThat(Deadline.current()).isSameAs(far);
        });
    }

    @Test
    void aCallerWithExactlyNothingLeftIsRejectedEvenWithoutATotal() {
        Deadline passed = Deadline.after(Duration.ZERO, clock);
        Deadline nanosLeft = Deadline.after(Duration.ofNanos(1), clock);
        TimeoutPolicy totalled = timeout(TimeoutConfig.builder().total(TOTAL));
        TimeoutPolicy untotalled = timeout(TimeoutConfig.builder());
        TimeoutPolicy disabled = timeout(TimeoutConfig.builder().enabled(false).total(TOTAL));

        assertThatThrownBy(() -> passed.run(totalled::openTotal)).isSameAs(totalled.deadlineExceeded());
        assertThatThrownBy(() -> passed.run(untotalled::openTotal)).isSameAs(untotalled.deadlineExceeded());
        assertThatThrownBy(() -> passed.run(disabled::openTotal)).isSameAs(disabled.deadlineExceeded());
        nanosLeft.run(() -> totalled.closeTotal(totalled.openTotal()));
    }

    @Test
    void withoutATotalOrWhenDisabledNothingIsOpened() {
        Deadline caller = Deadline.after(Duration.ofMinutes(1), clock);
        TimeoutPolicy untotalled = timeout(TimeoutConfig.builder());
        TimeoutPolicy disabled = timeout(TimeoutConfig.builder().enabled(false).total(TOTAL));

        untotalled.closeTotal(untotalled.openTotal());
        disabled.closeTotal(disabled.openTotal());
        assertThat(Deadline.current()).isNull();
        caller.run(() -> {
            Object opened = untotalled.openTotal();
            assertThat(Deadline.current()).isSameAs(caller);
            untotalled.closeTotal(opened);
            assertThat(Deadline.current()).as("closing what was not opened keeps the caller's").isSameAs(caller);
        });
    }

    @Test
    void anAsyncCallStartsInsideTheTotalAndItsFutureIsReturnedAsIs() {
        TimeoutPolicy timeout = timeout(TimeoutConfig.builder().total(TOTAL));
        CompletableFuture<String> stage = new CompletableFuture<>();
        AtomicInteger inside = new AtomicInteger();

        CompletableFuture<String> result = timeout.executeTotalAsync(() -> {
            if (Deadline.current() != null && Deadline.current().remaining().equals(TOTAL)) {
                inside.incrementAndGet();
            }
            return stage;
        });

        assertThat(result).isSameAs(stage);
        assertThat(inside).hasValue(1);
        assertThat(Deadline.current()).as("closed when the call returns").isNull();
    }

    @Test
    void anAsyncCallThatThrowsIsAFailedFutureAndTheTotalIsClosed() {
        TimeoutPolicy timeout = timeout(TimeoutConfig.builder().total(TOTAL));
        IllegalStateException thrown = new IllegalStateException("thrown");

        assertThatThrownBy(timeout.executeTotalAsync(() -> {
            throw thrown;
        })::join).cause().isSameAs(thrown);
    }

    @Test
    void anAsyncCallerWithNothingLeftGetsAFailedFutureWithoutCallingAnything() {
        TimeoutPolicy timeout = timeout(TimeoutConfig.builder().total(TOTAL));
        AtomicInteger calls = new AtomicInteger();

        CompletableFuture<String> result = Deadline.after(Duration.ZERO, clock).call(() -> timeout.executeTotalAsync(
                () -> CompletableFuture.completedFuture("called " + calls.incrementAndGet())));

        assertThatThrownBy(result::join).cause().isSameAs(timeout.deadlineExceeded())
                .isInstanceOf(DeadlineExceededException.class);
        assertThat(calls).hasValue(0);
    }

    @Test
    void aTimeoutEnteredWithExactlyNothingLeftIsRejected() {
        TimeoutPolicy timeout = new TimeoutPolicy("t", TimeoutConfig.builder().build(), environment);

        assertThatThrownBy(() -> Deadline.after(Duration.ZERO, clock).run(timeout::enter))
                .isSameAs(timeout.deadlineExceeded());
        CompletableFuture<String> rejected = Deadline.after(Duration.ZERO, clock)
                .call(() -> timeout.executeAsync(() -> CompletableFuture.completedFuture("ran")));
        assertThatThrownBy(rejected::join).cause().isSameAs(timeout.deadlineExceeded());
    }
}
