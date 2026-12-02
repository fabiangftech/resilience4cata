package dev.resilience4cata.generated;

import java.lang.ref.WeakReference;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;

/**
 * The ticks that timeout policies need, each kept only while its owner (a policy, or a timer lane) is reachable,
 * so that a tick shortened for a short timeout can grow back once that timeout is gone.
 *
 * <p><b>Lock-free.</b> {@link #require} can run on a call (the first call of a lane, possibly on a Reactor thread
 * that must not block): it pushes onto a stack with one CAS and lowers the tick with another. {@link #relax} runs
 * on one thread at a time (the watchdog's or the timer's thread, or a test): it unlinks the requirements whose
 * owner was collected, sets the tick to the shortest one left, and starts over if a requirement was pushed
 * meanwhile. A push either lands before relax's last look at the head, so relax counts it, or after relax set the
 * tick, so the push's own lowering wins: a requirement is never lost.
 */
final class TickRequirements {

    private final AtomicLong tick;
    private final long relaxed;
    private final AtomicReference<@Nullable Node> head = new AtomicReference<>();
    /** Test seam: runs in {@link #relax} between setting the tick and checking the head again. */
    @Nullable Runnable beforeRecheck;

    /**
     * @param tick the tick to lower and relax
     * @param relaxed the tick when nothing reachable needs a shorter one
     */
    TickRequirements(AtomicLong tick, long relaxed) {
        this.tick = tick;
        this.relaxed = relaxed;
    }

    private static final class Node {
        final WeakReference<Object> owner;
        final long tick;
        // Written by the pusher before its CAS publishes the node, and afterwards only by the relaxing thread.
        @Nullable Node next;

        Node(WeakReference<Object> owner, long tick) {
            this.owner = owner;
            this.tick = tick;
        }
    }

    /** Lowers the tick to {@code wanted} while {@code owner} is reachable; returns the tick before. */
    long require(Object owner, long wanted) {
        return require(new WeakReference<>(owner), wanted);
    }

    /** {@link #require(Object, long)} with the reference already made; tests pass one they cleared. */
    long require(WeakReference<Object> owner, long wanted) {
        Node node = new Node(owner, wanted);
        Node current = head.get();
        while (true) {
            node.next = current;
            Node witness = head.compareAndExchange(current, node);
            if (witness == current) {
                break;
            }
            current = witness;
        }
        return tick.getAndAccumulate(wanted, Math::min);
    }

    /** How many requirements are held, collected owners included until {@link #relax} unlinks them. For tests. */
    int size() {
        int count = 0;
        for (Node node = head.get(); node != null; node = node.next) {
            count++;
        }
        return count;
    }

    /** Sets the tick to the shortest one that a reachable owner needs. One thread at a time. */
    void relax() {
        while (true) {
            Node first = head.get();
            long needed = relaxed;
            Node kept = null;
            for (Node node = first; node != null; node = node.next) {
                if (node.owner.get() != null) {
                    needed = Math.min(needed, node.tick);
                    kept = node;
                } else if (kept != null) {
                    kept.next = node.next; // pushers only touch the head, so an inner node is ours to unlink
                } else {
                    kept = node; // a dead head stays until a push covers it
                }
            }
            tick.set(needed);
            Runnable hook = beforeRecheck;
            if (hook != null) {
                hook.run();
            }
            if (head.get() == first) {
                return;
            }
        }
    }
}
