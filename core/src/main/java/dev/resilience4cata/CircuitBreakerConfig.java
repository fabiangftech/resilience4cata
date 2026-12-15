package dev.resilience4cata;

import java.time.Duration;
import java.util.List;
import java.util.Objects;

/**
 * Immutable circuit breaker configuration. Built with {@link #builder()} or {@link #toBuilder()}.
 */
public final class CircuitBreakerConfig implements PolicyConfig {

    private final boolean enabled;
    private final WindowType windowType;
    private final int windowSize;
    private final Duration windowDuration;
    private final int minimumCalls;
    private final double failureRateThreshold;
    private final double slowCallRateThreshold;
    private final Duration slowCallDuration;
    private final Duration waitInOpen;
    private final int halfOpenCalls;
    private final Duration maxWaitInHalfOpen;
    private final List<Class<? extends Throwable>> recordOn;
    private final List<Class<? extends Throwable>> ignoreOn;
    private final boolean recordCalls;
    private final boolean recordLatency;
    private final boolean autoHalfOpen;
    private final double waitInOpenMultiplier;
    private final Duration maxWaitInOpen;

    /**
     * Built-in defaults, the same as Resilience4j's except that slow-call detection is off: a window
     * of 100 calls (60 s for a time window), evaluated after 100 calls, opening at 50% failures, 60 s open,
     * 10 probes, no limit on the time spent half-open, half-open only when a call arrives, the same wait at every
     * opening.
     */
    public static final CircuitBreakerConfig DEFAULTS = new CircuitBreakerConfig(
            true, WindowType.COUNT, 100, Duration.ofSeconds(60), 100, 50, 100, Duration.ZERO, Duration.ofSeconds(60), 10,
            Duration.ZERO, List.of(Throwable.class), List.of(), false, false, false, 1.0, Duration.ZERO);

    /**
     * How the sliding window is measured. Constants may be added in minor versions: keep a {@code default} branch
     * in a {@code switch} over it.
     */
    public enum WindowType {
        /** The last {@code windowSize} calls. */
        COUNT,
        /**
         * The calls of the last {@code windowDuration}, in one-second buckets. Every call reads the
         * clock, and successes alone trigger an evaluation at most once per second.
         */
        TIME
    }

    /** The policy name in validation messages. */
    private static final String POLICY = "circuitBreaker";

    /** Validates every value and copies the lists. */
    private CircuitBreakerConfig(boolean enabled,
            WindowType windowType,
            int windowSize,
            Duration windowDuration,
            int minimumCalls,
            double failureRateThreshold,
            double slowCallRateThreshold,
            Duration slowCallDuration,
            Duration waitInOpen,
            int halfOpenCalls,
            Duration maxWaitInHalfOpen,
            List<Class<? extends Throwable>> recordOn,
            List<Class<? extends Throwable>> ignoreOn,
            boolean recordCalls,
            boolean recordLatency,
            boolean autoHalfOpen,
            double waitInOpenMultiplier,
            Duration maxWaitInOpen) {
        Objects.requireNonNull(windowType, "windowType");
        Objects.requireNonNull(maxWaitInOpen, "maxWaitInOpen");
        ErrorCode.requireNanos(POLICY, "maxWaitInOpen", maxWaitInOpen);
        Objects.requireNonNull(windowDuration, "windowDuration");
        Objects.requireNonNull(slowCallDuration, "slowCallDuration");
        Objects.requireNonNull(waitInOpen, "waitInOpen");
        Objects.requireNonNull(maxWaitInHalfOpen, "maxWaitInHalfOpen");
        ErrorCode.requireNanos(POLICY, "slowCallDuration", slowCallDuration);
        ErrorCode.requireNanos(POLICY, "waitInOpen", waitInOpen);
        ErrorCode.requireNanos(POLICY, "maxWaitInHalfOpen", maxWaitInHalfOpen);
        recordOn = List.copyOf(recordOn);
        ignoreOn = List.copyOf(ignoreOn);
        if (windowSize < 1) {
            throw ErrorCode.invalidValue(POLICY, "windowSize must be at least 1, was " + windowSize);
        }
        if (windowDuration.compareTo(Duration.ofSeconds(1)) < 0 || windowDuration.toNanosPart() != 0
                || windowDuration.getSeconds() > Integer.MAX_VALUE) {
            throw ErrorCode.invalidValue(POLICY, "windowDuration must be a whole number of seconds, at least 1s, was "
                    + windowDuration);
        }
        if (minimumCalls < 1) {
            throw ErrorCode.invalidValue(POLICY, "minimumCalls must be at least 1, was " + minimumCalls);
        }
        checkRate("failureRateThreshold", failureRateThreshold);
        checkRate("slowCallRateThreshold", slowCallRateThreshold);
        if (slowCallDuration.isNegative()) {
            throw ErrorCode.invalidValue(POLICY, "slowCallDuration must not be negative, was " + slowCallDuration);
        }
        if (waitInOpen.isNegative()) {
            throw ErrorCode.invalidValue(POLICY, "waitInOpen must not be negative, was " + waitInOpen);
        }
        if (halfOpenCalls < 1) {
            throw ErrorCode.invalidValue(POLICY, "halfOpenCalls must be at least 1, was " + halfOpenCalls);
        }
        if (maxWaitInHalfOpen.isNegative()) {
            throw ErrorCode.invalidValue(POLICY, "maxWaitInHalfOpen must not be negative, was " + maxWaitInHalfOpen);
        }
        if (!Double.isFinite(waitInOpenMultiplier) || waitInOpenMultiplier < 1.0) {
            throw ErrorCode.invalidValue(POLICY, "waitInOpenMultiplier must be a finite number >= 1, was "
                    + waitInOpenMultiplier);
        }
        if (maxWaitInOpen.isNegative()) {
            throw ErrorCode.invalidValue(POLICY, "maxWaitInOpen must not be negative, was " + maxWaitInOpen);
        }
        if (!maxWaitInOpen.isZero() && maxWaitInOpen.compareTo(waitInOpen) < 0) {
            throw ErrorCode.invalidValue(POLICY, "maxWaitInOpen (" + maxWaitInOpen + ") must not be shorter than waitInOpen ("
                    + waitInOpen + "); 0 means no limit");
        }
        this.enabled = enabled;
        this.windowType = windowType;
        this.windowSize = windowSize;
        this.windowDuration = windowDuration;
        this.minimumCalls = minimumCalls;
        this.failureRateThreshold = failureRateThreshold;
        this.slowCallRateThreshold = slowCallRateThreshold;
        this.slowCallDuration = slowCallDuration;
        this.waitInOpen = waitInOpen;
        this.halfOpenCalls = halfOpenCalls;
        this.maxWaitInHalfOpen = maxWaitInHalfOpen;
        this.recordOn = recordOn;
        this.ignoreOn = ignoreOn;
        this.recordCalls = recordCalls;
        this.recordLatency = recordLatency;
        this.autoHalfOpen = autoHalfOpen;
        this.waitInOpenMultiplier = waitInOpenMultiplier;
        this.maxWaitInOpen = maxWaitInOpen;
    }

    private static void checkRate(String name, double rate) {
        if (!(rate > 0 && rate <= 100)) {
            throw ErrorCode.invalidValue(POLICY, name + " must be a percentage > 0 and <= 100, was " + rate);
        }
    }

    /** Returns a builder that starts from {@link #DEFAULTS}. */
    public static Builder builder() {
        return new Builder(DEFAULTS);
    }

    /** Returns a builder that starts from this configuration. */
    public Builder toBuilder() {
        return new Builder(this);
    }

    /** Mutable builder for {@link CircuitBreakerConfig}. Values are validated by {@link #build()}. */
    public static final class Builder {
        private boolean enabled;
        private WindowType windowType;
        private int windowSize;
        private Duration windowDuration;
        private int minimumCalls;
        private double failureRateThreshold;
        private double slowCallRateThreshold;
        private Duration slowCallDuration;
        private Duration waitInOpen;
        private int halfOpenCalls;
        private Duration maxWaitInHalfOpen;
        private List<Class<? extends Throwable>> recordOn;
        private List<Class<? extends Throwable>> ignoreOn;
        private boolean recordCalls;
        private boolean recordLatency;
        private boolean autoHalfOpen;
        private double waitInOpenMultiplier;
        private Duration maxWaitInOpen;

        private Builder(CircuitBreakerConfig from) {
            enabled = from.enabled;
            windowType = from.windowType;
            windowSize = from.windowSize;
            windowDuration = from.windowDuration;
            minimumCalls = from.minimumCalls;
            failureRateThreshold = from.failureRateThreshold;
            slowCallRateThreshold = from.slowCallRateThreshold;
            slowCallDuration = from.slowCallDuration;
            waitInOpen = from.waitInOpen;
            halfOpenCalls = from.halfOpenCalls;
            maxWaitInHalfOpen = from.maxWaitInHalfOpen;
            recordOn = from.recordOn;
            ignoreOn = from.ignoreOn;
            recordCalls = from.recordCalls;
            recordLatency = from.recordLatency;
            autoHalfOpen = from.autoHalfOpen;
            waitInOpenMultiplier = from.waitInOpenMultiplier;
            maxWaitInOpen = from.maxWaitInOpen;
        }

        /**
         * Sets {@code enabled}: whether the breaker records calls and can open.
         *
         * @param enabled whether the breaker records calls and can open
         * @return this builder
         */
        public Builder enabled(boolean enabled) {
            this.enabled = enabled;
            return this;
        }

        /**
         * Sets {@code windowType}: how the sliding window is measured.
         *
         * @param windowType how the sliding window is measured
         * @return this builder
         */
        public Builder windowType(WindowType windowType) {
            this.windowType = Objects.requireNonNull(windowType, "windowType");
            return this;
        }

        /**
         * @param windowSize number of calls in a {@link WindowType#COUNT} window; a time window does not use it
         * @return this builder
         */
        public Builder windowSize(int windowSize) {
            this.windowSize = windowSize;
            return this;
        }

        /**
         * @param windowDuration length of a {@link WindowType#TIME} window, a whole number of seconds; a count
         * window does not use it @return this builder
         */
        public Builder windowDuration(Duration windowDuration) {
            this.windowDuration = Objects.requireNonNull(windowDuration, "windowDuration");
            return this;
        }

        /**
         * Sets {@code minimumCalls}: calls needed before the rates are evaluated.
         *
         * @param minimumCalls calls needed before the rates are evaluated
         * @return this builder
         */
        public Builder minimumCalls(int minimumCalls) {
            this.minimumCalls = minimumCalls;
            return this;
        }

        /**
         * Sets {@code failureRateThreshold}: failure rate, in percent, that opens the breaker.
         *
         * @param failureRateThreshold failure rate, in percent, that opens the breaker
         * @return this builder
         */
        public Builder failureRateThreshold(double failureRateThreshold) {
            this.failureRateThreshold = failureRateThreshold;
            return this;
        }

        /**
         * Sets {@code slowCallRateThreshold}: slow-call rate, in percent, that opens the breaker.
         *
         * @param slowCallRateThreshold slow-call rate, in percent, that opens the breaker
         * @return this builder
         */
        public Builder slowCallRateThreshold(double slowCallRateThreshold) {
            this.slowCallRateThreshold = slowCallRateThreshold;
            return this;
        }

        /**
         * Sets {@code slowCallDuration}: duration above which a call is slow; zero turns detection off.
         *
         * @param slowCallDuration duration above which a call is slow; zero turns detection off
         * @return this builder
         */
        public Builder slowCallDuration(Duration slowCallDuration) {
            this.slowCallDuration = Objects.requireNonNull(slowCallDuration, "slowCallDuration");
            return this;
        }

        /**
         * Sets {@code waitInOpen}: how long the breaker stays open before probing.
         *
         * @param waitInOpen how long the breaker stays open before probing
         * @return this builder
         */
        public Builder waitInOpen(Duration waitInOpen) {
            this.waitInOpen = Objects.requireNonNull(waitInOpen, "waitInOpen");
            return this;
        }

        /**
         * Sets {@code halfOpenCalls}: number of probe calls in the half-open state.
         *
         * @param halfOpenCalls number of probe calls in the half-open state
         * @return this builder
         */
        public Builder halfOpenCalls(int halfOpenCalls) {
            this.halfOpenCalls = halfOpenCalls;
            return this;
        }

        /**
         * Sets {@code maxWaitInHalfOpen}: maximum time half-open; zero means no limit.
         *
         * @param maxWaitInHalfOpen maximum time half-open; zero means no limit
         * @return this builder
         */
        public Builder maxWaitInHalfOpen(Duration maxWaitInHalfOpen) {
            this.maxWaitInHalfOpen = Objects.requireNonNull(maxWaitInHalfOpen, "maxWaitInHalfOpen");
            return this;
        }

        /**
         * Sets {@code recordOn}: exceptions recorded as failures.
         *
         * @param recordOn exceptions recorded as failures
         * @return this builder
         */
        public Builder recordOn(List<Class<? extends Throwable>> recordOn) {
            this.recordOn = List.copyOf(recordOn);
            return this;
        }

        /**
         * Sets {@code ignoreOn}: exceptions that are not counted.
         *
         * @param ignoreOn exceptions that are not counted
         * @return this builder
         */
        public Builder ignoreOn(List<Class<? extends Throwable>> ignoreOn) {
            this.ignoreOn = List.copyOf(ignoreOn);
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
         * Sets {@code autoHalfOpen}: whether the breaker moves to half-open when {@code waitInOpen} ends, with no
         * call. Each opening schedules one task on the library's delay timer.
         *
         * @param autoHalfOpen whether the breaker moves to half-open by itself
         * @return this builder
         * @since 1.4.0
         */
        public Builder autoHalfOpen(boolean autoHalfOpen) {
            this.autoHalfOpen = autoHalfOpen;
            return this;
        }

        /**
         * Sets {@code waitInOpenMultiplier}: how much longer each wait in the open state is than the previous one,
         * when the breaker opens again from half-open. {@code 1}, the default, keeps every wait at {@code waitInOpen}.
         *
         * @param waitInOpenMultiplier the growth factor, finite and at least 1
         * @return this builder
         * @since 1.4.0
         */
        public Builder waitInOpenMultiplier(double waitInOpenMultiplier) {
            this.waitInOpenMultiplier = waitInOpenMultiplier;
            return this;
        }

        /**
         * Sets {@code maxWaitInOpen}: the longest wait in the open state that {@code waitInOpenMultiplier} can reach;
         * zero, the default, means no limit. Not shorter than {@code waitInOpen}.
         *
         * @param maxWaitInOpen the longest wait in the open state; zero means no limit
         * @return this builder
         * @since 1.4.0
         */
        public Builder maxWaitInOpen(Duration maxWaitInOpen) {
            this.maxWaitInOpen = Objects.requireNonNull(maxWaitInOpen, "maxWaitInOpen");
            return this;
        }

        /**
         * Validates the values and builds the configuration.
         *
         * @return the configuration
         * @throws IllegalArgumentException if a value is invalid
         */
        public CircuitBreakerConfig build() {
            return new CircuitBreakerConfig(enabled, windowType, windowSize, windowDuration, minimumCalls, failureRateThreshold,
                    slowCallRateThreshold, slowCallDuration, waitInOpen, halfOpenCalls, maxWaitInHalfOpen, recordOn, ignoreOn, recordCalls, recordLatency,
                    autoHalfOpen, waitInOpenMultiplier, maxWaitInOpen);
        }
    }

    /**
     * Whether the breaker records calls and can open.
     *
     * @return the value
     */
    @Override
    public boolean enabled() {
        return enabled;
    }

    /**
     * How the sliding window is measured.
     *
     * @return the value
     */
    public WindowType windowType() {
        return windowType;
    }

    /**
     * Number of calls in a {@link WindowType#COUNT} window; not used by a time window.
     *
     * @return the value
     */
    public int windowSize() {
        return windowSize;
    }

    /**
     * Length of a {@link WindowType#TIME} window, a whole number of seconds; not used by a count window.
     *
     * @return the value
     */
    public Duration windowDuration() {
        return windowDuration;
    }

    /**
     * Calls needed before the rates are evaluated; capped at {@code windowSize} for a count window.
     *
     * @return the value
     */
    public int minimumCalls() {
        return minimumCalls;
    }

    /**
     * Failure rate, in percent, that opens the breaker.
     *
     * @return the value
     */
    public double failureRateThreshold() {
        return failureRateThreshold;
    }

    /**
     * Slow-call rate, in percent, that opens the breaker.
     *
     * @return the value
     */
    public double slowCallRateThreshold() {
        return slowCallRateThreshold;
    }

    /**
     * Duration above which a call is slow; {@link Duration#ZERO} turns slow-call detection off, so calls are not timed
     * at all.
     *
     * @return the value
     */
    public Duration slowCallDuration() {
        return slowCallDuration;
    }

    /**
     * How long the breaker stays open before allowing probe calls.
     *
     * @return the value
     */
    public Duration waitInOpen() {
        return waitInOpen;
    }

    /**
     * Number of probe calls in the half-open state.
     *
     * @return the value
     */
    public int halfOpenCalls() {
        return halfOpenCalls;
    }

    /**
     * How long the breaker may stay half-open before opening again if its probes have not completed; {@link
     * Duration#ZERO} means no limit.
     *
     * @return the value
     */
    public Duration maxWaitInHalfOpen() {
        return maxWaitInHalfOpen;
    }

    /**
     * Exceptions recorded as failures; other exceptions count as successes. Rejections by a local limit
     * ({@link BulkheadFullException}, {@link RateLimitExceededException}, {@link AdaptiveLimitFullException})
     * and calls that start after their deadline ({@link DeadlineExceededException}) are never recorded,
     * whatever this says: they come from this application's own load or the caller's time, not from the
     * dependency.
     *
     * @return the value
     */
    public List<Class<? extends Throwable>> recordOn() {
        return recordOn;
    }

    /**
     * Exceptions that count neither as success nor as failure; they win over {@code recordOn}.
     *
     * @return the value
     */
    public List<Class<? extends Throwable>> ignoreOn() {
        return ignoreOn;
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
     * Whether the breaker moves to half-open when {@link #waitInOpen()} ends, with no call; off by default, and then
     * the first call after the wait moves it. Each opening schedules one task on the library's delay timer, which
     * holds the breaker weakly. {@link #maxWaitInHalfOpen()} still counts from the first probe.
     *
     * @return the value
     * @since 1.4.0
     */
    public boolean autoHalfOpen() {
        return autoHalfOpen;
    }

    /**
     * How much longer each wait in the open state is than the previous one, when the breaker opens again from
     * half-open (its probes failed, or took longer than {@link #maxWaitInHalfOpen()}); {@code 1} by default, which
     * keeps every wait at {@link #waitInOpen()}. The wait goes back to {@code waitInOpen} once the breaker closes, or
     * opens from closed.
     *
     * @return the value
     * @since 1.4.0
     */
    public double waitInOpenMultiplier() {
        return waitInOpenMultiplier;
    }

    /**
     * The longest wait in the open state that {@link #waitInOpenMultiplier()} can reach; {@link Duration#ZERO}, the
     * default, means no limit.
     *
     * @return the value
     * @since 1.4.0
     */
    public Duration maxWaitInOpen() {
        return maxWaitInOpen;
    }

    /** Equal when every value is equal. */
    @Override
    public boolean equals(Object o) {
        return o instanceof CircuitBreakerConfig other
                && enabled == other.enabled
                && windowType.equals(other.windowType)
                && windowSize == other.windowSize
                && windowDuration.equals(other.windowDuration)
                && minimumCalls == other.minimumCalls
                && Double.compare(failureRateThreshold, other.failureRateThreshold) == 0
                && Double.compare(slowCallRateThreshold, other.slowCallRateThreshold) == 0
                && slowCallDuration.equals(other.slowCallDuration)
                && waitInOpen.equals(other.waitInOpen)
                && halfOpenCalls == other.halfOpenCalls
                && maxWaitInHalfOpen.equals(other.maxWaitInHalfOpen)
                && recordOn.equals(other.recordOn)
                && ignoreOn.equals(other.ignoreOn)
                && recordCalls == other.recordCalls
                && recordLatency == other.recordLatency
                && autoHalfOpen == other.autoHalfOpen
                && Double.compare(waitInOpenMultiplier, other.waitInOpenMultiplier) == 0
                && maxWaitInOpen.equals(other.maxWaitInOpen);
    }

    @Override
    public int hashCode() {
        return Objects.hash(enabled, windowType, windowSize, windowDuration, minimumCalls, failureRateThreshold,
                slowCallRateThreshold, slowCallDuration, waitInOpen, halfOpenCalls, maxWaitInHalfOpen, recordOn,
                ignoreOn, recordCalls, recordLatency, autoHalfOpen, waitInOpenMultiplier, maxWaitInOpen);
    }

    /** The values, as {@code CircuitBreakerConfig[name=value, ...]}. */
    @Override
    public String toString() {
        return "CircuitBreakerConfig[enabled=" + enabled + ", windowType=" + windowType + ", windowSize=" + windowSize
                + ", windowDuration=" + windowDuration + ", minimumCalls=" + minimumCalls + ", failureRateThreshold=" + failureRateThreshold
                + ", slowCallRateThreshold=" + slowCallRateThreshold + ", slowCallDuration=" + slowCallDuration
                + ", waitInOpen=" + waitInOpen + ", halfOpenCalls=" + halfOpenCalls
                + ", maxWaitInHalfOpen=" + maxWaitInHalfOpen + ", recordOn=" + recordOn
                + ", ignoreOn=" + ignoreOn + ", recordCalls=" + recordCalls + ", recordLatency=" + recordLatency
                + ", autoHalfOpen=" + autoHalfOpen + ", waitInOpenMultiplier=" + waitInOpenMultiplier
                + ", maxWaitInOpen=" + maxWaitInOpen + "]";
    }

    /** The values in declaration order, for {@link ResilienceSnapshot#toMap()}. */
    java.util.Map<String, Object> attributes() {
        java.util.Map<String, Object> values = new java.util.LinkedHashMap<>();
        values.put("enabled", enabled);
        values.put("windowType", windowType);
        values.put("windowSize", windowSize);
        values.put("windowDuration", windowDuration);
        values.put("minimumCalls", minimumCalls);
        values.put("failureRateThreshold", failureRateThreshold);
        values.put("slowCallRateThreshold", slowCallRateThreshold);
        values.put("slowCallDuration", slowCallDuration);
        values.put("waitInOpen", waitInOpen);
        values.put("halfOpenCalls", halfOpenCalls);
        values.put("maxWaitInHalfOpen", maxWaitInHalfOpen);
        values.put("recordOn", recordOn);
        values.put("ignoreOn", ignoreOn);
        values.put("recordCalls", recordCalls);
        values.put("recordLatency", recordLatency);
        values.put("autoHalfOpen", autoHalfOpen);
        values.put("waitInOpenMultiplier", waitInOpenMultiplier);
        values.put("maxWaitInOpen", maxWaitInOpen);
        return values;
    }
}
