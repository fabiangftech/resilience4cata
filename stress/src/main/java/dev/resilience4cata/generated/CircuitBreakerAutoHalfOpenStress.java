package dev.resilience4cata.generated;

import static org.openjdk.jcstress.annotations.Expect.ACCEPTABLE;
import static org.openjdk.jcstress.annotations.Expect.FORBIDDEN;

import dev.resilience4cata.CircuitBreakerConfig;
import dev.resilience4cata.CircuitBreakerState;
import dev.resilience4cata.event.CircuitBreakerEvent.StateTransition;
import dev.resilience4cata.event.EventListener;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.openjdk.jcstress.annotations.Actor;
import org.openjdk.jcstress.annotations.Arbiter;
import org.openjdk.jcstress.annotations.JCStressTest;
import org.openjdk.jcstress.annotations.Outcome;
import org.openjdk.jcstress.annotations.State;
import org.openjdk.jcstress.infra.results.III_Result;

/**
 * {@link CircuitBreakerPolicy} with {@code autoHalfOpen}: the task an opening schedules races the calls. The task is
 * recorded by a {@link RecordingTicker}, whose clock is already past the wait, and an actor runs it.
 */
public final class CircuitBreakerAutoHalfOpenStress {

    private static final long SECOND = 1_000_000_000L;

    private CircuitBreakerAutoHalfOpenStress() {}

    /** One failure opens it; one probe; 1 s open. Counts the transitions to half-open. */
    static CircuitBreakerPolicy openBreaker(RecordingTicker ticker, AtomicInteger halfOpened) {
        EventListener<StateTransition> count = event -> {
            if (event.to() == CircuitBreakerState.HALF_OPEN) {
                halfOpened.incrementAndGet();
            }
        };
        CircuitBreakerPolicy breaker = new CircuitBreakerPolicy("stress", CircuitBreakerConfig.builder().windowSize(1)
                .minimumCalls(1).failureRateThreshold(100).waitInOpen(Duration.ofSeconds(1)).halfOpenCalls(1)
                .autoHalfOpen(true).build(), PolicyEnvironment.of(ticker, null).withEvents(EventDispatcher.of(
                        List.of(new EventDispatcher.Subscription(StateTransition.class, null, count)))));
        long token = breaker.acquire();
        breaker.onFailure(token, breaker.startTimer(), CircuitBreakerHalfOpenStress.FAILURE);
        if (breaker.state() != CircuitBreakerState.OPEN || ticker.scheduled.size() != 1) {
            throw new IllegalStateException("open, with one task, expected");
        }
        ticker.set(SECOND);
        return breaker;
    }

    /**
     * The wait is over: the task and a call both try to move the breaker to half-open. Exactly one does, and the
     * call gets the one probe either way: it moved the breaker itself, or it found the task's half-open phase.
     * Results: the call's token (2, the half-open generation), the transitions to half-open, and whether the
     * arbiter's {@code acquire()} is rejected (1).
     */
    @JCStressTest
    @Outcome(id = "2, 1, 1", expect = ACCEPTABLE, desc = "One transition; the call is the probe.")
    @Outcome(id = ".*, 2, .*", expect = FORBIDDEN, desc = "Both the task and the call moved it.")
    @Outcome(expect = FORBIDDEN, desc = "The call was rejected, or a probe permit was lost or invented.")
    @State
    public static class TaskRacesACall {
        final RecordingTicker ticker = new RecordingTicker();
        final AtomicInteger halfOpened = new AtomicInteger();
        final CircuitBreakerPolicy breaker = openBreaker(ticker, halfOpened);

        @Actor
        public void call(III_Result r) {
            r.r1 = (int) breaker.acquire();
        }

        @Actor
        public void task() {
            ticker.scheduled.get(0).run();
        }

        @Arbiter
        public void after(III_Result r) {
            r.r2 = halfOpened.get();
            r.r3 = breaker.acquire() < 0 ? 1 : 0;
        }
    }

    /**
     * The task has moved the breaker to its waiting half-open phase; two calls start the probes at once. Each may
     * swap the waiting phase for a started one; exactly one is let through. Results: the two callers (1 admitted),
     * and whether the arbiter's {@code acquire()} is rejected (1).
     */
    @JCStressTest
    @Outcome(id = {"1, 0, 1", "0, 1, 1"}, expect = ACCEPTABLE, desc = "Exactly one probe.")
    @Outcome(id = "1, 1, .*", expect = FORBIDDEN, desc = "Two probes for one permit.")
    @Outcome(expect = FORBIDDEN, desc = "A permit was lost or invented.")
    @State
    public static class TwoCallsStartTheProbes {
        final RecordingTicker ticker = new RecordingTicker();
        final CircuitBreakerPolicy breaker = openBreaker(ticker, new AtomicInteger());

        public TwoCallsStartTheProbes() {
            ticker.scheduled.get(0).run();
            if (breaker.state() != CircuitBreakerState.HALF_OPEN) {
                throw new IllegalStateException("half-open expected");
            }
        }

        @Actor
        public void probe1(III_Result r) {
            r.r1 = breaker.acquire() >= 0 ? 1 : 0;
        }

        @Actor
        public void probe2(III_Result r) {
            r.r2 = breaker.acquire() >= 0 ? 1 : 0;
        }

        @Arbiter
        public void after(III_Result r) {
            r.r3 = breaker.acquire() < 0 ? 1 : 0;
        }
    }
}
