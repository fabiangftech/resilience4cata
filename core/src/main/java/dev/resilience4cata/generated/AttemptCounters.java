package dev.resilience4cata.generated;

import dev.resilience4cata.AttemptStats;
import java.util.List;
import java.util.concurrent.atomic.LongAdder;
import org.jspecify.annotations.Nullable;

/**
 * The {@link AttemptStats} of one retry: a striped count per attempt label and outcome, and with {@code recordLatency}
 * a striped total duration. The bucketing of attempt numbers into labels lives here only; the exporters read the
 * labels. {@link #record} allocates nothing once each adder's cells exist, and reads no clock: the caller passes the
 * time.
 */
final class AttemptCounters implements AttemptStats {

    /** Every attempt label, of which an instance keeps the first {@code min(maxAttempts, 4)}. */
    static final List<String> ATTEMPTS = List.of("1", "2", "3", "4+");
    static final List<String> OUTCOMES = List.of("success", "failure", "rejected");
    static final int SUCCESS = 0;
    static final int FAILURE = 1;
    static final int REJECTED = 2;

    private final List<String> attempts;
    private final LongAdder[] counts;
    /** {@code null} without {@code recordLatency}. */
    private final LongAdder @Nullable [] nanos;

    AttemptCounters(int maxAttempts, boolean timed) {
        this.attempts = ATTEMPTS.subList(0, Math.min(Math.max(maxAttempts, 1), ATTEMPTS.size()));
        int size = attempts.size() * OUTCOMES.size();
        this.counts = adders(size);
        this.nanos = timed ? adders(size) : null;
    }

    private static LongAdder[] adders(int size) {
        LongAdder[] adders = new LongAdder[size];
        for (int i = 0; i < size; i++) {
            adders[i] = new LongAdder();
        }
        return adders;
    }

    /**
     * Counts one attempt; with {@code recordLatency}, also adds its duration.
     *
     * @param attempt the attempt's number, from 1
     * @param outcome {@link #SUCCESS}, {@link #FAILURE} or {@link #REJECTED}
     * @param start when the attempt started; ignored when not timed
     * @param now when it ended, on the same clock; ignored when not timed
     */
    void record(int attempt, int outcome, long start, long now) {
        int index = (Math.min(attempt, attempts.size()) - 1) * OUTCOMES.size() + outcome;
        counts[index].increment();
        LongAdder[] durations = nanos;
        if (durations != null) {
            durations[index].add(Math.max(now - start, 0L)); // a clock that went back counts as zero
        }
    }

    @Override
    public List<String> attempts() {
        return attempts;
    }

    @Override
    public List<String> outcomes() {
        return OUTCOMES;
    }

    @Override
    public long count(String attempt, String outcome) {
        return counts[index(attempt, outcome)].sum();
    }

    @Override
    public boolean timed() {
        return nanos != null;
    }

    @Override
    public long totalNanos(String attempt, String outcome) {
        int index = index(attempt, outcome);
        LongAdder[] durations = nanos;
        return durations == null ? 0L : durations[index].sum();
    }

    private int index(String attempt, String outcome) {
        int bucket = attempts.indexOf(attempt);
        if (bucket < 0) {
            throw new IllegalArgumentException("Unknown attempt '" + attempt + "', expected one of " + attempts);
        }
        int kind = OUTCOMES.indexOf(outcome);
        if (kind < 0) {
            throw new IllegalArgumentException("Unknown outcome '" + outcome + "', expected one of " + OUTCOMES);
        }
        return bucket * OUTCOMES.size() + kind;
    }

    @Override
    public String toString() {
        StringBuilder text = new StringBuilder("AttemptStats[");
        for (int i = 0; i < counts.length; i++) {
            text.append(i == 0 ? "" : ", ").append(attempts.get(i / OUTCOMES.size())).append(' ')
                    .append(OUTCOMES.get(i % OUTCOMES.size())).append('=').append(counts[i].sum());
        }
        return text.append(']').toString();
    }
}
