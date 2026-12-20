package dev.resilience4cata.internal;

import java.util.function.LongSupplier;
import org.jspecify.annotations.Nullable;

/**
 * Where the current thread's deadline lives, for {@code dev.resilience4cata.Deadline} and for the policies in
 * {@code dev.resilience4cata.generated}. Not part of the API: this package is not exported.
 *
 * <p><b>Costs nothing until a deadline is used.</b> Policies call {@link #current()}, which reads one static field
 * and, while no thread has ever installed a deadline, returns {@code null} without touching the thread-local.
 *
 * <p><b>Why a plain field is enough.</b> {@link #install} sets {@code used} on the thread that installs a deadline,
 * before it stores the deadline in that thread's thread-local; the policies read the thread-local only of the
 * thread they run on. A thread that has a deadline therefore wrote {@code used} itself, earlier in its own program
 * order, and always reads it as {@code true}: no other thread's write needs to become visible. A thread without a
 * deadline may read a stale {@code false}, and then skips a thread-local that holds nothing. The flag is never
 * cleared.
 *
 * <p><b>One slot per thread.</b> The thread-local holds a mutable {@code Slot}, created once per thread and only ever
 * read and written by that thread: installing and restoring a deadline set one of its fields, with no thread-local
 * store or removal (a removal makes the next lookup miss and insert again, and a thread that alternates calls with
 * and without a deadline would pay that on every call).
 */
public final class Deadlines {

    /** Whether any thread has installed a deadline; never cleared. Plain on purpose: see the class comment. */
    private static boolean used;

    // java:S5164: never removed on purpose (see "One slot per thread" above). Restoring the outermost deadline sets
    // the slot's field back to null, so between calls a thread keeps only one empty Slot and no Expiry or clock.
    @SuppressWarnings("java:S5164")
    private static final ThreadLocal<Slot> CURRENT = new ThreadLocal<>(); // a plain one: the smallest lookup

    private Deadlines() {
    }

    /** What a thread keeps here: its deadline. Only the thread it belongs to reads and writes it. */
    private static final class Slot {
        @Nullable Expiry expiry;
    }

    /** The current thread's slot, created on first use. */
    private static Slot slot() {
        Slot slot = CURRENT.get();
        return slot != null ? slot : newSlot();
    }

    private static Slot newSlot() {
        Slot slot = new Slot();
        CURRENT.set(slot);
        return slot;
    }

    /**
     * When a deadline passes, on its own clock, and the object the API hands out for it. One per
     * {@code Deadline}.
     */
    public static final class Expiry {
        private final LongSupplier clock;
        private final long at;
        private final Object owner;
        private final @Nullable Expiry outer;

        /**
         * Creates the expiry of a deadline.
         *
         * @param clock the deadline's clock
         * @param at when it passes, on {@code clock}
         * @param owner the {@code Deadline} that {@link #owner()} returns
         */
        public Expiry(LongSupplier clock, long at, Object owner) {
            this(clock, at, owner, null);
        }

        /**
         * An expiry opened inside {@code outer}, which applies again outside it: the deadline of a timeout's
         * {@code total}, whose fallback runs with {@code outer}.
         */
        public Expiry(LongSupplier clock, long at, Object owner, @Nullable Expiry outer) {
            this.clock = clock;
            this.at = at;
            this.owner = owner;
            this.outer = outer;
        }

        /**
         * The time left, in nanoseconds: zero or less once it has passed. Reads the clock.
         *
         * @return the nanoseconds left
         */
        public long remainingNanos() {
            return at - clock.getAsLong();
        }

        /**
         * The {@code Deadline} this expiry belongs to.
         *
         * @return the deadline
         */
        public Object owner() {
            return owner;
        }

        /** The deadline that applied where this one was opened, if any was given. */
        public @Nullable Expiry outer() {
            return outer;
        }
    }

    /**
     * Whether any thread has installed a deadline: while not, {@link #current()} is {@code null} on every thread. One
     * static field read, for the policies' dispatchers, which keep their code from before deadlines on this path.
     *
     * @return {@code false} while no deadline was ever installed
     */
    public static boolean inUse() {
        return used;
    }

    /**
     * The current thread's deadline, or {@code null}. While no deadline was ever installed on this thread, one
     * static field read and no thread-local lookup.
     *
     * @return the deadline, or {@code null}
     */
    public static @Nullable Expiry current() {
        if (!used) {
            return null;
        }
        Slot slot = CURRENT.get();
        return slot == null ? null : slot.expiry;
    }

    /**
     * Makes {@code expiry} the current thread's deadline and returns the one it replaces, which the caller puts
     * back with {@link #restore} when its work ends, on the same thread.
     *
     * @param expiry the deadline; {@code null} for none
     * @return the deadline it replaces, or {@code null}
     */
    public static @Nullable Expiry install(@Nullable Expiry expiry) {
        if (expiry == null && !used) {
            return null;
        }
        if (!used) {
            used = true; // before the store below, on this thread: see the class comment
        }
        Slot slot = slot();
        Expiry previous = slot.expiry;
        slot.expiry = expiry;
        return previous;
    }

    /**
     * Puts back the deadline that {@link #install} returned.
     *
     * @param previous what {@code install} returned
     */
    public static void restore(@Nullable Expiry previous) {
        if (previous == null && !used) {
            return;
        }
        slot().expiry = previous;
    }

    /**
     * Of a deadline and the current one, the one with less time left; for nested deadlines.
     *
     * @param expiry a new deadline
     * @return {@code expiry}, or the current deadline if it passes first
     */
    public static Expiry nearest(Expiry expiry) {
        Expiry current = current();
        return current != null && current.remainingNanos() < expiry.remainingNanos() ? current : expiry;
    }
}
