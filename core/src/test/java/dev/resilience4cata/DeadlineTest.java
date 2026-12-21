package dev.resilience4cata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.resilience4cata.internal.Deadlines;
import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongConsumer;
import org.junit.jupiter.api.Test;

/** {@link Deadline} itself: time left on its own clock, nesting, and the thread's deadline put back. */
class DeadlineTest {

    /** A clock that moves only when told. */
    private static final class Clock implements Ticker {
        final AtomicLong now = new AtomicLong(-5_000); // nanoTime values may be negative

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
            throw new UnsupportedOperationException();
        }

        void advance(Duration duration) {
            now.addAndGet(duration.toNanos());
        }
    }

    private final Clock clock = new Clock();

    @Test
    void theTimeLeftFallsWithItsOwnClockAndNeverGoesBelowZero() {
        Deadline deadline = Deadline.after(Duration.ofMillis(300), clock);
        assertThat(deadline.remaining()).isEqualTo(Duration.ofMillis(300));
        assertThat(deadline.expired()).isFalse();

        clock.advance(Duration.ofMillis(299));
        assertThat(deadline.remaining()).isEqualTo(Duration.ofMillis(1));
        assertThat(deadline.expired()).isFalse();

        clock.advance(Duration.ofMillis(1));
        assertThat(deadline.remaining()).isEqualTo(Duration.ZERO);
        assertThat(deadline.expired()).isTrue();

        clock.advance(Duration.ofSeconds(1));
        assertThat(deadline.remaining()).isEqualTo(Duration.ZERO);
        assertThat(deadline).hasToString("Deadline[remaining=PT0S]");
    }

    @Test
    void zeroOrNegativeHasPassedAndAnEnormousTimeoutDoesNotOverflow() {
        assertThat(Deadline.after(Duration.ZERO, clock).expired()).isTrue();
        assertThat(Deadline.after(Duration.ofMillis(-5), clock).expired()).isTrue();

        clock.now.set(Long.MAX_VALUE - 10); // the sum wraps around; the difference stays exact
        Deadline far = Deadline.after(Duration.ofDays(365L * 1_000), clock);
        assertThat(far.expired()).isFalse();
        assertThat(far.remaining()).isEqualTo(Duration.ofNanos(Long.MAX_VALUE));
        assertThat(Deadline.after(Duration.ofDays(1), clock).remaining()).isEqualTo(Duration.ofDays(1));
    }

    @Test
    void theSystemClockByDefault() {
        Deadline deadline = Deadline.after(Duration.ofHours(1));
        assertThat(deadline.remaining()).isPositive().isLessThanOrEqualTo(Duration.ofHours(1));
    }

    @Test
    void runAndCallInstallItOnlyForTheirTaskAndPutTheOldOneBack() throws IOException {
        Deadline outer = Deadline.after(Duration.ofSeconds(1), clock);
        assertThat(Deadline.current()).isNull();

        outer.run(() -> assertThat(Deadline.current()).isSameAs(outer));
        assertThat(Deadline.current()).isNull();

        String result = outer.call(() -> {
            assertThat(Deadline.current()).isSameAs(outer);
            return "done";
        });
        assertThat(result).isEqualTo("done");
        assertThat(Deadline.current()).isNull();

        Deadline inner = Deadline.after(Duration.ofMillis(10), clock);
        outer.run(() -> {
            inner.run(() -> assertThat(Deadline.current()).isSameAs(inner));
            assertThat(Deadline.current()).isSameAs(outer);
        });
    }

    @Test
    void aCheckedExceptionPassesThroughUnchangedAndTheDeadlineIsPutBack() {
        Deadline deadline = Deadline.after(Duration.ofSeconds(1), clock);
        IOException failure = new IOException("down");

        assertThatThrownBy(() -> deadline.call(() -> {
            throw failure;
        })).isSameAs(failure);
        assertThat(Deadline.current()).isNull();

        IllegalStateException unchecked = new IllegalStateException("broken");
        assertThatThrownBy(() -> deadline.run(() -> {
            throw unchecked;
        })).isSameAs(unchecked);
        assertThat(Deadline.current()).isNull();
    }

    @Test
    void insideANearerDeadlineAFartherOneChangesNothing() {
        Deadline near = Deadline.after(Duration.ofMillis(200), clock);
        Deadline far = Deadline.after(Duration.ofSeconds(5), clock);

        near.run(() -> far.run(() -> {
            assertThat(Deadline.current()).isSameAs(near);
            assertThat(Deadline.current().remaining()).isEqualTo(Duration.ofMillis(200));
        }));
    }

    @Test
    void aDeadlineOnAnotherClockIsComparedByTheTimeLeft() {
        Clock other = new Clock();
        other.now.set(1_000_000_000L);
        Deadline near = Deadline.after(Duration.ofMillis(100), other);
        Deadline far = Deadline.after(Duration.ofMillis(150), clock);

        far.run(() -> near.run(() -> assertThat(Deadline.current()).isSameAs(near)));
        near.run(() -> far.run(() -> assertThat(Deadline.current()).isSameAs(near)));
    }

    @Test
    void theCurrentDeadlineOfATimeoutsTotalIsSeenAsADeadlineWithItsTimeLeft() {
        Object total = new Object(); // what a timeout's total installs: an expiry that no Deadline owns
        Deadlines.Expiry previous = Deadlines.install(new Deadlines.Expiry(clock::read, clock.read() + 400, total));
        try {
            Deadline current = Deadline.current();
            assertThat(current).isNotNull();
            assertThat(current.remaining()).isEqualTo(Duration.ofNanos(400));
            clock.advance(Duration.ofNanos(400));
            assertThat(current.expired()).isTrue();
            assertThat(current.remaining()).isEqualTo(Duration.ZERO);
        } finally {
            Deadlines.restore(previous);
        }
        assertThat(Deadline.current()).isNull();
    }

    @Test
    void aDeadlineThatJustPassedHasNoTimeLeftAndOneNanosecondBeforeItHasOne() {
        Deadline deadline = Deadline.after(Duration.ofNanos(2), clock);
        clock.advance(Duration.ofNanos(1));
        assertThat(deadline.remaining()).isEqualTo(Duration.ofNanos(1));
        assertThat(deadline.expired()).isFalse();
        clock.advance(Duration.ofNanos(2));
        assertThat(deadline.remaining()).isEqualTo(Duration.ZERO);
    }

    @Test
    void nullsAreRefused() {
        assertThatThrownBy(() -> Deadline.after(null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> Deadline.after(Duration.ZERO, null)).isInstanceOf(NullPointerException.class);
        Deadline deadline = Deadline.after(Duration.ofSeconds(1), clock);
        assertThatThrownBy(() -> deadline.run(null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> deadline.call(null)).isInstanceOf(NullPointerException.class);
    }

    @Test
    void aPipelineHonorsTheDeadlineLikeGeneratedCode() {
        ResilienceRegistry registry = ResilienceRegistry.builder().build();
        Pipeline<String> pipeline = Pipeline.builder(registry, "deadline-pipeline", String.class)
                .timeout(t -> t.timeout(Duration.ofMinutes(5))).build();
        Deadline passed = Deadline.after(Duration.ZERO);

        assertThatThrownBy(() -> passed.call(() -> pipeline.execute(() -> "ran")))
                .isInstanceOf(DeadlineExceededException.class);
        assertThatThrownBy(passed.call(() -> pipeline.executeAsync(() -> CompletableFuture.completedFuture("ran")))::join)
                .cause().isInstanceOf(DeadlineExceededException.class);
    }

    @Test
    void aDeadlineExceededExceptionIsAStacklessRejection() {
        DeadlineExceededException rejection = new DeadlineExceededException("quote");

        assertThat(rejection).isInstanceOf(CallRejectedException.class);
        assertThat(rejection.id()).isEqualTo("quote");
        assertThat(rejection.getStackTrace()).isEmpty();
        assertThat(rejection).hasMessage("Deadline passed before the call to 'quote' started");
    }

    @Test
    void aTimeoutCutByADeadlineSaysSo() {
        CallTimeoutException cut = new CallTimeoutException("quote", Duration.ofMillis(150), true, null);
        CallTimeoutException whole = new CallTimeoutException("quote", Duration.ofMillis(200), null);

        assertThat(cut.cutByDeadline()).isTrue();
        assertThat(cut).hasMessage("Call to 'quote' timed out after PT0.15S, all that was left of its deadline");
        assertThat(whole.cutByDeadline()).isFalse();
        assertThat(whole).hasMessage("Call to 'quote' timed out after PT0.2S");
    }
}
