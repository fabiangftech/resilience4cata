package dev.resilience4cata;

import java.time.Duration;
import java.util.Objects;

/**
 * Immutable timeout configuration. Built with {@link #builder()} or {@link #toBuilder()}.
 */
public final class TimeoutConfig implements PolicyConfig {

    private final boolean enabled;
    private final Duration timeout;
    private final boolean recordCalls;
    private final boolean recordLatency;
    private final Duration total;

    /** Built-in defaults: 1 second, as in Resilience4j and MicroProfile Fault Tolerance. */
    public static final TimeoutConfig DEFAULTS = new TimeoutConfig(true, Duration.ofSeconds(1), false, false,
            Duration.ZERO);

    /** The policy name in validation messages. */
    private static final String POLICY = "timeout";

    /** Validates every value. */
    private TimeoutConfig(boolean enabled, Duration timeout, boolean recordCalls, boolean recordLatency,
            Duration total) {
        Objects.requireNonNull(timeout, POLICY); // the component has the policy's name
        ErrorCode.requireNanos(POLICY, "timeout", timeout);
        if (timeout.isNegative() || timeout.isZero()) {
            throw ErrorCode.invalidValue(POLICY, "timeout must be positive, was " + timeout);
        }
        Objects.requireNonNull(total, "total");
        ErrorCode.requireNanos(POLICY, "total", total);
        if (total.isNegative()) {
            throw ErrorCode.invalidValue(POLICY, "total must be zero (none) or positive, was " + total);
        }
        this.enabled = enabled;
        this.timeout = timeout;
        this.recordCalls = recordCalls;
        this.recordLatency = recordLatency;
        this.total = total;
    }

    /** Returns a builder that starts from {@link #DEFAULTS}. */
    public static Builder builder() {
        return new Builder(DEFAULTS);
    }

    /** Returns a builder that starts from this configuration. */
    public Builder toBuilder() {
        return new Builder(this);
    }

    /** Mutable builder for {@link TimeoutConfig}. Values are validated by {@link #build()}. */
    public static final class Builder {
        private boolean enabled;
        private Duration timeout;
        private boolean recordCalls;
        private boolean recordLatency;
        private Duration total;

        private Builder(TimeoutConfig from) {
            enabled = from.enabled;
            timeout = from.timeout;
            recordCalls = from.recordCalls;
            recordLatency = from.recordLatency;
            total = from.total;
        }

        /**
         * Sets {@code total}: how long the whole call may take, every attempt and the waits between them included.
         * The call runs inside a {@link Deadline} of this length, so the policies and the nested protected calls in it
         * get only what is left. {@link Duration#ZERO} (the default) means none. Generated code opens it only for a
         * method whose {@code @Timeout} declares a {@code total}; a {@link Pipeline} always does.
         *
         * @param total how long the whole call may take, or zero for no limit
         * @return this builder
         * @since 1.4.0
         */
        public Builder total(Duration total) {
            this.total = total;
            return this;
        }

        /**
         * Sets {@code enabled}: whether calls are timed out at all.
         *
         * @param enabled whether calls are timed out at all
         * @return this builder
         */
        public Builder enabled(boolean enabled) {
            this.enabled = enabled;
            return this;
        }

        /**
         * Sets {@code timeout}: how long one attempt may take.
         *
         * @param timeout how long one attempt may take
         * @return this builder
         */
        public Builder timeout(Duration timeout) {
            this.timeout = Objects.requireNonNull(timeout, POLICY);
            return this;
        }

        /**
         * Sets {@code recordCalls}: whether calls are counted by outcome, for {@link CallStats} and the metrics
         * modules. Counting reads no clock; {@link #recordLatency(boolean)} adds the durations.
         *
         * @param recordCalls whether calls are counted
         * @return this builder
         * @since 1.4.0
         */
        public Builder recordCalls(boolean recordCalls) {
            this.recordCalls = recordCalls;
            return this;
        }

        /**
         * Sets {@code recordLatency}: whether calls are counted and their durations summed, by outcome, for
         * {@link CallStats} and the metrics modules. It counts the calls whatever {@code recordCalls} says, and
         * reads the clock twice per call.
         *
         * @param recordLatency whether calls are counted and timed
         * @return this builder
         * @since 1.4.0
         */
        public Builder recordLatency(boolean recordLatency) {
            this.recordLatency = recordLatency;
            return this;
        }

        /**
         * Validates the values and builds the configuration.
         *
         * @return the configuration
         * @throws IllegalArgumentException if a value is invalid
         */
        public TimeoutConfig build() {
            return new TimeoutConfig(enabled, timeout, recordCalls, recordLatency, total);
        }
    }

    /**
     * Whether calls are timed out at all.
     *
     * @return the value
     */
    @Override
    public boolean enabled() {
        return enabled;
    }

    /**
     * How long one attempt may take; must be positive.
     *
     * @return the value
     */
    public Duration timeout() {
        return timeout;
    }

    /**
     * Whether calls are counted by outcome ({@link CallStats}); off by default. Reads no clock.
     *
     * @return the value
     * @since 1.4.0
     */
    public boolean recordCalls() {
        return recordCalls;
    }

    /**
     * Whether calls are counted and their durations summed, by outcome ({@link CallStats}); off by default. It
     * counts the calls whatever {@link #recordCalls()} says, and reads the clock twice per call.
     *
     * @return the value
     * @since 1.4.0
     */
    public boolean recordLatency() {
        return recordLatency;
    }

    /**
     * How long the whole call may take, every attempt and the waits between them included; {@link Duration#ZERO}
     * for no limit (the default). See {@link Builder#total(Duration)}.
     *
     * @return the value
     * @since 1.4.0
     */
    public Duration total() {
        return total;
    }

    /** Equal when every value is equal. */
    @Override
    public boolean equals(Object o) {
        return o instanceof TimeoutConfig other
                && enabled == other.enabled
                && timeout.equals(other.timeout)
                && recordCalls == other.recordCalls
                && recordLatency == other.recordLatency
                && total.equals(other.total);
    }

    @Override
    public int hashCode() {
        return Objects.hash(enabled, timeout, recordCalls, recordLatency, total);
    }

    /** The values, as {@code TimeoutConfig[name=value, ...]}. */
    @Override
    public String toString() {
        return "TimeoutConfig[enabled=" + enabled + ", timeout=" + timeout + ", recordCalls=" + recordCalls + ", recordLatency=" + recordLatency
                + ", total=" + total + "]";
    }

    /** The values in declaration order, for {@link ResilienceSnapshot#toMap()}. */
    java.util.Map<String, Object> attributes() {
        java.util.Map<String, Object> values = new java.util.LinkedHashMap<>();
        values.put("enabled", enabled);
        values.put("timeout", timeout);
        values.put("recordCalls", recordCalls);
        values.put("recordLatency", recordLatency);
        values.put("total", total);
        return values;
    }
}
