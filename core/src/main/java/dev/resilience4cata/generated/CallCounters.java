package dev.resilience4cata.generated;

import dev.resilience4cata.CallStats;
import java.util.List;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.LongSupplier;
import org.jspecify.annotations.Nullable;

/**
 * The {@link CallStats} of one instance: a striped count per outcome, and with {@code recordLatency} a striped total
 * duration, so that threads recording at once rarely write the same memory. {@link #record} allocates nothing once
 * each adder's cells exist (they are created at the first contention), and reads the clock only when timed.
 */
final class CallCounters implements CallStats {

    static final List<String> CIRCUIT_BREAKER = List.of("success", "failure", "ignored");
    static final int CB_SUCCESS = 0;
    static final int CB_FAILURE = 1;
    static final int CB_IGNORED = 2;

    static final List<String> RETRY = List.of("success_without_retry", "success_with_retry", "failure_without_retry",
            "failure_with_retry");
    static final int RETRY_SUCCESS = 0;
    static final int RETRY_FAILURE = 2;

    static final List<String> TIMEOUT = List.of("success", "failure", "timeout");
    static final int TIMEOUT_SUCCESS = 0;
    static final int TIMEOUT_FAILURE = 1;
    static final int TIMEOUT_TIMED_OUT = 2;

    private final List<String> outcomes;
    private final LongAdder[] counts;
    /** {@code null} without {@code recordLatency}. */
    private final LongAdder @Nullable [] nanos;

    private CallCounters(List<String> outcomes, boolean timed) {
        this.outcomes = outcomes;
        this.counts = adders(outcomes.size());
        this.nanos = timed ? adders(outcomes.size()) : null;
    }

    private static LongAdder[] adders(int size) {
        LongAdder[] adders = new LongAdder[size];
        for (int i = 0; i < size; i++) {
            adders[i] = new LongAdder();
        }
        return adders;
    }

    /**
     * The counters for {@code outcomes}, or {@code null} when both keys are off.
     *
     * @param count {@code recordCalls}
     * @param time {@code recordLatency}, which counts too
     */
    static @Nullable CallCounters of(boolean count, boolean time, List<String> outcomes) {
        return count || time ? new CallCounters(outcomes, time) : null;
    }

    /**
     * Counts one call that ended with the outcome at {@code outcome}; with {@code recordLatency}, also adds its
     * duration, read from {@code clock} (the only clock read).
     *
     * @param outcome the index in {@link #outcomes()}
     * @param start when the call started on {@code clock}; ignored without {@code recordLatency}
     * @param clock the registry's clock
     */
    void record(int outcome, long start, LongSupplier clock) {
        counts[outcome].increment();
        LongAdder[] durations = nanos;
        if (durations != null) {
            durations[outcome].add(Math.max(clock.getAsLong() - start, 0L)); // a clock that went back counts as zero
        }
    }

    /**
     * As {@link #record(int, long, LongSupplier)}, with the end already read: the retry shares one clock read between
     * the call and its last attempt.
     *
     * @param outcome the index in {@link #outcomes()}
     * @param start when the call started; ignored without {@code recordLatency}
     * @param now when it ended, on the same clock; ignored without {@code recordLatency}
     */
    void recordAt(int outcome, long start, long now) {
        counts[outcome].increment();
        LongAdder[] durations = nanos;
        if (durations != null) {
            durations[outcome].add(Math.max(now - start, 0L));
        }
    }

    @Override
    public List<String> outcomes() {
        return outcomes;
    }

    @Override
    public long count(String outcome) {
        return counts[index(outcome)].sum();
    }

    @Override
    public boolean timed() {
        return nanos != null;
    }

    @Override
    public long totalNanos(String outcome) {
        int index = index(outcome);
        LongAdder[] durations = nanos;
        return durations == null ? 0L : durations[index].sum();
    }

    private int index(String outcome) {
        int index = outcomes.indexOf(outcome);
        if (index < 0) {
            throw new IllegalArgumentException("Unknown outcome '" + outcome + "', expected one of " + outcomes);
        }
        return index;
    }

    @Override
    public String toString() {
        StringBuilder text = new StringBuilder("CallStats[");
        for (int i = 0; i < counts.length; i++) {
            text.append(i == 0 ? "" : ", ").append(outcomes.get(i)).append('=').append(counts[i].sum());
        }
        return text.append(']').toString();
    }
}
