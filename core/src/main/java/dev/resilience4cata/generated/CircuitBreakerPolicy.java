package dev.resilience4cata.generated;

import dev.resilience4cata.AdaptiveLimitFullException;
import dev.resilience4cata.BulkheadFullException;
import dev.resilience4cata.DeadlineExceededException;
import dev.resilience4cata.CallNotPermittedException;
import dev.resilience4cata.CircuitBreakerConfig;
import dev.resilience4cata.CircuitBreakerHandle;
import dev.resilience4cata.CircuitBreakerSnapshot;
import dev.resilience4cata.CircuitBreakerState;
import dev.resilience4cata.event.CircuitBreakerEvent;
import dev.resilience4cata.Classifier;
import dev.resilience4cata.RateLimitExceededException;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongSupplier;
import org.jspecify.annotations.Nullable;

/**
 * Circuit breaker for generated code: lock-free, and allocation-free except on state transitions
 * (and, for time-based windows, one bucket per second).
 *
 * <pre>{@code
 * long token = cb.acquire();
 * if (token < 0) throw cb.rejection();
 * long start = cb.startTimer();
 * try {
 *     R result = delegate.call();
 *     cb.onSuccess(token, start);
 *     return result;
 * } catch (Throwable e) {
 *     cb.onFailure(token, start, e);
 *     throw e;
 * }
 * }</pre>
 *
 * <p>The state is an immutable {@code Phase} object swapped with compare-and-set. Each phase has a
 * generation number, and {@link #acquire()} returns it as the token. Outcomes whose token belongs to
 * an older phase are dropped, so a call that started while closed cannot decide a half-open probe.
 *
 * <p><b>Quiet state.</b> While the breaker is closed and its count window holds only fast
 * successes, another fast success changes nothing. The {@code quiet} field then holds the closed
 * phase's generation, and {@link #acquire()} and {@link #onSuccess} only read that one field: no
 * phase or window access, no writes. Ordering keeps it correct:
 * <ul>
 *   <li>A failure is counted in the window <em>before</em> {@code quiet} is cleared, and every
 *       transition swaps the phase <em>before</em> clearing {@code quiet}.</li>
 *   <li>A success sets {@code quiet} <em>before</em> re-checking both the window and the phase, and
 *       undoes it if either changed.</li>
 * </ul>
 * So one of the two sides always sees the other. Other reads of {@code phase} and {@code quiet} are
 * opaque: every field they lead to is final, so the objects are safely published without acquire
 * barriers, which are not free on ARM.
 *
 * <p><b>Automatic half-open</b> ({@code autoHalfOpen}). Each transition to open schedules one task, on the
 * environment's delay timer, that moves that same open phase to half-open after {@code waitInOpen}: the same
 * compare-and-set as a call's, so the task and a call cannot both win, and a task whose opening is over (the
 * breaker was reset, forced open or opened again since) finds another phase and does nothing. The task holds the
 * breaker weakly. The half-open phase it creates is <em>waiting</em>: the first call swaps it for a started one of
 * the same generation, so {@code maxWaitInHalfOpen} counts from the first probe, as when a call moves the breaker.
 *
 * <p><b>Growing wait</b> ({@code waitInOpenMultiplier}, {@code maxWaitInOpen}). Each open phase carries its own wait,
 * and the half-open phase after it remembers that wait: opening from closed waits {@code waitInOpen}, opening again
 * from half-open waits the previous wait times the multiplier, capped. Closing forgets it, since a closed phase
 * carries none.
 */
public final class CircuitBreakerPolicy implements CircuitBreakerHandle {

    /** Returned by {@link #acquire()} when the call is not permitted. */
    public static final long REJECTED = -1L;

    private static final long NOT_QUIET = -1L;
    /**
     * Set in the quiet value of a breaker that counts its calls ({@code recordCalls}): the value is then negative,
     * so {@link #acquire()} takes its normal path and {@link #onSuccess}'s quiet test fails, and the success reaches
     * {@link #recordSuccess}, which counts it and then returns as quiet. Tokens are generations, never negative, so a
     * marked value is neither a token nor {@link #NOT_QUIET}.
     */
    private static final long COUNTED_QUIET = Long.MIN_VALUE;
    private static final VarHandle PHASE;
    private static final VarHandle QUIET;

    static {
        try {
            MethodHandles.Lookup lookup = MethodHandles.lookup();
            PHASE = lookup.findVarHandle(CircuitBreakerPolicy.class, "phase", Phase.class);
            QUIET = lookup.findVarHandle(CircuitBreakerPolicy.class, "quiet", long.class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private final String id;
    private final CircuitBreakerConfig config;
    private final boolean timeWindow;
    /** Calls of a count window, seconds of a time window. */
    private final int windowSize;
    private final int minimumCalls;
    private final float failureRateThreshold;
    private final float slowCallRateThreshold;
    private final boolean timed;
    /**
     * What the per-call paths read the clock for: {@link #NO_CLOCK}, {@link #LATENCY_ONLY} or {@link #SLOW_CALLS}.
     * One field for {@link #startTimer()} and {@link #slowBit}, so that a successful call reads one field, as before
     * {@code recordLatency}.
     */
    private final int clock;
    private static final int NO_CLOCK = 0;
    private static final int LATENCY_ONLY = 1;
    private static final int SLOW_CALLS = 2;
    /** {@code null} unless {@code recordCalls} or {@code recordLatency} is on. */
    private final @Nullable CallCounters calls;
    private final long slowCallNanos;
    private final long waitInOpenNanos;
    private final long maxWaitInHalfOpenNanos;
    /** Each opening from half-open waits this many times the previous wait, up to {@link #maxWaitInOpenNanos}. */
    private final double waitInOpenMultiplier;
    /** {@code maxWaitInOpen}, or {@link Long#MAX_VALUE} for no limit. */
    private final long maxWaitInOpenNanos;
    private final int halfOpenCalls;
    private final ClassValue<Outcome> classification;
    private final CallNotPermittedException rejection;
    private final LongSupplier ticker;
    private final @Nullable EventSink<CircuitBreakerEvent.StateTransition> transitions;
    private final @Nullable EventSink<CircuitBreakerEvent.Rejected> notPermitted;
    /** {@code null} unless {@code autoHalfOpen}: schedules the move to half-open when an opening's wait ends. */
    private final @Nullable PolicyEnvironment autoHalfOpen;

    // java:S3077: Phase objects are immutable, swapped whole by compare-and-set through the PHASE VarHandle.
    // java:S1845: the field and its VarHandle share a name, the usual VarHandle naming convention.
    @SuppressWarnings({"unused", "java:S3077", "java:S1845"}) // accessed through PHASE
    private volatile Phase phase;
    // java:S1845: the field and its VarHandle share a name, the usual VarHandle naming convention.
    @SuppressWarnings({"unused", "java:S1845"}) // accessed through QUIET
    private volatile long quiet = NOT_QUIET;

    /**
     * Creates a circuit breaker in its initial state: closed, or disabled if the configuration says so.
     *
     * @param id the breaker's id, used in the rejection message
     * @param config the configuration
     */
    CircuitBreakerPolicy(String id, CircuitBreakerConfig config) {
        this(id, config, PolicyEnvironment.DEFAULT);
    }

    CircuitBreakerPolicy(String id, CircuitBreakerConfig config, LongSupplier ticker) {
        this(id, config, PolicyEnvironment.forTest(ticker, RetryPolicy.Sleeper.NONE));
    }

    /**
     * Creates a circuit breaker in its initial state: closed, or disabled if the configuration says so.
     *
     * @param id the breaker's id, used in the rejection message
     * @param config the configuration
     * @param environment the clock to use
     */
    @SuppressWarnings("java:S2637") // phase is set, last: initialPhase reads the fields set before it
    @dev.resilience4cata.annotation.Internal
    public CircuitBreakerPolicy(String id, CircuitBreakerConfig config, PolicyEnvironment environment) {
        this.id = id;
        this.config = config;
        this.timeWindow = config.windowType() == CircuitBreakerConfig.WindowType.TIME;
        this.windowSize = timeWindow ? (int) config.windowDuration().getSeconds() : config.windowSize();
        this.minimumCalls = timeWindow ? config.minimumCalls() : Math.min(config.minimumCalls(), config.windowSize());
        // The windows compare in single precision, as before 0.13.0: the per-call path is unchanged.
        this.failureRateThreshold = (float) config.failureRateThreshold();
        this.slowCallRateThreshold = (float) config.slowCallRateThreshold();
        this.slowCallNanos = config.slowCallDuration().toNanos();
        this.timed = slowCallNanos > 0;
        this.calls = CallCounters.of(config.recordCalls(), config.recordLatency(), CallCounters.CIRCUIT_BREAKER);
        if (timed) {
            this.clock = SLOW_CALLS;
        } else {
            this.clock = config.recordLatency() ? LATENCY_ONLY : NO_CLOCK;
        }
        this.waitInOpenNanos = config.waitInOpen().toNanos();
        this.maxWaitInHalfOpenNanos = config.maxWaitInHalfOpen().toNanos();
        this.waitInOpenMultiplier = config.waitInOpenMultiplier();
        this.maxWaitInOpenNanos = config.maxWaitInOpen().isZero() ? Long.MAX_VALUE : config.maxWaitInOpen().toNanos();
        this.halfOpenCalls = config.halfOpenCalls();
        this.classification = new Classification(config.recordOn(), config.ignoreOn());
        this.rejection = new CallNotPermittedException(id);
        this.ticker = environment.ticker;
        this.transitions = environment.events.sink(CircuitBreakerEvent.StateTransition.class, id);
        this.notPermitted = environment.events.sink(CircuitBreakerEvent.Rejected.class, id);
        this.autoHalfOpen = config.autoHalfOpen() ? environment : null;
        this.phase = initialPhase(0);
    }

    @Override
    public String id() {
        return id;
    }

    @Override
    public CircuitBreakerConfig config() {
        return config;
    }

    @Override
    public CircuitBreakerState state() {
        return phase().state();
    }

    @Override
    public CircuitBreakerSnapshot snapshot() {
        Phase current = phase();
        int[] counts;
        int minimum;
        switch (current) {
            case Closed closed -> {
                counts = closed.window.counts(timeWindow ? ticker.getAsLong() : 0L);
                minimum = minimumCalls;
            }
            case HalfOpen halfOpen -> {
                counts = halfOpen.window.counts(0L);
                minimum = halfOpenCalls;
            }
            default -> {
                counts = new int[3];
                minimum = 1;
            }
        }
        int calls = counts[0];
        boolean evaluated = calls > 0 && calls >= minimum;
        double failureRate = evaluated ? counts[1] * 100.0 / calls : -1;
        double slowCallRate = evaluated && timed ? counts[2] * 100.0 / calls : -1;
        return new CircuitBreakerSnapshot(id, current.state(), failureRate, slowCallRate, calls, counts[1], counts[2]);
    }

    /** Returns the preallocated exception to throw when {@link #acquire()} returns {@link #REJECTED}. */
    public CallNotPermittedException rejection() {
        return rejection;
    }

    @Override
    public void forceOpen() {
        transitionFromAny(ForcedOpen::new);
    }

    @Override
    public void disable() {
        transitionFromAny(Disabled::new);
    }

    @Override
    public void reset() {
        transitionFromAny(this::initialPhase);
    }

    /**
     * Asks permission for one call.
     *
     * @return a token to pass to {@link #onSuccess} or {@link #onFailure}, or {@link #REJECTED}
     */
    public long acquire() {
        long quietToken = (long) QUIET.getOpaque(this);
        if (quietToken >= 0) {
            return quietToken;
        }
        Phase current = phase();
        if (current.kind == Phase.CLOSED || current.kind == Phase.DISABLED) {
            return current.generation;
        }
        return acquireSlow(current);
    }

    // java:S3776: one loop over the phase transitions, kept whole on the rejection/half-open call path.
    @SuppressWarnings("java:S3776")
    private long acquireSlow(Phase current) {
        while (true) {
            if (current instanceof Open open) {
                long now = ticker.getAsLong();
                if (now - open.openedAt < open.waitNanos) {
                    return rejected(CircuitBreakerState.OPEN, now);
                }
                Phase halfOpen = new HalfOpen(open.generation + 1, halfOpenCalls, now, open.waitNanos, false);
                if (!transition(current, halfOpen)) {
                    current = phase();
                    continue;
                }
                current = halfOpen;
            }
            if (current instanceof HalfOpen halfOpen) {
                if (halfOpen.waiting) {
                    // Moved to half-open by autoHalfOpen: the probes start with this call. Same generation, no
                    // transition: the state stays half-open, and no permit was taken from the waiting phase.
                    Phase started = new HalfOpen(halfOpen.generation, halfOpenCalls, ticker.getAsLong(),
                            halfOpen.lastWaitNanos, false);
                    PHASE.compareAndSet(this, current, started);
                    current = phase();
                    continue;
                }
                if (maxWaitInHalfOpenNanos > 0) {
                    long now = ticker.getAsLong();
                    if (now - halfOpen.startedAt >= maxWaitInHalfOpenNanos) {
                        // The probes took too long: open again.
                        transition(current, new Open(halfOpen.generation + 1, now, longer(halfOpen.lastWaitNanos)));
                        return rejected(CircuitBreakerState.OPEN, now);
                    }
                }
                // Never below zero: a rejected call must not use up a permit that an ignored probe gives back.
                AtomicInteger permits = halfOpen.permits;
                int left;
                do {
                    left = permits.get();
                    if (left <= 0) {
                        return rejected(CircuitBreakerState.HALF_OPEN, 0L);
                    }
                } while (!permits.compareAndSet(left, left - 1));
                return halfOpen.generation;
            }
            if (current.kind == Phase.FORCED_OPEN) {
                return rejected(CircuitBreakerState.FORCED_OPEN, 0L);
            }
            return current.generation;
        }
    }

    /**
     * Publishes {@link CircuitBreakerEvent.Rejected} if someone listens, and returns {@link #REJECTED}.
     * Without listeners this is one null check: no allocation and no clock read.
     *
     * @param now the clock reading the caller already has, or 0 to read it here (only when publishing)
     */
    private long rejected(CircuitBreakerState state, long now) {
        EventSink<CircuitBreakerEvent.Rejected> sink = notPermitted;
        if (sink != null) {
            sink.publish(new CircuitBreakerEvent.Rejected(id, now == 0L ? ticker.getAsLong() : now, state));
        }
        return REJECTED;
    }

    /**
     * Starts timing a call, for slow-call detection and {@code recordLatency}.
     *
     * @return a timestamp to pass to {@link #onSuccess} or {@link #onFailure}; reads the clock only
     *     if slow-call detection or {@code recordLatency} is on
     */
    public long startTimer() {
        return clock != NO_CLOCK ? ticker.getAsLong() : 0L;
    }

    @Override
    public dev.resilience4cata.@Nullable CallStats callStats() {
        return calls;
    }

    /** Counts a call for {@code recordCalls}; nothing when it is off. Per-call paths check {@link #calls} first. */
    private void count(int outcome, long start) {
        CallCounters counters = calls;
        if (counters != null) {
            counters.record(outcome, start, ticker);
        }
    }

    /**
     * Records a call that returned normally.
     *
     * @param token the value returned by {@link #acquire()}
     * @param start the value returned by {@link #startTimer()}
     */
    public void onSuccess(long token, long start) {
        int slow = slowBit(start);
        if (slow == 0 && token == (long) QUIET.getOpaque(this)) {
            return; // quiet: one more fast success changes nothing (a breaker that counts never matches here)
        }
        recordSuccess(token, slow, start);
    }

    /**
     * A success that is not quiet, or a quiet one of a breaker that counts: counted for {@code recordCalls}, then
     * recorded unless quiet. Counting adds nothing to the quiet path above: a breaker that counts publishes its quiet
     * value marked with {@link #COUNTED_QUIET}, which that path never matches.
     */
    private void recordSuccess(long token, int slow, long start) {
        if (calls != null) {
            count(CallCounters.CB_SUCCESS, start);
            if (slow == 0 && (token | COUNTED_QUIET) == (long) QUIET.getOpaque(this)) {
                return; // quiet, and counted
            }
        }
        record(token, slow);
    }

    /**
     * Records a call that threw.
     *
     * @param token the value returned by {@link #acquire()}
     * @param start the value returned by {@link #startTimer()}
     * @param failure the exception thrown by the call
     */
    public void onFailure(long token, long start, Throwable failure) {
        Outcome classified = classification.get(failure.getClass());
        if (calls != null) {
            count(counted(classified), start);
        }
        switch (classified) {
            case FAILURE -> record(token, SlidingWindow.FAILURE | slowBit(start));
            case SUCCESS -> record(token, slowBit(start));
            case IGNORED -> release(token);
        }
    }

    /** The {@link CallCounters#CIRCUIT_BREAKER} outcome of an exception the lists classified. */
    private static int counted(Outcome classified) {
        return switch (classified) {
            case FAILURE -> CallCounters.CB_FAILURE;
            case SUCCESS -> CallCounters.CB_SUCCESS;
            case IGNORED -> CallCounters.CB_IGNORED;
        };
    }

    /**
     * Records a call that threw, for a method with a {@link Classifier}: the classifier's verdict
     * replaces {@code recordOn}, while {@code ignoreOn} still wins over it.
     *
     * @param token the value returned by {@link #acquire()}
     * @param start the value returned by {@link #startTimer()}
     * @param failure the exception thrown by the call
     * @param outcome what the method's classifier returned for {@code failure}
     */
    public void onFailure(long token, long start, Throwable failure, Classifier.Outcome outcome) {
        onResult(token, start, classification.get(failure.getClass()) == Outcome.IGNORED
                ? Classifier.Outcome.IGNORE : outcome);
    }

    /**
     * Records a call that returned normally, for a method with a {@link Classifier}: the result is
     * recorded as the classifier said. {@code IGNORE} records nothing and gives a half-open probe
     * permit back; a {@code SUCCESS} costs the same as {@link #onSuccess}.
     *
     * @param token the value returned by {@link #acquire()}
     * @param start the value returned by {@link #startTimer()}
     * @param outcome what the method's classifier returned for the result
     */
    public void onResult(long token, long start, Classifier.Outcome outcome) {
        switch (outcome) {
            case SUCCESS -> onSuccess(token, start);
            case FAILURE -> {
                if (calls != null) {
                    count(CallCounters.CB_FAILURE, start);
                }
                record(token, SlidingWindow.FAILURE | slowBit(start));
            }
            case IGNORE -> {
                if (calls != null) {
                    count(CallCounters.CB_IGNORED, start);
                }
                release(token);
            }
        }
    }

    /**
     * The asynchronous form for a streaming call (a method that returns a {@code Flux}): as
     * {@link #executeAsync(AsyncCall)}, one call per attempt recorded when the stream ends, but a slow
     * call is one whose first element (or end, if it has none) took {@code slowCallDuration} or more:
     * a stream's length says nothing about the dependency. A stream cancelled after its first element
     * ({@code next()}, {@code take(1)}) is a success, since the dependency answered and the subscriber
     * stopped reading; one cancelled before it is not recorded.
     *
     * @param call the next layer
     * @param elements the streaming call, told of this attempt's listener before {@code call} starts
     * @param <T> the result type
     * @return a future that completes with the call's outcome, or fails with {@link CallNotPermittedException}
     */
    public <T extends @Nullable Object> CompletableFuture<T> executeStreamAsync(AsyncCall<T> call, Elements elements) {
        if (!timed) {
            return executeUntimedStreamAsync(call, elements);
        }
        long token = acquire();
        if (token < 0) {
            return CompletableFuture.failedFuture(rejection());
        }
        long started = ticker.getAsLong();
        FirstElement first = new FirstElement(ticker);
        elements.listen(first, false);
        CompletionStage<T> stage = AsyncSupport.call(call);
        if (AsyncSupport.succeeded(stage)) { // ended during its subscription
            count(CallCounters.CB_SUCCESS, started);
            int slow = first.time() - started >= slowCallNanos ? SlidingWindow.SLOW : 0;
            if (slow != 0 || token != (long) QUIET.getOpaque(this)) {
                record(token, slow);
            }
            return AsyncSupport.copy(stage);
        }
        LinkedFuture<T> result = new LinkedFuture<>(stage);
        stage.whenComplete((value, failure) -> {
            int slow = first.time() - started >= slowCallNanos ? SlidingWindow.SLOW : 0;
            if (failure == null) {
                count(CallCounters.CB_SUCCESS, started);
                if (slow != 0 || token != (long) QUIET.getOpaque(this)) {
                    record(token, slow);
                }
                result.complete(value);
            } else if (result.cancelling()) {
                if (!elements.emitted()) {
                    release(token);
                } else {
                    count(CallCounters.CB_SUCCESS, started);
                    if (slow != 0 || token != (long) QUIET.getOpaque(this)) {
                        record(token, slow); // it answered, and the subscriber stopped reading
                    }
                }
            } else {
                Throwable cause = AsyncSupport.unwrap(failure);
                count(counted(classification.get(cause.getClass())), started);
                switch (classification.get(cause.getClass())) {
                    case FAILURE -> record(token, SlidingWindow.FAILURE | slow);
                    case SUCCESS -> record(token, slow);
                    case IGNORED -> release(token);
                }
                result.fail(cause);
            }
        });
        return result;
    }

    private int slowBit(long start) {
        return clock == SLOW_CALLS && ticker.getAsLong() - start >= slowCallNanos ? SlidingWindow.SLOW : 0;
    }

    /**
     * {@link #executeStreamAsync} without slow-call detection: no clock and no listener, as a stream's only
     * difference from {@link #executeAsync(AsyncCall)} is what a cancel after its first element means.
     */
    private <T extends @Nullable Object> CompletableFuture<T> executeUntimedStreamAsync(AsyncCall<T> call,
            Elements elements) {
        long token = acquire();
        if (token < 0) {
            return CompletableFuture.failedFuture(rejection());
        }
        long started = startTimer(); // reads the clock only for recordLatency: this path has no slow-call detection
        CompletionStage<T> stage = AsyncSupport.call(call);
        if (AsyncSupport.succeeded(stage)) { // ended during its subscription
            onSuccess(token, started);
            return AsyncSupport.copy(stage);
        }
        LinkedFuture<T> result = new LinkedFuture<>(stage);
        stage.whenComplete((value, failure) -> {
            if (failure == null) {
                onSuccess(token, started);
                result.complete(value);
            } else if (result.cancelling()) {
                if (elements.emitted()) {
                    onSuccess(token, started); // it answered, and the subscriber stopped reading
                } else {
                    release(token);
                }
            } else {
                Throwable cause = AsyncSupport.unwrap(failure);
                onFailure(token, started, cause);
                result.fail(cause);
            }
        });
        return result;
    }

    // java:S3776: per-call method kept in one piece for JIT inlining (see CLAUDE.md on per-call methods).
    // java:S6213: record is only a contextual keyword; it is the natural verb and harmless as a method name.
    @SuppressWarnings({"java:S3776", "java:S6213"})
    private void record(long token, int outcome) {
        Phase current = phase();
        if (current.generation != token) {
            return; // the call started in an earlier phase
        }
        if (current instanceof Closed closed) {
            long now = timeWindow ? ticker.getAsLong() : 0L;
            int changes = closed.window.record(outcome, now);
            if (outcome != 0) {
                clearQuiet(); // after the failure is counted
            } else if ((changes & SlidingWindow.MAYBE_QUIET) != 0 && closed.window.onlyFastSuccesses()) {
                publishQuiet(closed, token);
            }
            if ((changes & SlidingWindow.EVALUATE) != 0
                    && closed.window.exceeds(minimumCalls, failureRateThreshold, slowCallRateThreshold, timed, now)) {
                openFrom(closed, now);
            }
        } else if (current instanceof HalfOpen halfOpen) {
            halfOpen.window.record(outcome, 0L);
            if (halfOpen.window.completed() == halfOpenCalls) {
                evaluateHalfOpen(halfOpen);
            }
        }
        // Open, forced open, disabled: nothing is recorded.
    }

    /**
     * Sets the quiet state, then re-checks the window and the phase: if a failure was counted or the
     * phase changed meanwhile, the other side may already have cleared {@code quiet}, so undo.
     */
    private void publishQuiet(Closed closed, long token) {
        long quiet = calls == null ? token : token | COUNTED_QUIET;
        QUIET.setVolatile(this, quiet);
        if (!closed.window.onlyFastSuccesses() || PHASE.getVolatile(this) != closed) {
            QUIET.compareAndSet(this, quiet, NOT_QUIET);
        }
    }

    /** Test seam: the quiet value, {@link #NOT_QUIET} when not quiet. */
    long quietForTest() {
        return (long) QUIET.getVolatile(this);
    }

    /** Test seam: the current phase object, to replay a late {@link #publishQuiet} after a transition. */
    Object phaseForTest() {
        return phase();
    }

    /** Test seam: runs {@link #publishQuiet} as a success that read {@code closedPhase} earlier would. */
    void publishQuietForTest(Object closedPhase, long token) {
        publishQuiet((Closed) closedPhase, token);
    }

    /** An ignored probe gives its permit back, so that another call can probe instead. */
    private void release(long token) {
        Phase current = phase();
        if (current.generation == token && current instanceof HalfOpen halfOpen) {
            halfOpen.permits.incrementAndGet();
        }
    }

    private void evaluateHalfOpen(HalfOpen halfOpen) {
        Phase next = halfOpen.window.exceeds(halfOpenCalls, failureRateThreshold, slowCallRateThreshold, timed, 0L)
                ? new Open(halfOpen.generation + 1, ticker.getAsLong(), longer(halfOpen.lastWaitNanos))
                : new Closed(halfOpen.generation + 1, newWindow());
        transition(halfOpen, next);
    }

    /** Opens a closed breaker, for {@code waitInOpen}: a cold method, so that {@link #record} stays small. */
    private void openFrom(Closed closed, long now) {
        transition(closed, new Open(closed.generation + 1, timeWindow ? now : ticker.getAsLong(), waitInOpenNanos));
    }

    /**
     * The wait of an opening from half-open: the previous one times {@code waitInOpenMultiplier}, at most
     * {@code maxWaitInOpen}. Only on a transition, never per call.
     */
    private long longer(long previousWaitNanos) {
        double next = previousWaitNanos * waitInOpenMultiplier;
        return next >= maxWaitInOpenNanos ? maxWaitInOpenNanos : (long) next;
    }

    private Phase initialPhase(long generation) {
        return config.enabled() ? new Closed(generation, newWindow()) : new Disabled(generation);
    }

    private SlidingWindow newWindow() {
        return timeWindow ? new TimeWindow(windowSize, ticker.getAsLong()) : new CountWindow(windowSize, false);
    }

    /**
     * Swaps the phase, then clears the quiet state, which only a closed phase can have. The thread whose
     * compare-and-set wins publishes the transition, after the new phase is in place: exactly once.
     */
    private boolean transition(Phase from, Phase to) {
        if (PHASE.compareAndSet(this, from, to)) {
            clearQuiet();
            EventSink<CircuitBreakerEvent.StateTransition> sink = transitions;
            if (sink != null) {
                sink.publish(new CircuitBreakerEvent.StateTransition(id, ticker.getAsLong(), from.state(), to.state()));
            }
            if (to instanceof Open open && autoHalfOpen != null) {
                scheduleHalfOpen(open); // after the event: a wait of zero must not publish half-open first
            }
            return true;
        }
        return false;
    }

    /**
     * Schedules {@link HalfOpenAfterWait} for this opening. With the library's timers it fires on a new virtual
     * thread with the class loader of the thread that opened the breaker; with a manual ticker, on the thread that
     * advances it past the wait.
     */
    private void scheduleHalfOpen(Open open) {
        PolicyEnvironment environment = autoHalfOpen;
        if (environment != null) {
            environment.later(open.waitNanos, Threads.callers(), new HalfOpenAfterWait(this, open));
        }
    }

    /** Moves {@code open} to a waiting half-open phase, unless the breaker has left it already. */
    void halfOpenAfterWait(Object open) {
        Phase current = phase();
        if (current == open) {
            transition(current, new HalfOpen(current.generation + 1, halfOpenCalls, ticker.getAsLong(),
                    ((Open) current).waitNanos, true));
        }
    }

    /**
     * The task of one opening, for {@code autoHalfOpen}. It holds the breaker weakly, so that a breaker dropped while
     * open is collected; its task then fires and does nothing.
     */
    private static final class HalfOpenAfterWait implements Runnable {
        private final java.lang.ref.WeakReference<CircuitBreakerPolicy> breaker;
        private final Open open;

        HalfOpenAfterWait(CircuitBreakerPolicy breaker, Open open) {
            this.breaker = new java.lang.ref.WeakReference<>(breaker);
            this.open = open;
        }

        @Override
        public void run() {
            CircuitBreakerPolicy policy = breaker.get();
            if (policy != null) {
                policy.halfOpenAfterWait(open);
            }
        }
    }

    /** Test seam: runs {@link #acquire()}'s slow path as a call that read {@code stalePhase} earlier would. */
    long acquireAfterForTest(Object stalePhase) {
        return acquireSlow((Phase) stalePhase);
    }

    private void transitionFromAny(java.util.function.LongFunction<Phase> next) {
        while (true) {
            Phase current = phase();
            if (transition(current, next.apply(current.generation + 1))) {
                return;
            }
        }
    }

    /** Writes only on a change: {@code quiet} shares a cache line with {@code phase}, which every call reads. */
    private void clearQuiet() {
        if ((long) QUIET.getVolatile(this) != NOT_QUIET) {
            QUIET.setVolatile(this, NOT_QUIET);
        }
    }

    private Phase phase() {
        return (Phase) PHASE.getOpaque(this);
    }

    /** Recounts the closed count window's slots; used by tests when no thread is recording. */
    int[] closedWindowCounts() {
        Phase current = phase();
        if (!(current instanceof Closed closed) || !(closed.window instanceof CountWindow window)) {
            throw new IllegalStateException("not closed with a count window: " + current.state());
        }
        int[] recount = window.recount();
        return new int[] {window.calls(), window.failures(), window.slowCalls(), recount[0], recount[1], recount[2]};
    }

    private enum Outcome { SUCCESS, FAILURE, IGNORED }

    private abstract static sealed class Phase {
        static final int CLOSED = 0;
        static final int OPEN = 1;
        static final int HALF_OPEN = 2;
        static final int FORCED_OPEN = 3;
        static final int DISABLED = 4;

        final int kind;
        final long generation;

        Phase(int kind, long generation) {
            this.kind = kind;
            this.generation = generation;
        }

        abstract CircuitBreakerState state();
    }

    private static final class Closed extends Phase {
        final SlidingWindow window;

        Closed(long generation, SlidingWindow window) {
            super(CLOSED, generation);
            this.window = window;
        }

        @Override
        CircuitBreakerState state() {
            return CircuitBreakerState.CLOSED;
        }
    }

    private static final class Open extends Phase {
        final long openedAt;
        /** This opening's wait: {@code waitInOpen}, or longer after openings from half-open. */
        final long waitNanos;

        Open(long generation, long openedAt, long waitNanos) {
            super(OPEN, generation);
            this.openedAt = openedAt;
            this.waitNanos = waitNanos;
        }

        @Override
        CircuitBreakerState state() {
            return CircuitBreakerState.OPEN;
        }
    }

    private static final class HalfOpen extends Phase {
        final AtomicInteger permits;
        final CountWindow window;
        final long startedAt;
        /** The wait of the opening before it, which an opening from here makes longer. */
        final long lastWaitNanos;
        /** Created by {@code autoHalfOpen}, no probe yet: the first call replaces it with a started phase. */
        final boolean waiting;

        HalfOpen(long generation, int probes, long startedAt, long lastWaitNanos, boolean waiting) {
            super(HALF_OPEN, generation);
            this.permits = new AtomicInteger(probes);
            this.window = new CountWindow(probes, true);
            this.startedAt = startedAt;
            this.lastWaitNanos = lastWaitNanos;
            this.waiting = waiting;
        }

        @Override
        CircuitBreakerState state() {
            return CircuitBreakerState.HALF_OPEN;
        }
    }

    private static final class ForcedOpen extends Phase {
        ForcedOpen(long generation) {
            super(FORCED_OPEN, generation);
        }

        @Override
        CircuitBreakerState state() {
            return CircuitBreakerState.FORCED_OPEN;
        }
    }

    private static final class Disabled extends Phase {
        Disabled(long generation) {
            super(DISABLED, generation);
        }

        @Override
        CircuitBreakerState state() {
            return CircuitBreakerState.DISABLED;
        }
    }

    /**
     * Caches, per exception class, how it is counted. A local rejection ({@link #isLocalRejection}) is
     * always ignored; then {@code ignoreOn} wins over {@code recordOn}.
     */
    private static final class Classification extends ClassValue<Outcome> {
        private final List<Class<? extends Throwable>> recordOn;
        private final List<Class<? extends Throwable>> ignoreOn;

        Classification(List<Class<? extends Throwable>> recordOn, List<Class<? extends Throwable>> ignoreOn) {
            this.recordOn = recordOn;
            this.ignoreOn = ignoreOn;
        }

        @Override
        protected Outcome computeValue(Class<?> type) {
            if (isLocalRejection(type)) {
                return Outcome.IGNORED;
            }
            for (Class<? extends Throwable> ignore : ignoreOn) {
                if (ignore.isAssignableFrom(type)) {
                    return Outcome.IGNORED;
                }
            }
            for (Class<? extends Throwable> recorded : recordOn) {
                if (recorded.isAssignableFrom(type)) {
                    return Outcome.FAILURE;
                }
            }
            return Outcome.SUCCESS;
        }
    }

    /**
     * Whether a failure is a rejection by a local limit (a full bulkhead, a rate limiter or an adaptive
     * limit) or by a deadline that passed before the call started: this application's own load or the
     * caller's time, not a failure of the dependency, so the breaker never records
     * it, whatever {@code recordOn}, {@code ignoreOn} or a classifier say. A breaker's own
     * {@code CallNotPermittedException} is not one: an open breaker further in means the dependency
     * is failing.
     */
    static boolean isLocalRejection(Class<?> type) {
        return BulkheadFullException.class.isAssignableFrom(type)
                || RateLimitExceededException.class.isAssignableFrom(type)
                || AdaptiveLimitFullException.class.isAssignableFrom(type)
                || DeadlineExceededException.class.isAssignableFrom(type);
    }

    /**
     * Runs an asynchronous call through the breaker: the call is recorded when its stage completes, and
     * a rejection is a failed future. Used by generated code for methods that return a stage. Cancelling
     * the returned future cancels the stage, and the call is not recorded (as if ignored).
     *
     * @param call the next layer
     * @param <T> the result type
     * @return a future that completes with the call's outcome
     */
    public <T extends @Nullable Object> CompletableFuture<T> executeAsync(AsyncCall<T> call) {
        long token = acquire();
        if (token < 0) {
            return CompletableFuture.failedFuture(rejection());
        }
        long started = startTimer();
        CompletionStage<T> stage = AsyncSupport.call(call);
        if (AsyncSupport.succeeded(stage)) { // done already (a value there at once): no link, no callback
            onSuccess(token, started);
            return AsyncSupport.copy(stage);
        }
        LinkedFuture<T> result = new LinkedFuture<>(stage);
        stage.whenComplete((value, failure) -> {
            if (failure == null) {
                onSuccess(token, started);
                result.complete(value);
            } else if (result.cancelling()) {
                release(token); // cancelled by the caller: not a failure of the dependency
            } else {
                Throwable cause = AsyncSupport.unwrap(failure);
                onFailure(token, started, cause);
                result.fail(cause);
            }
        });
        return result;
    }

    /**
     * Same as {@link #executeAsync(AsyncCall)}, with a classifier that decides how results and exceptions
     * are recorded (see {@link #onResult} and {@link #onFailure(long, long, Throwable, Classifier.Outcome)}).
     * An exception thrown by the classifier is recorded as a failure and fails the future.
     *
     * @param call the next layer
     * @param classifier the method's classifier
     * @param <T> the result type
     * @return a future that completes with the call's outcome
     */
    public <T extends @Nullable Object> CompletableFuture<T> executeAsync(AsyncCall<T> call, Classifier<? super T> classifier) {
        return executeAsync(call, classifier, false);
    }

    /**
     * Same as {@link #executeAsync(AsyncCall, Classifier)}; with {@code insideRetry}, an exception thrown by
     * the classifier fails the future wrapped in a {@link ClassifierFailure}, so that the retry around this
     * breaker ends the call with it instead of classifying it as the call's failure.
     *
     * @param call the next layer
     * @param classifier the method's classifier
     * @param insideRetry {@code true} if a retry runs this breaker (it unwraps the {@code ClassifierFailure})
     * @param <T> the result type
     * @return a future that completes with the call's outcome
     */
    @SuppressWarnings("java:S1181") // a classifier failure of any kind must fail the call's future, not escape
    public <T extends @Nullable Object> CompletableFuture<T> executeAsync(AsyncCall<T> call, Classifier<? super T> classifier,
            boolean insideRetry) {
        long token = acquire();
        if (token < 0) {
            return CompletableFuture.failedFuture(rejection());
        }
        long started = startTimer();
        CompletionStage<T> stage = AsyncSupport.call(call);
        LinkedFuture<T> result = new LinkedFuture<>(stage);
        stage.whenComplete((value, failure) -> {
            if (failure != null && result.cancelling()) {
                release(token); // cancelled by the caller: not a failure of the dependency, nothing to classify
                return;
            }
            Throwable cause = failure == null ? null : AsyncSupport.unwrap(failure);
            Classifier.Outcome outcome;
            try {
                outcome = classifier.classify(cause == null ? value : null, cause);
            } catch (Throwable classifierFailure) {
                onResult(token, started, Classifier.Outcome.FAILURE);
                result.fail(insideRetry ? new ClassifierFailure(classifierFailure) : classifierFailure);
                return;
            }
            if (cause == null) {
                onResult(token, started, outcome);
                result.complete(value);
            } else {
                onFailure(token, started, cause, outcome);
                result.fail(cause);
            }
        });
        return result;
    }
}
