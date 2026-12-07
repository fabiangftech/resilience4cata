package dev.resilience4cata.event;

import static org.openjdk.jcstress.annotations.Expect.ACCEPTABLE;
import static org.openjdk.jcstress.annotations.Expect.FORBIDDEN;

import java.util.List;
import org.openjdk.jcstress.annotations.Actor;
import org.openjdk.jcstress.annotations.Arbiter;
import org.openjdk.jcstress.annotations.JCStressTest;
import org.openjdk.jcstress.annotations.Outcome;
import org.openjdk.jcstress.annotations.State;
import org.openjdk.jcstress.infra.results.II_Result;
import org.openjdk.jcstress.infra.results.I_Result;

/**
 * {@link EventHistory} under races: concurrent publishers never lose an event that fits, the first events of an
 * instance from two threads share one buffer, and a read during a publish sees a whole event, never a gap.
 */
public final class EventHistoryStress {

    private EventHistoryStress() {
    }

    static ResilienceEvent event(String id, long nanoTime) {
        return new RateLimiterEvent.Rejected(id, nanoTime);
    }

    /** The first two events of a new instance, from two threads: both kept, in one buffer. */
    @JCStressTest
    @Outcome(id = "2, 1", expect = ACCEPTABLE, desc = "Both events, one instance.")
    @Outcome(expect = FORBIDDEN, desc = "An event lost, or two buffers for one instance.")
    @State
    public static class FirstEventsShareABuffer {
        final EventHistory history = EventHistory.create(4);

        @Actor
        public void publish1() {
            history.onEvent(event("a", 1));
        }

        @Actor
        public void publish2() {
            history.onEvent(event("a", 2));
        }

        @Arbiter
        public void arbiter(II_Result r) {
            r.r1 = history.events("a").size();
            r.r2 = history.ids().size();
        }
    }

    /** Two events into a buffer of one: exactly one of them is left, never the empty slot. */
    @JCStressTest
    @Outcome(id = "1", expect = ACCEPTABLE, desc = "The first event, overwritten last.")
    @Outcome(id = "2", expect = ACCEPTABLE, desc = "The second event, overwritten last.")
    @Outcome(expect = FORBIDDEN, desc = "No event, or one never published.")
    @State
    public static class OverwritingKeepsOneEvent {
        final EventHistory history = EventHistory.create(1);

        @Actor
        public void publish1() {
            history.onEvent(event("a", 1));
        }

        @Actor
        public void publish2() {
            history.onEvent(event("a", 2));
        }

        @Arbiter
        public void arbiter(I_Result r) {
            List<ResilienceEvent> events = history.events("a");
            r.r1 = events.size() == 1 ? (int) events.get(0).nanoTime() : -events.size();
        }
    }

    /** A read while an event replaces the only one kept: the old event or the new one, whole. */
    @JCStressTest
    @Outcome(id = "0", expect = ACCEPTABLE, desc = "Read before the new event.")
    @Outcome(id = "1", expect = ACCEPTABLE, desc = "Read after the new event.")
    @Outcome(expect = FORBIDDEN, desc = "An empty read, or more than one event.")
    @State
    public static class ReadDuringPublish {
        final EventHistory history = EventHistory.create(1);

        public ReadDuringPublish() {
            history.onEvent(event("a", 0));
        }

        @Actor
        public void publish() {
            history.onEvent(event("a", 1));
        }

        @Actor
        public void read(I_Result r) {
            List<ResilienceEvent> events = history.events("a");
            r.r1 = events.size() == 1 ? (int) events.get(0).nanoTime() : -1 - events.size();
        }
    }
}
