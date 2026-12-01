package dev.resilience4cata.generated;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.resilience4cata.CallTimeoutException;
import dev.resilience4cata.TimeoutConfig;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class TimeoutTimerTest {

    private static final long MS = 1_000_000L;

    private final List<Runnable> launched = new ArrayList<>();
    private final TimeoutTimer timer = new TimeoutTimer(launched::add);

    private static final class Counting extends TimerEntry {
        final AtomicInteger runs = new AtomicInteger();

        @Override
        public void run() {
            runs.incrementAndGet();
        }
    }

    private void runLaunched() {
        List<Runnable> tasks = new ArrayList<>(launched);
        launched.clear();
        tasks.forEach(Runnable::run);
    }

    @Test
    void anEntryFiresOnceItsDurationHasPassedSinceTheTimerTookIt() {
        TimeoutTimer.Lane lane = timer.lane(100 * MS);
        Counting entry = new Counting();
        timer.schedule(entry, lane);
        assertThat(timer.pending()).isEqualTo(1);

        timer.tick(50 * MS); // taken now: the deadline is 150 ms, never earlier than the call's start + 100 ms
        timer.tick(150 * MS - 1);
        assertThat(launched).isEmpty();

        timer.tick(150 * MS);
        assertThat(launched).containsExactly(entry);
        runLaunched();
        assertThat(entry.runs).hasValue(1);
        assertThat(entry.state()).isEqualTo(TimerEntry.FIRED);
        assertThat(entry.cancel()).as("too late").isFalse();
        assertThat(timer.pending()).isZero();

        timer.tick(Duration.ofHours(1).toNanos());
        assertThat(launched).as("fires once").isEmpty();
    }

    @Test
    void anEntryCancelledBeforeTheTimerSawItIsDroppedAndNeverFires() {
        // Also the race between the timer taking a NEW entry and a cancel: whichever CAS wins decides.
        TimeoutTimer.Lane lane = timer.lane(100 * MS);
        Counting entry = new Counting();
        timer.schedule(entry, lane);
        assertThat(entry.cancel()).isTrue();
        assertThat(entry.cancel()).as("only once").isFalse();

        timer.tick(0);
        assertThat(timer.pending()).isZero();
        timer.tick(Duration.ofHours(1).toNanos());
        assertThat(launched).isEmpty();
    }

    @Test
    void anEntryCancelledAfterTheTimerScheduledItIsUnlinkedAtTheNextTick() {
        TimeoutTimer.Lane lane = timer.lane(Duration.ofHours(1).toNanos());
        Counting entry = new Counting();
        timer.schedule(entry, lane);
        timer.tick(0);
        assertThat(entry.state()).isEqualTo(TimerEntry.SCHEDULED);
        assertThat(timer.pending()).isEqualTo(1);

        assertThat(entry.cancel()).isTrue();
        timer.tick(MS);
        assertThat(timer.pending()).as("memory released long before the hour").isZero();
        assertThat(entry.linked).isFalse();

        timer.tick(Duration.ofHours(2).toNanos());
        assertThat(launched).isEmpty();
    }

    @Test
    void aCancelThatLandsBetweenExpiryAndItsUnlinkLeavesTheLaneIntact() {
        // Replays: A is cancelled after the timer scheduled it, and the timer reaches A's deadline
        // before it processes the cancelled stack. A must not fire, and unlinking A a second time when
        // the cancelled stack is drained must not drop B, which follows A in the same lane.
        TimeoutTimer.Lane lane = timer.lane(100 * MS);
        Counting a = new Counting();
        Counting b = new Counting();
        timer.schedule(a, lane);
        timer.tick(0);
        timer.schedule(b, lane);
        timer.tick(10 * MS);

        assertThat(a.cancel()).isTrue();
        timer.expire(100 * MS); // without drainCancelled first
        assertThat(launched).isEmpty();
        timer.drainCancelled();
        assertThat(timer.pending()).isEqualTo(1);

        timer.tick(110 * MS);
        assertThat(launched).containsExactly(b);
    }

    @Test
    void aStaleSecondCancelAfterFiringChangesNothing() {
        TimeoutTimer.Lane lane = timer.lane(MS);
        Counting entry = new Counting();
        timer.schedule(entry, lane);
        timer.tick(0);
        timer.tick(MS);
        assertThat(entry.cancel()).isFalse();
        timer.tick(2 * MS);
        assertThat(launched).containsExactly(entry);
    }

    @Test
    void lanesExpireInDeadlineOrderAndIndependently() {
        TimeoutTimer.Lane shortLane = timer.lane(10 * MS);
        TimeoutTimer.Lane longLane = timer.lane(100 * MS);
        Counting long1 = new Counting();
        Counting short1 = new Counting();
        Counting short2 = new Counting();
        timer.schedule(long1, longLane);
        timer.schedule(short1, shortLane);
        timer.tick(0);
        timer.schedule(short2, shortLane);
        timer.tick(5 * MS);

        timer.tick(10 * MS);
        assertThat(launched).containsExactly(short1);
        timer.tick(15 * MS);
        assertThat(launched).containsExactly(short1, short2);
        timer.tick(100 * MS);
        assertThat(launched).containsExactly(short1, short2, long1);

        // An emptied lane can be used again.
        Counting again = new Counting();
        timer.schedule(again, shortLane);
        timer.tick(200 * MS);
        timer.tick(210 * MS);
        assertThat(launched).endsWith(again);
        assertThat(timer.pending()).isZero();
    }

    @Test
    void theTickFollowsTheShortestDuration() {
        TimeoutTimer fresh = new TimeoutTimer(task -> { });
        fresh.schedule(new Counting(), fresh.lane(Duration.ofSeconds(10).toNanos()));
        assertThat(fresh.tick()).isEqualTo(50 * MS);
        fresh.schedule(new Counting(), fresh.lane(160 * MS));
        assertThat(fresh.tick()).isEqualTo(10 * MS);
        fresh.schedule(new Counting(), fresh.lane(MS));
        assertThat(fresh.tick()).isEqualTo(MS);
    }

    @Test
    void theTickStaysShortWhileTheLaneThatNeedsItIsReachable() {
        TimeoutTimer fresh = new TimeoutTimer(task -> { });
        TimeoutTimer.Lane shortLane = fresh.lane(16 * MS);
        Counting entry = new Counting();
        fresh.schedule(entry, shortLane);
        entry.cancel();
        fresh.tick(0);
        fresh.relax();
        assertThat(fresh.tick()).isEqualTo(MS);
        assertThat(shortLane.durationNanos).isEqualTo(16 * MS); // still reachable here
    }

    // java:S2925: gives the real garbage collector time to clear the weak reference
    @SuppressWarnings("java:S2925")
    @Test
    void theTickGrowsBackOnceTheLaneThatNeededItIsCollected() throws InterruptedException {
        TimeoutTimer fresh = new TimeoutTimer(task -> { });
        TimeoutTimer.Lane longLane = fresh.lane(800 * MS);
        fresh.schedule(new Counting(), longLane);
        java.lang.ref.WeakReference<TimeoutTimer.Lane> shortLane = usedAndCancelled(fresh, 16 * MS);
        fresh.tick(0); // drops the cancelled entry, the last thing holding the short lane
        assertThat(fresh.tick()).isEqualTo(MS);

        awaitCollected(shortLane);
        fresh.relax();
        assertThat(fresh.tick()).as("back to what the 800 ms lane needs").isEqualTo(50 * MS);
        assertThat(longLane.durationNanos).isEqualTo(800 * MS); // keeps it reachable until here
    }

    // java:S2925: gives the real garbage collector time to clear the weak reference
    @SuppressWarnings("java:S2925")
    @Test
    void aPendingEntryKeepsItsLaneTickAfterThePolicyLetGoOfTheLane() throws InterruptedException {
        TimeoutTimer fresh = new TimeoutTimer(task -> { });
        java.lang.ref.WeakReference<TimeoutTimer.Lane> shortLane = usedAndPending(fresh, 16 * MS);
        fresh.tick(0);
        for (int i = 0; i < 10; i++) {
            System.gc();
            Thread.sleep(10);
        }
        fresh.relax();
        assertThat(shortLane.get()).as("held by its pending entry").isNotNull();
        assertThat(fresh.tick()).isEqualTo(MS);

        fresh.tick(16 * MS); // the entry fires and leaves the lane
        awaitCollected(shortLane);
        fresh.relax();
        assertThat(fresh.tick()).isEqualTo(50 * MS);
    }

    private static java.lang.ref.WeakReference<TimeoutTimer.Lane> usedAndCancelled(TimeoutTimer timer, long nanos) {
        TimeoutTimer.Lane lane = timer.lane(nanos);
        Counting entry = new Counting();
        timer.schedule(entry, lane);
        entry.cancel();
        return new java.lang.ref.WeakReference<>(lane);
    }

    private static java.lang.ref.WeakReference<TimeoutTimer.Lane> usedAndPending(TimeoutTimer timer, long nanos) {
        TimeoutTimer.Lane lane = timer.lane(nanos);
        timer.schedule(new Counting(), lane);
        return new java.lang.ref.WeakReference<>(lane);
    }

    // java:S2925: gives the real garbage collector time to clear the weak reference
    @SuppressWarnings("java:S2925")
    private static void awaitCollected(java.lang.ref.WeakReference<?> reference) throws InterruptedException {
        for (int i = 0; i < 50 && reference.get() != null; i++) {
            System.gc();
            Thread.sleep(10);
        }
        assertThat(reference.get()).as("collected").isNull();
    }

    @Test
    void aLaneBelongsToOneTimer() {
        TimeoutTimer other = new TimeoutTimer(task -> { });
        TimeoutTimer.Lane foreign = other.lane(MS);
        Counting entry = new Counting();
        assertThatThrownBy(() -> timer.schedule(entry, foreign))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void concurrentSchedulesAndCancelsAreAllAccountedFor() throws InterruptedException {
        ConcurrentLinkedQueue<Runnable> fired = new ConcurrentLinkedQueue<>();
        TimeoutTimer concurrent = new TimeoutTimer(fired::add);
        TimeoutTimer.Lane lane = concurrent.lane(3 * MS);
        int threads = 4;
        int perThread = 20_000;
        AtomicInteger cancelled = new AtomicInteger();
        AtomicBoolean done = new AtomicBoolean();
        CountDownLatch finished = new CountDownLatch(threads);
        Thread ticker = Thread.ofPlatform().start(() -> {
            for (long now = MS; !done.get(); now += MS) {
                concurrent.tick(now);
            }
        });
        for (int t = 0; t < threads; t++) {
            Thread.ofPlatform().start(() -> {
                for (int i = 0; i < perThread; i++) {
                    Counting entry = new Counting();
                    concurrent.schedule(entry, lane);
                    if (i % 3 != 0 && entry.cancel()) {
                        cancelled.incrementAndGet();
                    }
                }
                finished.countDown();
            });
        }
        finished.await();
        done.set(true);
        ticker.join();
        concurrent.tick(Long.MAX_VALUE / 4);
        concurrent.tick(Long.MAX_VALUE / 2);

        assertThat(concurrent.pending()).isZero();
        assertThat(fired.size() + cancelled.get()).isEqualTo(threads * perThread);
        for (Runnable entry : fired) {
            assertThat(((TimerEntry) entry).state()).isEqualTo(TimerEntry.FIRED);
        }
    }

    // TimeoutPolicy.executeAsync on a manual timer.

    private TimeoutPolicy policy(Duration timeout) {
        return new TimeoutPolicy("test", TimeoutConfig.builder().timeout(timeout).build(), new Watchdog(0), timer);
    }

    @Test
    void aStageThatIsStillPendingAtTheDeadlineTimesOutAndIsCancelled() {
        TimeoutPolicy timeout = policy(Duration.ofMillis(100));
        CompletableFuture<String> pending = new CompletableFuture<>();
        CompletableFuture<String> result = timeout.executeAsync(() -> pending);
        timer.tick(0);
        timer.tick(100 * MS);
        assertThat(result).isNotDone();
        runLaunched();

        assertThat(result).isCompletedExceptionally();
        assertThatThrownBy(result::join).cause().isInstanceOf(CallTimeoutException.class);
        assertThat(pending).isCancelled();
        assertThat(timer.pending()).isZero();
    }

    @Test
    void aStageThatCompletesInTimeReleasesItsDeadline() {
        TimeoutPolicy timeout = policy(Duration.ofHours(1));
        CompletableFuture<String> early = new CompletableFuture<>();
        CompletableFuture<String> late = new CompletableFuture<>();
        CompletableFuture<String> first = timeout.executeAsync(() -> early);
        early.complete("early"); // before the timer took it
        CompletableFuture<String> second = timeout.executeAsync(() -> late);
        timer.tick(0);
        late.completeExceptionally(new IOException("down")); // after
        timer.tick(MS);

        assertThat(first.join()).isEqualTo("early");
        assertThatThrownBy(second::join).cause().isInstanceOf(IOException.class);
        assertThat(timer.pending()).isZero();
        timer.tick(Duration.ofHours(2).toNanos());
        assertThat(launched).isEmpty();
    }

    @Test
    void aStageAlreadyCompleteNeedsNoTimer() {
        TimeoutPolicy timeout = policy(Duration.ofMillis(100));
        assertThat(timeout.executeAsync(() -> CompletableFuture.completedFuture("x")).join()).isEqualTo("x");
        CompletableFuture<String> failed = timeout.executeAsync(() -> CompletableFuture.failedFuture(new IOException()));
        assertThatThrownBy(failed::join).cause().isInstanceOf(IOException.class);
        CompletableFuture<String> wrapped = timeout.executeAsync(() -> CompletableFuture.failedFuture(
                new java.util.concurrent.CompletionException(new IllegalStateException())));
        assertThatThrownBy(wrapped::join).cause().as("unwrapped").isInstanceOf(IllegalStateException.class);
        assertThat(timer.pending()).as("nothing was scheduled").isZero();

        CompletableFuture<String> cancelled = new CompletableFuture<>();
        cancelled.cancel(false);
        assertThat(timeout.executeAsync(() -> cancelled)).isCompletedExceptionally();
    }

    @Test
    void whenTheStageCompletesAfterTheTimerFiredButBeforeTheTimeoutRanTheFirstCompletionWins() {
        // Both orders of the race between the stage completing and the fired timeout running.
        TimeoutPolicy timeout = policy(Duration.ofMillis(100));
        CompletableFuture<String> pending = new CompletableFuture<>();
        CompletableFuture<String> result = timeout.executeAsync(() -> pending);
        timer.tick(0);
        timer.tick(100 * MS);
        pending.complete("just in time");
        runLaunched();
        assertThat(result.join()).isEqualTo("just in time");
        assertThat(pending.isCancelled()).isFalse();

        CompletableFuture<String> other = new CompletableFuture<>();
        CompletableFuture<String> timedOut = timeout.executeAsync(() -> other);
        timer.tick(200 * MS);
        timer.tick(300 * MS);
        runLaunched();
        assertThat(other.complete("too late")).as("cancelled by the timeout").isFalse();
        assertThatThrownBy(timedOut::join).cause().isInstanceOf(CallTimeoutException.class);
    }

    @Test
    void aMinimalStageIsTimedLikeAnyOther() {
        TimeoutPolicy timeout = policy(Duration.ofMillis(100));
        CompletableFuture<String> source = CompletableFuture.completedFuture("x");
        assertThat(timeout.executeAsync(source::minimalCompletionStage).join()).isEqualTo("x");
        timer.tick(0);
        assertThat(timer.pending()).isZero();
    }

    // ---- precise lanes (hedge delays)

    @Test
    void aPreciseEntryFiresAtItsStartPlusTheDurationHoweverLateTheTimerTookIt() {
        TimeoutTimer.Lane lane = timer.preciseLane(10 * MS);
        Counting entry = new Counting();
        timer.schedule(entry, lane, 0);

        timer.tick(MS - 1); // taken almost a tick after the start: a plain lane would fire at 11 ms
        timer.tick(10 * MS - 1);
        assertThat(launched).isEmpty();
        timer.tick(10 * MS);
        assertThat(launched).containsExactly(entry);

        Counting late = new Counting();
        timer.schedule(late, lane, 20 * MS);
        timer.tick(31 * MS);
        assertThat(launched).as("already due when taken: fires in the same tick").containsExactly(entry, late);
    }

    @Test
    void theTimerWakesUpAtTheEarliestPreciseDeadlineInsteadOfTheNextTick() {
        timer.lane(1_000 * MS); // a plain lane does not shorten the wait
        TimeoutTimer.Lane lane = timer.preciseLane(16 * MS); // tick 1 ms
        assertThat(timer.nextWait(0)).isEqualTo(timer.tick());
        timer.schedule(new Counting(), lane, 0);

        timer.tick(15_500_000L);
        assertThat(timer.nextWait(15_500_000L)).isEqualTo(500_000L);
        assertThat(timer.nextWait(15_990_000L)).as("at least a sixteenth of a tick").isEqualTo(MS / 16);
        assertThat(timer.nextWait(0)).as("at most one tick").isEqualTo(MS);

        timer.tick(16 * MS);
        assertThat(launched).hasSize(1);
        assertThat(timer.nextWait(16 * MS)).as("nothing precise is pending").isEqualTo(MS);
    }

    @Test
    void preciseEntriesOfOneThreadKeepTheirOwnDeadlines() {
        // the inbox is a stack: taken newest first, the older entry would get the newer one's deadline
        TimeoutTimer.Lane lane = timer.preciseLane(10 * MS);
        Counting older = new Counting();
        Counting newer = new Counting();
        timer.schedule(older, lane, 0);
        timer.schedule(newer, lane, 500_000L);

        timer.tick(MS);
        timer.tick(10 * MS);
        assertThat(launched).containsExactly(older);
        timer.tick(10_500_000L);
        assertThat(launched).containsExactly(older, newer);
    }

    @Test
    void aStartTimeGoesOnlyWithAPreciseLane() {
        TimeoutTimer.Lane plain = timer.lane(10 * MS);
        TimeoutTimer.Lane precise = timer.preciseLane(10 * MS);
        assertThatThrownBy(() -> timer.schedule(new Counting(), plain, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> timer.schedule(new Counting(), precise)).isInstanceOf(IllegalArgumentException.class);
    }
}
