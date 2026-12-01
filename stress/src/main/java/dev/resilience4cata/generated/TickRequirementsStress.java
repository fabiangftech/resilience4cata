package dev.resilience4cata.generated;

import static org.openjdk.jcstress.annotations.Expect.ACCEPTABLE;
import static org.openjdk.jcstress.annotations.Expect.FORBIDDEN;

import java.lang.ref.WeakReference;
import java.util.concurrent.atomic.AtomicLong;
import org.openjdk.jcstress.annotations.Actor;
import org.openjdk.jcstress.annotations.Arbiter;
import org.openjdk.jcstress.annotations.JCStressTest;
import org.openjdk.jcstress.annotations.Outcome;
import org.openjdk.jcstress.annotations.State;
import org.openjdk.jcstress.infra.results.J_Result;
import org.openjdk.jcstress.infra.results.JJ_Result;

/**
 * {@link TickRequirements}: a requirement pushed on a call racing the relaxing thread. The invariant: once both
 * are done, the tick is the shortest one that a reachable owner needs; a requirement is never lost to a relax
 * that missed it. A collected owner is a reference cleared up front, so no garbage collector is involved.
 */
public final class TickRequirementsStress {

    private static final long RELAXED = 50;

    private TickRequirementsStress() {}

    private static WeakReference<Object> collected() {
        WeakReference<Object> reference = new WeakReference<>(new Object());
        reference.clear();
        return reference;
    }

    /** One push against one relax that also finds a collected requirement to drop. */
    @JCStressTest
    @Outcome(id = "7", expect = ACCEPTABLE, desc = "The pushed requirement holds the tick.")
    @Outcome(expect = FORBIDDEN, desc = "The pushed requirement was lost, or the collected one kept.")
    @State
    public static class PushAgainstRelax {
        final Object owner = new Object();
        final AtomicLong tick = new AtomicLong(RELAXED);
        final TickRequirements requirements = new TickRequirements(tick, RELAXED);

        public PushAgainstRelax() {
            requirements.require(collected(), 1);
        }

        @Actor
        public void push() {
            requirements.require(owner, 7);
        }

        @Actor
        public void relax() {
            requirements.relax();
        }

        @Arbiter
        public void arbiter(J_Result r) {
            r.r1 = tick.get();
        }
    }

    /**
     * Two pushes against a relax that unlinks an inner collected requirement: both survive, whatever the order,
     * and a later relax still sees both (the unlink did not cut a pushed node off).
     */
    @JCStressTest
    @Outcome(id = "3, 3", expect = ACCEPTABLE, desc = "Both requirements hold, before and after another relax.")
    @Outcome(expect = FORBIDDEN, desc = "A requirement was lost.")
    @State
    public static class TwoPushesAgainstUnlink {
        final Object first = new Object();
        final Object second = new Object();
        final Object kept = new Object();
        final AtomicLong tick = new AtomicLong(RELAXED);
        final TickRequirements requirements = new TickRequirements(tick, RELAXED);

        public TwoPushesAgainstUnlink() {
            requirements.require(kept, 40);
            requirements.require(collected(), 1);
            requirements.require(kept, 45);
        }

        @Actor
        public void pushFirst() {
            requirements.require(first, 3);
        }

        @Actor
        public void pushSecond() {
            requirements.require(second, 9);
        }

        @Actor
        public void relax() {
            requirements.relax();
        }

        @Arbiter
        public void arbiter(JJ_Result r) {
            r.r1 = tick.get();
            requirements.require(collected(), 1); // a fresh head, so the next relax walks the whole stack
            requirements.relax();
            r.r2 = tick.get();
        }
    }
}
