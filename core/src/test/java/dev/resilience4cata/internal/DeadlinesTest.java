package dev.resilience4cata.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * {@link Deadlines}: installing, restoring and comparing a thread's deadline, on a clock that moves only when told.
 * The fast path for a JVM where no deadline was ever installed is not tested here: the flag is never cleared, and
 * other tests in the same JVM set it.
 */
class DeadlinesTest {

    private final AtomicLong now = new AtomicLong(-1_000); // nanoTime values may be negative

    @AfterEach
    void clear() {
        Deadlines.restore(null);
    }

    private Deadlines.Expiry in(long nanos, String owner) {
        return new Deadlines.Expiry(now::get, now.get() + nanos, owner);
    }

    @Test
    void anExpiryCountsDownOnItsClockAndKeepsItsOwnerAndOuterDeadline() {
        Deadlines.Expiry outer = in(500, "outer");
        Deadlines.Expiry inner = new Deadlines.Expiry(now::get, now.get() + 100, "inner", outer);

        assertThat(inner.remainingNanos()).isEqualTo(100);
        now.addAndGet(130);
        assertThat(inner.remainingNanos()).isEqualTo(-30);
        assertThat(inner.owner()).isEqualTo("inner");
        assertThat(inner.outer()).isSameAs(outer);
        assertThat(outer.outer()).isNull();
    }

    @Test
    void installReturnsTheDeadlineItReplacesAndRestorePutsItBack() {
        Deadlines.Expiry first = in(100, "first");
        Deadlines.Expiry second = in(200, "second");

        assertThat(Deadlines.install(first)).isNull();
        assertThat(Deadlines.inUse()).isTrue();
        assertThat(Deadlines.current()).isSameAs(first);
        assertThat(Deadlines.install(second)).isSameAs(first);
        assertThat(Deadlines.current()).isSameAs(second);

        assertThat(Deadlines.install(null)).as("none, inside a deadline").isSameAs(second);
        assertThat(Deadlines.current()).isNull();

        Deadlines.restore(second);
        assertThat(Deadlines.current()).isSameAs(second);
        Deadlines.restore(first);
        assertThat(Deadlines.current()).isSameAs(first);
        Deadlines.restore(null);
        assertThat(Deadlines.current()).isNull();
    }

    @Test
    void aThreadSeesOnlyItsOwnDeadlineAndAFreshThreadHasNone() throws InterruptedException {
        Deadlines.Expiry mine = in(100, "mine");
        Deadlines.Expiry theirs = in(200, "theirs");
        Deadlines.install(mine);
        AtomicReference<Object> seen = new AtomicReference<>("not run");
        AtomicReference<Object> restored = new AtomicReference<>("not run");

        Thread other = Thread.ofPlatform().start(() -> {
            seen.set(Deadlines.current()); // a thread without a slot
            Deadlines.restore(theirs); // creates its slot
            restored.set(Deadlines.current());
            Deadlines.restore(null);
        });
        other.join();

        assertThat(seen.get()).isNull();
        assertThat(restored.get()).isSameAs(theirs);
        assertThat(Deadlines.current()).isSameAs(mine);
    }

    @Test
    void nearestIsTheOneWithLessTimeLeftAndTheNewOneOnATie() {
        Deadlines.Expiry near = in(100, "near");
        Deadlines.Expiry far = in(200, "far");
        Deadlines.Expiry alsoNear = in(100, "also near");

        assertThat(Deadlines.nearest(far)).as("no current deadline").isSameAs(far);
        Deadlines.install(near);
        assertThat(Deadlines.nearest(far)).isSameAs(near);
        assertThat(Deadlines.nearest(alsoNear)).as("a tie").isSameAs(alsoNear);
        Deadlines.install(far);
        assertThat(Deadlines.nearest(near)).isSameAs(near);
    }

    @Test
    void nearestComparesTheTimeLeftOnEachClock() {
        AtomicLong otherClock = new AtomicLong(Long.MAX_VALUE - 50); // its sum wraps around
        Deadlines.Expiry other = new Deadlines.Expiry(otherClock::get, otherClock.get() + 150, "other");
        Deadlines.Expiry mine = in(100, "mine");

        Deadlines.install(other);
        assertThat(Deadlines.nearest(mine)).isSameAs(mine);
        otherClock.addAndGet(60);
        assertThat(Deadlines.nearest(mine)).isSameAs(other);
    }
}
