package dev.resilience4cata.generated;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.ref.WeakReference;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class TickRequirementsTest {

    private static final long RELAXED = 50;

    private final AtomicLong tick = new AtomicLong(RELAXED);
    private final TickRequirements requirements = new TickRequirements(tick, RELAXED);

    private static WeakReference<Object> collected() {
        WeakReference<Object> reference = new WeakReference<>(new Object());
        reference.clear();
        return reference;
    }

    @Test
    void aRequirementLowersTheTickAndReturnsTheOneBefore() {
        Object owner = new Object();
        assertThat(requirements.require(owner, 10)).isEqualTo(RELAXED);
        assertThat(tick.get()).isEqualTo(10);
        assertThat(requirements.require(owner, 20)).isEqualTo(10);
        assertThat(tick.get()).as("never raised by a requirement").isEqualTo(10);
    }

    @Test
    void relaxKeepsTheShortestTickAReachableOwnerNeeds() {
        Object owner = new Object();
        requirements.require(owner, 20);
        requirements.require(collected(), 1);
        requirements.require(owner, 30);
        assertThat(tick.get()).isEqualTo(1);

        requirements.relax();
        assertThat(tick.get()).isEqualTo(20);
        assertThat(requirements.size()).as("the collected one is unlinked").isEqualTo(2);
    }

    @Test
    void relaxWithNothingReachableGoesBackToTheRelaxedTick() {
        requirements.require(collected(), 1);
        requirements.require(collected(), 2);
        requirements.relax();
        assertThat(tick.get()).isEqualTo(RELAXED);
        assertThat(requirements.size()).as("a collected head stays until a push covers it").isEqualTo(1);

        Object owner = new Object();
        requirements.require(owner, 5);
        requirements.relax();
        assertThat(tick.get()).isEqualTo(5);
        assertThat(requirements.size()).isEqualTo(1);
    }

    @Test
    void aRequirementPushedWhileRelaxSetsTheTickIsNotLost() {
        Object owner = new Object();
        requirements.require(collected(), 1);
        // The push lands after relax scanned the stack and set the tick, but before it looked at the head again;
        // the push's own lowering ran before relax's set, as a slow require would have it.
        requirements.beforeRecheck = () -> {
            requirements.beforeRecheck = null;
            requirements.require(owner, 7);
            tick.set(RELAXED); // what relax's set leaves when it lands after the push's lowering
        };
        requirements.relax();
        assertThat(tick.get()).isEqualTo(7);
    }
}
