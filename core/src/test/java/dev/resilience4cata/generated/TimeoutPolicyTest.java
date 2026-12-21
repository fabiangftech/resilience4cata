package dev.resilience4cata.generated;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.resilience4cata.CallTimeoutException;
import dev.resilience4cata.TimeoutConfig;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class TimeoutPolicyTest {

    private static final long MS = 1_000_000L;

    private final Watchdog watchdog = new Watchdog(0);

    @AfterEach
    void clearInterrupt() {
        Thread.interrupted();
    }

    private TimeoutPolicy timeout(Duration timeout) {
        return new TimeoutPolicy("test", TimeoutConfig.builder().timeout(timeout).build(), watchdog);
    }

    @Test
    void aCallThatEndsInTimeIsNotInterrupted() {
        TimeoutPolicy timeout = timeout(Duration.ofMillis(100));
        TimeoutPolicy.Scope scope = timeout.enter();
        watchdog.tick(50 * MS);
        timeout.succeeded(scope);

        assertThat(Thread.currentThread().isInterrupted()).isFalse();
        assertThat(scope.state()).isEqualTo(TimeoutPolicy.IDLE);
    }

    @Test
    void anOverdueCallIsInterruptedAndTheInterruptIsClearedAfterwards() {
        TimeoutPolicy timeout = timeout(Duration.ofMillis(100));
        TimeoutPolicy.Scope scope = timeout.enter();
        long slack = watchdog.tick();
        watchdog.tick(100 * MS + slack);

        assertThat(Thread.currentThread().isInterrupted()).as("interrupted by the watchdog").isTrue();
        assertThatThrownBy(() -> timeout.succeeded(scope))
                .isInstanceOf(CallTimeoutException.class)
                .hasMessage("Call to 'test' timed out after PT0.1S")
                .hasNoCause();
        assertThat(Thread.currentThread().isInterrupted()).as("interrupt cleared").isFalse();
    }

    @Test
    void anInterruptTheCallerAlreadyHadSurvivesTheTimeout() {
        TimeoutPolicy timeout = timeout(Duration.ofMillis(100));
        Thread.currentThread().interrupt(); // the caller's own, pending when the call starts
        TimeoutPolicy.Scope scope = timeout.enter();
        long slack = watchdog.tick();
        watchdog.tick(100 * MS + slack);

        assertThatThrownBy(() -> timeout.succeeded(scope)).isInstanceOf(CallTimeoutException.class);
        assertThat(Thread.interrupted()).as("the caller's interrupt is kept").isTrue();

        TimeoutPolicy.Scope next = timeout.enter();
        watchdog.tick(2 * (100 * MS + slack));
        assertThatThrownBy(() -> timeout.succeeded(next)).isInstanceOf(CallTimeoutException.class);
        assertThat(Thread.currentThread().isInterrupted()).as("the watchdog's own interrupt is cleared").isFalse();
    }

    @Test
    void neverInterruptsBeforeTimeoutPlusOneTick() {
        TimeoutPolicy timeout = timeout(Duration.ofMillis(100));
        TimeoutPolicy.Scope scope = timeout.enter();
        long slack = watchdog.tick();
        watchdog.tick(100 * MS + slack - 1);

        assertThat(Thread.currentThread().isInterrupted()).isFalse();
        timeout.succeeded(scope);
    }

    @Test
    void theTickFollowsTheShortestTimeout() {
        timeout(Duration.ofSeconds(10));
        assertThat(watchdog.tick()).isEqualTo(50 * MS);
        timeout(Duration.ofMillis(160));
        assertThat(watchdog.tick()).isEqualTo(10 * MS);
        timeout(Duration.ofMillis(1));
        assertThat(watchdog.tick()).isEqualTo(MS);
    }

    @Test
    void aShorterTickWakesTheWatchdogAtOnce() {
        Watchdog dog = new Watchdog(0);
        dog.thread = Thread.currentThread(); // this test stands in for the watchdog thread
        Object owner = new Object();
        java.util.concurrent.locks.LockSupport.parkNanos(1); // drops a permit an earlier test may have left
        dog.requireTimeout(owner, 16 * MS); // 1 ms: shorter, so the watchdog must not finish a 37 ms sleep first
        assertThat(parkedFor(java.util.concurrent.TimeUnit.SECONDS.toNanos(30)))
                .as("unparked, so this park returns at once").isLessThan(java.util.concurrent.TimeUnit.SECONDS.toNanos(10));
    }

    private static long parkedFor(long nanos) {
        long start = System.nanoTime();
        java.util.concurrent.locks.LockSupport.parkNanos(nanos);
        return System.nanoTime() - start;
    }

    @Test
    void theTickStaysShortWhileTheTimeoutThatNeedsItIsReachable() {
        Watchdog dog = new Watchdog(0);
        TimeoutPolicy shortOne = new TimeoutPolicy("short", TimeoutConfig.builder().timeout(Duration.ofMillis(16)).build(), dog);
        new TimeoutPolicy("long", TimeoutConfig.builder().timeout(Duration.ofMillis(800)).build(), dog);
        dog.relax();
        assertThat(dog.tick()).isEqualTo(MS);
        assertThat(shortOne.config().timeout()).isEqualTo(Duration.ofMillis(16)); // still reachable here
    }

    @Test
    void theTickGrowsBackOnceTheTimeoutThatNeededItIsCollected() {
        Watchdog dog = new Watchdog(0);
        TimeoutPolicy longOne = new TimeoutPolicy("long", TimeoutConfig.builder().timeout(Duration.ofMillis(800)).build(), dog);
        dog.requirements.require(collected(), MS); // a 16 ms timeout's requirement, its policy since collected
        assertThat(dog.tick()).isEqualTo(MS);

        dog.relax();
        assertThat(dog.tick()).as("back to what the 800 ms timeout needs").isEqualTo(50 * MS);
        assertThat(longOne.config().timeout()).isEqualTo(Duration.ofMillis(800)); // keeps it reachable until here
    }

    /** A weak reference already cleared, as the collector leaves one: no test waits for the real collector. */
    static java.lang.ref.WeakReference<Object> collected() {
        java.lang.ref.WeakReference<Object> reference = new java.lang.ref.WeakReference<>(new Object());
        reference.clear();
        return reference;
    }

    @Test
    void whatTheInterruptedCallThrewBecomesTheCause() {
        TimeoutPolicy timeout = timeout(Duration.ofMillis(100));
        TimeoutPolicy.Scope scope = timeout.enter();
        watchdog.tick(Duration.ofSeconds(1).toNanos());
        InterruptedException thrown = new InterruptedException();

        assertThatThrownBy(() -> timeout.failed(scope, thrown))
                .isInstanceOf(CallTimeoutException.class)
                .hasCause(thrown);
    }

    @Test
    void failuresOfCallsThatDidNotTimeOutAreLeftToTheCaller() {
        TimeoutPolicy timeout = timeout(Duration.ofMillis(100));
        TimeoutPolicy.Scope scope = timeout.enter();
        timeout.failed(scope, new IOException()); // returns: the caller rethrows its own exception
        assertThat(scope.state()).isEqualTo(TimeoutPolicy.IDLE);
    }

    @Test
    void nestedTimeoutsAreIndependent() {
        TimeoutPolicy outer = timeout(Duration.ofSeconds(10));
        TimeoutPolicy inner = timeout(Duration.ofMillis(100));
        TimeoutPolicy.Scope outerScope = outer.enter();
        TimeoutPolicy.Scope innerScope = inner.enter();
        assertThat(innerScope).isNotSameAs(outerScope);

        watchdog.tick(Duration.ofSeconds(1).toNanos());
        assertThatThrownBy(() -> inner.succeeded(innerScope)).isInstanceOf(CallTimeoutException.class);
        outer.succeeded(outerScope); // the outer call still had time

        assertThat(outer.enter()).as("scopes are reused once released").isSameAs(outerScope);
    }

    @Test
    void theStampKeepsTheCallNumberThroughATimeoutAndEndsIdle() {
        // The watchdog's steps replayed one by one through the seams: the call number in the high bits must
        // survive every state change, or a watchdog holding an old stamp could match a later call.
        TimeoutPolicy timeout = timeout(Duration.ofMillis(100));
        TimeoutPolicy.Scope scope = timeout.enter();
        long running = scope.stampForTest();
        long call = running & ~3L;
        assertThat(call).as("a call number").isNotZero();
        assertThat(scope.state()).isEqualTo(TimeoutPolicy.RUNNING);

        scope.expireIfOverdue(Duration.ofSeconds(1).toNanos(), running);

        assertThat(scope.stampForTest()).isEqualTo(call | TimeoutPolicy.TIMED_OUT);
        assertThat(scope.state()).isEqualTo(TimeoutPolicy.TIMED_OUT);
        assertThatThrownBy(() -> timeout.succeeded(scope)).isInstanceOf(CallTimeoutException.class);
        assertThat(scope.stampForTest()).as("idle, with the same call number").isEqualTo(call | TimeoutPolicy.IDLE);
        assertThat(Thread.currentThread().isInterrupted()).isFalse();
    }

    @Test
    void aWatchdogThatReadAnEarlierCallCannotInterruptTheNextOne() {
        // Replays the race deterministically: the watchdog reads the stamp of an overdue call, the
        // call ends and the thread starts another one in the same scope, then the watchdog acts.
        TimeoutPolicy timeout = timeout(Duration.ofMillis(100));
        TimeoutPolicy.Scope first = timeout.enter();
        long seenByWatchdog = first.stampForTest();
        timeout.succeeded(first);
        TimeoutPolicy.Scope second = timeout.enter();
        assertThat(second).isSameAs(first);

        second.expireIfOverdue(Duration.ofSeconds(1).toNanos(), seenByWatchdog);

        assertThat(Thread.currentThread().isInterrupted()).isFalse();
        timeout.succeeded(second);
    }

    @Test
    void aLateWakeUpNeverMakesACallLookOlderThanOneTick() {
        // The watchdog thread overslept: 300 ms passed since its last tick, while the tick is 10 ms. A
        // call that started just before the late tick read the coarse clock published 300 ms earlier.
        // If the coarse clock jumped by the full 300 ms, that call would look 300 ms old and be
        // interrupted before its 160 ms timeout. Capped at one tick per tick, it cannot.
        Watchdog dog = new Watchdog(0);
        TimeoutPolicy timeout = new TimeoutPolicy("test", TimeoutConfig.builder().timeout(Duration.ofMillis(160)).build(), dog);
        long tick = dog.tick();
        assertThat(tick).isEqualTo(10 * MS);
        dog.tick(dog.advance(0));
        TimeoutPolicy.Scope scope = timeout.enter(); // really starts at about 300 ms
        dog.tick(dog.advance(300 * MS));

        assertThat(Thread.currentThread().isInterrupted()).as("not early").isFalse();
        assertThat(dog.advance(305 * MS)).as("normal ticks advance by the real time").isEqualTo(tick + 5 * MS);
        timeout.succeeded(scope);
    }

    @Test
    void aWatchdogThatAlwaysSleepsLongerThanATickKeepsUpWithTheRealClock() {
        // GitHub's Windows runners slept about 1.9 ms for 0.75 ms, its macOS VMs about 4 ms: capped at one tick
        // per wake-up, the coarse clock ran 1.5 to 3.7 times slower than the real one, and so did timeouts.
        Watchdog dog = new Watchdog(0);
        new TimeoutPolicy("test", TimeoutConfig.builder().timeout(Duration.ofMillis(16)).build(), dog);
        assertThat(dog.tick()).isEqualTo(MS);
        long real = 0;
        for (int i = 0; i < 20; i++) {
            real += 3 * MS;
            dog.tick(dog.advance(real));
        }
        // Only the first sleep was capped: the cap follows the second-longest of the last eight sleeps.
        assertThat(dog.now()).isEqualTo(real - 2 * MS);
    }

    @Test
    void whileSleepsAreLongACallIsGivenTheLongerStepAsSlackSoItIsNeverEarlyNorMuchLate() {
        Watchdog dog = new Watchdog(0);
        TimeoutPolicy timeout = new TimeoutPolicy("test", TimeoutConfig.builder().timeout(Duration.ofMillis(16)).build(), dog);
        long sleep = 3 * MS;
        long real = 0;
        for (int i = 0; i < 10; i++) {
            real += sleep;
            dog.tick(dog.advance(real));
        }
        // The worst case: the call reads the coarse clock, then really starts just before the next tick.
        TimeoutPolicy.Scope scope = timeout.enter();
        long realStart = real + sleep - 1;
        // The tick that published the start may scan the call too, before any step was taken from that start.
        scope.expireIfOverdue(dog.now(), dog);
        long interruptedAt = -1;
        while (interruptedAt < 0) {
            real += sleep;
            dog.tick(dog.advance(real));
            if (Thread.currentThread().isInterrupted()) {
                interruptedAt = real;
            }
        }
        assertThatThrownBy(() -> timeout.succeeded(scope)).isInstanceOf(CallTimeoutException.class);
        assertThat(interruptedAt - realStart).as("never early").isGreaterThanOrEqualTo(16 * MS)
                .as("a few sleeps late at most").isLessThanOrEqualTo(16 * MS + 3 * sleep);
    }

    @Test
    void theSlackIsTheStepTakenFromTheCallsStartAndGoesBackToATickWhenSleepsAreOnTimeAgain() {
        Watchdog dog = new Watchdog(0);
        new TimeoutPolicy("test", TimeoutConfig.builder().timeout(Duration.ofMillis(16)).build(), dog);
        long real = 0;
        for (int i = 0; i < 10; i++) {
            real += 3 * MS;
            dog.tick(dog.advance(real));
        }
        long slowStart = dog.now();
        assertThat(dog.slack(slowStart)).as("no step from it yet").isEqualTo(Watchdog.NOT_YET);
        real += 3 * MS;
        dog.tick(dog.advance(real));
        assertThat(dog.slack(slowStart)).isEqualTo(3 * MS);
        long onTimeStart = 0;
        for (int i = 0; i < 10; i++) {
            onTimeStart = dog.now();
            real += 750_000;
            dog.tick(dog.advance(real));
        }
        assertThat(dog.slack(onTimeStart)).as("on time again: one tick").isEqualTo(MS);
        assertThat(dog.slack(slowStart)).as("a call that started while slow keeps its slack").isEqualTo(3 * MS);
        assertThat(dog.slack(0)).as("older than every remembered step: the largest step ever").isEqualTo(3 * MS);
    }

    @Test
    void disabledTimeoutsDoNothing() {
        TimeoutPolicy timeout = new TimeoutPolicy("test", TimeoutConfig.builder().enabled(false).build(), (Watchdog) null);
        assertThat(timeout.enter()).isNull();
        timeout.succeeded(null);
        timeout.failed(null, new IOException());
    }

    @Test
    void deadThreadsAreForgotten() throws InterruptedException {
        TimeoutPolicy timeout = timeout(Duration.ofMillis(100));
        Thread thread = Thread.ofPlatform().start(() -> timeout.succeeded(timeout.enter()));
        thread.join();
        assertThat(watchdog.registeredThreads()).isEqualTo(1);

        watchdog.tick(MS);
        assertThat(watchdog.registeredThreads()).isZero();
    }

    /** The seam the jcstress tests use: their watchdog per state must not leave an entry in the thread's map. */
    @Test
    void aThreadCanForgetItsScopesForStressTests() {
        Watchdog.ThreadScopes first = watchdog.scopes();
        assertThat(watchdog.scopes()).as("one set of scopes per thread").isSameAs(first);

        watchdog.forgetCurrentThreadForTest();
        assertThat(watchdog.scopes()).as("forgotten: the next call registers the thread again").isNotSameAs(first);
    }

    @Test
    void deadVirtualThreadsAreForgottenToo() throws InterruptedException {
        TimeoutPolicy timeout = timeout(Duration.ofMillis(100));
        List<Thread> threads = new java.util.ArrayList<>();
        for (int i = 0; i < 1_000; i++) {
            threads.add(Thread.ofVirtual().start(() -> timeout.succeeded(timeout.enter())));
        }
        for (Thread thread : threads) {
            thread.join();
        }
        assertThat(watchdog.registeredThreads()).as("one virtual thread per call").isEqualTo(1_000);

        watchdog.tick(MS);
        assertThat(watchdog.registeredThreads()).as("a thread per request leaves nothing behind").isZero();
    }

    // java:S2925: the call must really block so that the shared watchdog thread interrupts it
    @SuppressWarnings("java:S2925")
    @Test
    void theSharedWatchdogInterruptsABlockedCall() throws InterruptedException {
        TimeoutPolicy timeout = new TimeoutPolicy("shared", TimeoutConfig.builder().timeout(Duration.ofMillis(50)).build());
        for (Thread.Builder builder : new Thread.Builder[] {Thread.ofPlatform(), Thread.ofVirtual()}) {
            AtomicReference<Throwable> outcome = new AtomicReference<>();
            AtomicReference<Boolean> interruptedAfter = new AtomicReference<>();
            long start = System.nanoTime();
            Thread thread = builder.start(() -> {
                TimeoutPolicy.Scope scope = timeout.enter();
                try {
                    try {
                        Thread.sleep(10_000);
                    } catch (InterruptedException e) {
                        timeout.failed(scope, e);
                        throw new AssertionError("expected a timeout", e);
                    }
                    timeout.succeeded(scope);
                } catch (Throwable e) {
                    outcome.set(e);
                }
                interruptedAfter.set(Thread.currentThread().isInterrupted());
            });
            thread.join();
            long elapsedMillis = (System.nanoTime() - start) / MS;

            assertThat(outcome.get()).as(builder.getClass().getSimpleName())
                    .isInstanceOf(CallTimeoutException.class).hasCauseInstanceOf(InterruptedException.class);
            assertThat(interruptedAfter.get()).isFalse();
            assertThat(elapsedMillis).isBetween(50L, 2_000L);
        }
    }

    @Test
    void fastCallsWithTheSharedWatchdogAreNeverInterruptedEarly() {
        // A call can really take longer than 20 ms here (the thread descheduled on a loaded machine, a
        // GC pause), and must then time out; what must never happen is a timeout before 20 ms.
        TimeoutPolicy timeout = new TimeoutPolicy("shared-fast", TimeoutConfig.builder().timeout(Duration.ofMillis(20)).build());
        int timedOut = 0;
        for (int i = 0; i < 200_000; i++) {
            long start = System.nanoTime();
            TimeoutPolicy.Scope scope = timeout.enter();
            try {
                timeout.succeeded(scope);
            } catch (CallTimeoutException e) {
                assertThat(System.nanoTime() - start).as("never early").isGreaterThanOrEqualTo(20 * MS);
                timedOut++;
            }
            assertThat(Thread.interrupted()).isFalse();
        }
        assertThat(timedOut).as("only stalls time out").isLessThan(100);
    }
}
