package dev.resilience4cata.generated;

import dev.resilience4cata.CallTimeoutException;
import dev.resilience4cata.DeadlineExceededException;
import dev.resilience4cata.Ticker;
import dev.resilience4cata.TimeoutConfig;
import dev.resilience4cata.event.TimeoutEvent;
import dev.resilience4cata.internal.Deadlines;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Future;
import java.util.function.BiConsumer;
import java.util.function.LongSupplier;
import org.jspecify.annotations.Nullable;

/**
 * Timeout for generated code. The call runs on the caller's thread; the shared {@link Watchdog}
 * interrupts that thread if the call runs past its timeout.
 *
 * <pre>{@code
 * TimeoutPolicy.Scope scope = timeout.enter();
 * R result;
 * try {
 *     result = delegate.call();
 * } catch (Throwable e) {
 *     timeout.failed(scope, e);   // throws CallTimeoutException if the call had timed out
 *     throw e;
 * }
 * timeout.succeeded(scope);       // same
 * return result;
 * }</pre>
 *
 * <p>Each scope moves through {@code RUNNING → INTERRUPTING → TIMED_OUT} on the watchdog's side, or
 * {@code RUNNING → IDLE} on the caller's side, with compare-and-set. Scopes are reused by later calls
 * on the same thread, so the state is stamped with a call number: a watchdog that read an earlier
 * call's state cannot interrupt the next call by mistake. If the call ends while the
 * watchdog is interrupting it, the caller waits for {@code TIMED_OUT}, then clears the interrupt:
 * an interrupt sent by the watchdog never reaches later work. (An unrelated interrupt that arrives at
 * that same moment is cleared too.)
 */
public final class TimeoutPolicy implements dev.resilience4cata.TimeoutHandle {

    static final long IDLE = 0;
    static final long RUNNING = 1;
    static final long INTERRUPTING = 2;
    static final long TIMED_OUT = 3;
    private static final long STATE_BITS = 3;

    private static final VarHandle STATE;
    /** What {@link #openTotal} returns when it installed nothing. */
    private static final Object NOT_OPENED = new Object();

    static {
        try {
            STATE = MethodHandles.lookup().findVarHandle(Scope.class, "stamp", long.class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private final String id;
    private final TimeoutConfig config;
    private final boolean enabled;
    private final long timeoutNanos;
    private final @Nullable Watchdog watchdog; // null when the timeout is disabled
    private final TimeoutTimer.@Nullable Lane lane;
    /** A manual ticker that schedules async deadlines instead of {@link #lane}; {@code null} in production. */
    private final @Nullable Ticker manual;
    private final java.util.function.LongSupplier ticker;
    private final @Nullable EventSink<TimeoutEvent.TimedOut> timedOut;
    private final PolicyEnvironment environment;
    /**
     * {@code null} unless {@code recordCalls} or {@code recordLatency} is on and the timeout is enabled; shared by the
     * call sites with this id, which the first one's keys decide.
     */
    private final @Nullable CallCounters calls;
    /** {@code recordLatency} on an enabled timeout: calls read the clock when they start and end. */
    private final boolean latency;
    private final DeadlineExceededException deadlineRejection;
    private final long totalNanos; // 0: no total

    /**
     * Creates a timeout policy that uses the shared watchdog.
     *
     * @param id the policy's id, used in the exception message
     * @param config the configuration
     */
    TimeoutPolicy(String id, TimeoutConfig config) {
        this(id, config, config.enabled() ? Watchdog.shared() : null);
    }

    /**
     * Creates a timeout policy.
     *
     * @param id the policy's id, used in the exception message
     * @param config the configuration
     * @param environment the watchdog and timer to use
     */
    @dev.resilience4cata.annotation.Internal
    public TimeoutPolicy(String id, TimeoutConfig config, PolicyEnvironment environment) {
        this(id, config, environment, null);
    }

    /**
     * Creates a timeout policy for a call site that shares its id with call sites created before it. Unlike the other
     * policies, each call site has its own timeout, but the calls of every call site with one id are counted
     * together, in {@code first}'s counters: {@code first}'s {@code recordCalls} and {@code recordLatency} decide.
     *
     * @param id the policy's id, used in the exception message
     * @param config the configuration
     * @param environment the watchdog and timer to use
     * @param first the first call site's timeout with this id, or {@code null} if this is the first
     * @since 1.4.0
     */
    @dev.resilience4cata.annotation.Internal
    public TimeoutPolicy(String id, TimeoutConfig config, PolicyEnvironment environment, @Nullable TimeoutPolicy first) {
        this(id, config, config.enabled() ? environment.watchdog() : null,
                config.enabled() ? environment.timeoutTimer() : null, config.enabled() ? environment.manual : null,
                environment, first);
    }

    TimeoutPolicy(String id, TimeoutConfig config, @Nullable Watchdog watchdog) {
        this(id, config, watchdog, config.enabled() ? TimeoutTimer.shared() : null);
    }

    TimeoutPolicy(String id, TimeoutConfig config, @Nullable Watchdog watchdog, @Nullable TimeoutTimer timer) {
        this(id, config, watchdog, timer, null, PolicyEnvironment.DEFAULT, null);
    }

    /** For tests: a manual watchdog and timer, and the listeners of {@code events}. */
    TimeoutPolicy(String id, TimeoutConfig config, @Nullable Watchdog watchdog, @Nullable TimeoutTimer timer,
            PolicyEnvironment events) {
        this(id, config, watchdog, timer, null, events, null);
    }

    private TimeoutPolicy(String id, TimeoutConfig config, @Nullable Watchdog watchdog, @Nullable TimeoutTimer timer,
            @Nullable Ticker manual, PolicyEnvironment environment, @Nullable TimeoutPolicy first) {
        this.id = id;
        this.environment = environment;
        this.ticker = environment.ticker;
        this.timedOut = environment.events.sink(TimeoutEvent.TimedOut.class, id);
        this.manual = manual;
        this.config = config;
        this.enabled = config.enabled();
        this.timeoutNanos = config.timeout().toNanos();
        CallCounters counters = first != null ? first.calls
                : CallCounters.of(config.recordCalls(), config.recordLatency(), CallCounters.TIMEOUT);
        this.calls = config.enabled() ? counters : null;
        this.latency = calls != null && calls.timed();
        this.deadlineRejection = new DeadlineExceededException(id);
        this.totalNanos = config.total().toNanos();
        this.watchdog = watchdog;
        if (watchdog != null) {
            watchdog.requireTimeout(this, timeoutNanos);
        }
        this.lane = timer == null ? null : timer.lane(timeoutNanos); // no thread starts until the first async call
    }

    @Override
    public String id() {
        return id;
    }

    @Override
    public TimeoutConfig config() {
        return config;
    }

    @Override
    public dev.resilience4cata.TimeoutSnapshot snapshot() {
        return new dev.resilience4cata.TimeoutSnapshot(id, config);
    }

    @Override
    public dev.resilience4cata.@Nullable CallStats callStats() {
        return calls;
    }

    /** When a call starts, for {@code recordLatency}: reads the clock only when it is on. */
    private long begin() {
        return latency ? ticker.getAsLong() : 0L;
    }

    /** Counts a call that ended with {@code outcome}, for {@code recordCalls} and {@code recordLatency}. */
    private void count(int outcome, long start) {
        CallCounters counters = calls;
        if (counters != null) {
            counters.record(outcome, start, ticker);
        }
    }

    /**
     * Starts timing a call on the current thread.
     *
     * @return the scope to pass to {@link #succeeded} or {@link #failed}; {@code null} when disabled
     */
    public @Nullable Scope enter() {
        if (!enabled) {
            return null;
        }
        Deadlines.Expiry deadline = Deadlines.current();
        long limit = deadline == null ? timeoutNanos : limitWithin(deadline);
        Watchdog dog = watchdog;
        Scope scope = dog.scopes().push();
        scope.start = dog.now();
        // The start can be up to one step of the coarse clock old: the watchdog adds that slack itself.
        scope.limit = limit;
        if (latency) {
            scope.begin = ticker.getAsLong();
        }
        long running = (++scope.calls << 2) | RUNNING;
        scope.running = running;
        STATE.setRelease(scope, running); // publishes start and limit to the watchdog
        return scope;
    }

    /**
     * The limit of a call made with a {@link dev.resilience4cata.Deadline}: the smaller of the timeout and the time
     * left. Throws {@link #deadlineExceeded()} when none is left, before anything is pushed or called. Out of
     * {@link #enter} and {@link #executeAsync}, so that calls without a deadline do not carry it.
     */
    private long limitWithin(Deadlines.Expiry deadline) {
        long left = deadline.remainingNanos();
        if (left <= 0) {
            throw deadlineExceeded();
        }
        return Math.min(left, timeoutNanos);
    }

    /**
     * Opens the deadline of {@code @Timeout(total = ...)} around the rest of a call, on the current thread: called by
     * generated code inside the fallback and outside the retry, then {@link #closeTotal} in a {@code finally}. The
     * nearer of {@code total} from now and the caller's deadline applies. A call whose caller's deadline has already
     * passed fails here, so the fallback sees it. Does nothing more when the timeout is disabled or has no
     * {@code total} as configured.
     *
     * @return what {@link #closeTotal} restores
     * @throws DeadlineExceededException if the caller's deadline has passed
     * @since 1.4.0
     */
    public @Nullable Object openTotal() {
        Deadlines.Expiry caller = Deadlines.current();
        if (caller != null && caller.remainingNanos() <= 0) {
            throw deadlineExceeded();
        }
        if (!enabled || totalNanos == 0) {
            return NOT_OPENED;
        }
        LongSupplier clock = ticker;
        Deadlines.Expiry own = new Deadlines.Expiry(clock, clock.getAsLong() + totalNanos, this, caller);
        return Deadlines.install(caller != null && caller.remainingNanos() < totalNanos ? caller : own);
    }

    /**
     * Closes what {@link #openTotal} opened: the caller's deadline applies again.
     *
     * @param opened what {@link #openTotal} returned
     * @since 1.4.0
     */
    public void closeTotal(@Nullable Object opened) {
        if (opened != NOT_OPENED) {
            Deadlines.restore((Deadlines.Expiry) opened);
        }
    }

    /**
     * The asynchronous form of {@link #openTotal} and {@link #closeTotal}: starts {@code call} inside the deadline of
     * {@code total}. The policies in it capture the deadline when they start, so the attempts that start later on other
     * threads see it too.
     *
     * @param call the rest of the call: the retry, hedge or other policies inside the fallback
     * @param <T> the result type
     * @return the call's future, or a failed one if the caller's deadline has passed
     * @since 1.4.0
     */
    public <T extends @Nullable Object> CompletableFuture<T> executeTotalAsync(AsyncCall<T> call) {
        Object opened;
        try {
            opened = openTotal();
        } catch (DeadlineExceededException passed) {
            return CompletableFuture.failedFuture(passed);
        }
        try {
            CompletionStage<T> stage = AsyncSupport.call(call);
            return stage instanceof CompletableFuture<T> future ? future : stage.toCompletableFuture();
        } finally {
            closeTotal(opened);
        }
    }

    /** The rejection of a call that starts after its deadline: one preallocated instance per timeout. */
    DeadlineExceededException deadlineExceeded() {
        return deadlineRejection;
    }

    /**
     * Ends a call that returned normally.
     *
     * @param scope the value returned by {@link #enter()}
     * @throws CallTimeoutException if the call ran out of time
     */
    public void succeeded(@Nullable Scope scope) {
        if (scope != null) {
            end(scope, null);
        }
    }

    /**
     * Ends a call that threw. Returns normally if the call had not timed out; the caller then rethrows.
     *
     * @param scope the value returned by {@link #enter()}
     * @param failure what the call threw
     * @throws CallTimeoutException if the call ran out of time, with {@code failure} as its cause
     */
    public void failed(@Nullable Scope scope, Throwable failure) {
        if (scope != null) {
            end(scope, failure);
        }
    }

    private void end(Scope scope, @Nullable Throwable failure) {
        long running = scope.running;
        long call = running & ~STATE_BITS;
        // Acquire is enough for RUNNING -> IDLE; the release half of a full-fence CAS is not needed.
        // - Who wins is decided by atomicity alone: the watchdog interrupts only after its own CAS from
        //   this exact stamp (call number + RUNNING) succeeded, and both CASes act on one location, so
        //   exactly one succeeds. A watchdog that read an earlier call's stamp fails because the call
        //   number differs (ABA).
        // - Nothing before the CAS needs ordering: the watchdog reads only start and limit, which this
        //   call wrote before enter's setRelease.
        // - What comes after it does: the next call writes start and limit with plain stores. Without
        //   acquire (a release-only CAS), those stores could become visible before IDLE, so a watchdog
        //   still holding RUNNING of this call could read the next call's limit (shorter if that call
        //   uses a shorter timeout) with this call's start, and its CAS could still win: an early
        //   interrupt. With acquire, those stores are ordered after our CAS, and the watchdog reads
        //   limit before its own CAS, a volatile CAS and so a release. If the watchdog's CAS came first,
        //   our acquire CAS read the value it wrote and synchronizes with it, so the watchdog's read of
        //   limit happened before our later store and cannot have seen it. Hence a watchdog that saw
        //   the next call's values has its CAS after ours, and it fails.
        // - On failure (the watchdog won), the witness is read with acquire, and the wait loop below
        //   reads the stamp again with getAcquire, at least once: once it reads TIMED_OUT, written by
        //   the watchdog with setRelease after thread.interrupt(), the interrupt is visible and
        //   Thread.interrupted() clears it.
        long witness = (long) STATE.compareAndExchangeAcquire(scope, running, call | IDLE);
        if (witness == running) {
            if (calls != null) {
                count(failure == null ? CallCounters.TIMEOUT_SUCCESS : CallCounters.TIMEOUT_FAILURE, scope.begin);
            }
            scope.owner.pop();
            return;
        }
        timedOut(scope, call, failure);
    }

    /**
     * The watchdog got there first: wait until its interrupt has been sent, clear it, and throw. Kept
     * out of {@link #end} so that the per-call method stays small enough to inline.
     */
    private void timedOut(Scope scope, long call, @Nullable Throwable failure) {
        while (((long) STATE.getAcquire(scope) & STATE_BITS) == INTERRUPTING) {
            Thread.onSpinWait();
        }
        if (scope.callerInterrupted) {
            scope.callerInterrupted = false; // the caller's own interrupt, pending before the watchdog's: keep it
        } else {
            Thread.interrupted();
        }
        long limit = scope.limit;
        STATE.setRelease(scope, call | IDLE);
        scope.owner.pop();
        count(CallCounters.TIMEOUT_TIMED_OUT, scope.begin);
        CallTimeoutException timeout = timedOut(limit, failure);
        publishTimedOut(timeout.timeout());
        throw timeout;
    }

    /** The exception for a call that had {@code limitNanos}: less than the timeout when a deadline cut it. */
    private CallTimeoutException timedOut(long limitNanos, @Nullable Throwable failure) {
        return limitNanos < timeoutNanos
                ? new CallTimeoutException(id, Duration.ofNanos(limitNanos), true, failure)
                : new CallTimeoutException(id, config.timeout(), failure);
    }

    /**
     * Completes an async call's future with its stage's outcome, and counts the call if that completion won
     * (not a timeout or a cancel first).
     */
    private <T extends @Nullable Object> void completed(LinkedFuture<T> result, @Nullable T value,
            @Nullable Throwable failure, long started) {
        if (failure == null) {
            if (result.complete(value)) {
                count(CallCounters.TIMEOUT_SUCCESS, started);
            }
        } else if (result.fail(AsyncSupport.unwrap(failure))) {
            count(CallCounters.TIMEOUT_FAILURE, started);
        }
    }

    /**
     * Publishes {@link TimeoutEvent.TimedOut} if someone listens; reads the clock only then. {@code timeout} is what
     * the exception says: the time the call had.
     */
    private void publishTimedOut(Duration timeout) {
        EventSink<TimeoutEvent.TimedOut> sink = timedOut;
        if (sink != null) {
            sink.publish(new TimeoutEvent.TimedOut(id, ticker.getAsLong(), timeout));
        }
    }

    /** One timed call in progress on one thread. Reused by that thread for later calls. */
    public static final class Scope {
        private final Thread thread;
        /** The stack this scope belongs to: popping through it saves a second ThreadLocal lookup per call. */
        final Watchdog.ThreadScopes owner;
        /** Call number in the high bits, state in the two low bits. */
        @SuppressWarnings("unused") // accessed through STATE
        private volatile long stamp = IDLE;
        // Written by the owner thread before the stamp is set to RUNNING (a release), read by the
        // watchdog after it reads RUNNING (an acquire).
        long start;
        /** The timeout; the watchdog adds the slack for the coarse start ({@link Watchdog#slack(long)}). */
        long limit;
        /** When the call started on the registry's clock, for {@code recordLatency}; only the owner thread uses it. */
        long begin;
        // Only touched by the owner thread.
        private long calls;
        private long running;
        /**
         * Whether the thread was already interrupted when the watchdog came to interrupt it: that interrupt is
         * the caller's (or a canceller's), so the timeout must not clear it. Written by the watchdog before its
         * release of {@code TIMED_OUT}, read by the caller after its acquire of it.
         */
        boolean callerInterrupted;
        // Only touched by the watchdog's tick thread: the running stamp it last worked out a slack for, and that slack.
        private long slackFor = IDLE;
        private long slack;

        Scope(Watchdog.ThreadScopes owner) {
            this.owner = owner;
            this.thread = owner.thread;
        }

        /**
         * Called by the watchdog: interrupts the thread if the call has run past its timeout plus the slack for
         * its coarse start, worked out once per call (the start read after the acquire of its stamp belongs to
         * that call or a later one; a later one's stamp differs, so its slack is worked out again).
         */
        void expireIfOverdue(long now, Watchdog watchdog) {
            long seen = (long) STATE.getAcquire(this);
            if ((seen & STATE_BITS) != RUNNING) {
                return;
            }
            if (seen != slackFor) {
                long worked = watchdog.slack(start);
                if (worked == Watchdog.NOT_YET) {
                    return; // seen in the tick that published its start: not overdue, and its slack is not known yet
                }
                slack = worked;
                slackFor = seen;
            }
            expireIfOverdue(now - slack, seen);
        }

        /**
         * Decides as a watchdog that read the stamp {@code seen} earlier would; {@code now} already has the slack
         * taken off. Also a test seam.
         */
        void expireIfOverdue(long now, long seen) {
            if ((seen & STATE_BITS) == RUNNING && now - start >= limit) {
                long call = seen & ~STATE_BITS;
                // Fails if this call ended, or another call started, since the stamp was read.
                if (STATE.compareAndSet(this, seen, call | INTERRUPTING)) {
                    callerInterrupted = thread.isInterrupted();
                    thread.interrupt();
                    // Release: the caller reads TIMED_OUT with an acquire, then sees the interrupt.
                    STATE.setRelease(this, call | TIMED_OUT);
                }
            }
        }

        /** The raw stamp; used by tests. */
        long stampForTest() {
            return (long) STATE.getVolatile(this);
        }

        /** The current state, without the call number; used by tests. */
        long state() {
            return (long) STATE.getVolatile(this) & STATE_BITS;
        }
    }

    /**
     * Runs an asynchronous call with a deadline. If its stage has not completed after the timeout, the
     * returned future fails with {@link CallTimeoutException} and the call's stage is cancelled when it
     * is a {@link java.util.concurrent.Future}. The deadline is kept by the library's lock-free
     * timer: never early, at most about two ticks late (a tick is a sixteenth of the
     * shortest async timeout, between 1 ms and 50 ms). The timeout is completed on a new virtual thread,
     * never on the timer thread. A stage that is already complete when the call returns needs no timer.
     * Cancelling the returned future cancels the deadline and the stage.
     *
     * @param call the next layer
     * @param <T> the result type
     * @return a future that completes with the call's outcome, or fails with {@link CallTimeoutException}
     */
    public <T extends @Nullable Object> CompletableFuture<T> executeAsync(AsyncCall<T> call) {
        // A dispatcher small enough for the JIT to always inline: while no deadline was ever used, the call takes
        // the body this method had before deadlines, unchanged.
        return Deadlines.inUse() && enabled ? executeChecked(call) : executeUnbounded(call);
    }

    /** {@link #executeAsync} once deadlines are in use: within the current one, if the thread has one. */
    private <T extends @Nullable Object> CompletableFuture<T> executeChecked(AsyncCall<T> call) {
        Deadlines.Expiry deadline = Deadlines.current();
        return deadline == null ? executeUnbounded(call) : executeWithin(call, deadline);
    }

    /** {@link #executeAsync} without a deadline. */
    // java:S2589: time != null always holds there (checked above); kept so the nullable local is visibly non-null.
    @SuppressWarnings("java:S2589")
    private <T extends @Nullable Object> CompletableFuture<T> executeUnbounded(AsyncCall<T> call) {
        TimeoutTimer.Lane deadlines = lane;
        Ticker time = manual;
        // Not for a disabled timeout, which starts nothing later.
        @Nullable Object before = deadlines == null && time == null ? null : environment.captureBeforeAttempt();
        long started = begin();
        CompletionStage<T> stage = AsyncSupport.call(call);
        if (deadlines == null && time == null) {
            LinkedFuture<T> result = new LinkedFuture<>(stage);
            AsyncSupport.relay(stage, result);
            return result;
        }
        // Exact classes only: subclasses (such as minimal stages) may not support state(). A LinkedFuture is
        // the future of an inner policy (a bulkhead, say), which supports it like a plain one.
        Class<?> type = stage.getClass();
        if (type == CompletableFuture.class || type == LinkedFuture.class || type == Ended.class) {
            CompletableFuture<T> future = (CompletableFuture<T>) stage;
            Future.State state = future.state();
            if (state == Future.State.SUCCESS) {
                count(CallCounters.TIMEOUT_SUCCESS, started);
                return AsyncSupport.copy(future);
            }
            if (state == Future.State.FAILED) {
                count(CallCounters.TIMEOUT_FAILURE, started);
                return CompletableFuture.failedFuture(AsyncSupport.unwrap(future.exceptionNow()));
            }
        }
        Expiry<T> expiry = latency ? new CountedExpiry<>(this, stage, started) : new Expiry<>(this, stage);
        expiry.context = environment.captured(before); // the fallback and the caller's stages may run where it fires
        if (deadlines != null) {
            deadlines.timer.schedule(expiry, deadlines);
        } else if (time != null) {
            // Manual ticker: the expiry never enters a lane, so it stays NEW until it fires or is cancelled.
            Future<?> task = time.schedule(timeoutNanos, CallContext.around(expiry.context, () -> {
                if (expiry.tryMove(TimerEntry.NEW, TimerEntry.FIRED)) {
                    expiry.run();
                }
            }));
            // Take a call that finished in time off the ticker, so that ManualClock.pendingTasks() stays exact.
            stage.whenComplete((value, failure) -> task.cancel(false));
        }
        stage.whenComplete(expiry);
        return expiry.result;
    }

    /**
     * {@link #executeAsync} for a call made with a {@link dev.resilience4cata.Deadline}: it fails at once with
     * {@link #deadlineExceeded()} when no time is left, and otherwise times out after the smaller of the timeout and
     * the time left. That limit is not the lane's, so the expiry waits on the library's precise delay timer (or the
     * manual ticker) instead. Cold: only calls with a deadline come here.
     */
    // java:S2589: as in executeAsync.
    @SuppressWarnings("java:S2589")
    private <T extends @Nullable Object> CompletableFuture<T> executeWithin(AsyncCall<T> call, Deadlines.Expiry deadline) {
        long limit;
        try {
            limit = limitWithin(deadline);
        } catch (DeadlineExceededException passed) {
            return CompletableFuture.failedFuture(passed);
        }
        @Nullable Object before = environment.captureBeforeAttempt();
        long started = begin();
        CompletionStage<T> stage = AsyncSupport.call(call);
        Class<?> type = stage.getClass();
        if (type == CompletableFuture.class || type == LinkedFuture.class || type == Ended.class) {
            CompletableFuture<T> future = (CompletableFuture<T>) stage;
            Future.State state = future.state();
            if (state == Future.State.SUCCESS) {
                count(CallCounters.TIMEOUT_SUCCESS, started);
                return AsyncSupport.copy(future);
            }
            if (state == Future.State.FAILED) {
                count(CallCounters.TIMEOUT_FAILURE, started);
                return CompletableFuture.failedFuture(AsyncSupport.unwrap(future.exceptionNow()));
            }
        }
        Expiry<T> expiry = latency ? new CountedExpiry<>(this, stage, started) : new Expiry<>(this, stage);
        expiry.context = environment.captured(before);
        Future<?> task = environment.later(limit, expiry.context, () -> {
            if (expiry.tryMove(TimerEntry.NEW, TimerEntry.FIRED)) {
                expiry.expire(timedOut(limit, null));
            }
        });
        if (task != null) {
            stage.whenComplete((value, failure) -> task.cancel(false)); // off the timer, and ManualClock.pendingTasks()
        }
        stage.whenComplete(expiry);
        return expiry.result;
    }

    /**
     * The asynchronous form for a streaming call (a method that returns a {@code Flux}): as
     * {@link #executeAsync(AsyncCall)}, but the deadline restarts on every element of the call's stream.
     * The call times out when nothing arrives for the timeout: no first element since the call started, no
     * next element (or end) since the previous one. Time spent waiting for the subscriber's demand counts,
     * as with Reactor's {@code timeout} operator.
     *
     * <p>An element costs one clock read and one plain write: it moves no timer. The first deadline is
     * kept like {@link #executeAsync(AsyncCall)}'s; when it passes after an element arrived, the remaining
     * time is waited on the library's precise timer (or the registry's ticker), once per timeout of
     * activity at most.
     *
     * @param call the next layer
     * @param elements the streaming call, told of this attempt's listener before {@code call} starts
     * @param <T> the result type
     * @return a future that completes with the call's outcome, or fails with {@link CallTimeoutException}
     */
    public <T extends @Nullable Object> CompletableFuture<T> executeStreamAsync(AsyncCall<T> call, Elements elements) {
        TimeoutTimer.Lane deadlines = lane;
        Ticker time = manual;
        if (deadlines == null && time == null) {
            return executeAsync(call);
        }
        @Nullable Object before = environment.captureBeforeAttempt();
        long started = ticker.getAsLong();
        Idle<T> idle = latency ? new CountedIdle<>(this, started) : new Idle<>(this, started);
        elements.listen(idle, true);
        CompletionStage<T> stage = AsyncSupport.call(call);
        Class<?> type = stage.getClass();
        if (type == CompletableFuture.class || type == LinkedFuture.class || type == Ended.class) {
            CompletableFuture<T> future = (CompletableFuture<T>) stage;
            Future.State state = future.state();
            if (state == Future.State.SUCCESS) {
                count(CallCounters.TIMEOUT_SUCCESS, started);
                return AsyncSupport.copy(future);
            }
            if (state == Future.State.FAILED) {
                count(CallCounters.TIMEOUT_FAILURE, started);
                return CompletableFuture.failedFuture(AsyncSupport.unwrap(future.exceptionNow()));
            }
        }
        idle.stage = stage;
        idle.context = environment.captured(before);
        if (deadlines != null) {
            deadlines.timer.schedule(idle, deadlines);
        } else if (time != null) {
            idle.pending(time.schedule(timeoutNanos, CallContext.around(idle.context, () -> {
                if (idle.tryMove(TimerEntry.NEW, TimerEntry.FIRED)) {
                    idle.run();
                }
            })));
        }
        stage.whenComplete(idle);
        return idle.result;
    }

    /**
     * The deadline of one attempt of a streaming call, restarted by its elements. Elements only record
     * when they arrived; the deadline itself moves only when it passes: then, if an element arrived since,
     * the rest of the time is waited again (a re-check), else the call times out.
     */
    private static class Idle<T> extends TimerEntry
            implements BiConsumer<T, Throwable>, LinkedFuture.OnCancel, RefusedValue, ElementListener {

        private static final VarHandle LAST;
        private static final VarHandle PENDING;
        private static final Object DONE = new Object();

        static {
            try {
                MethodHandles.Lookup lookup = MethodHandles.lookup();
                LAST = lookup.findVarHandle(Idle.class, "last", long.class);
                PENDING = lookup.findVarHandle(Idle.class, "pending", Object.class);
            } catch (ReflectiveOperationException e) {
                throw new ExceptionInInitializerError(e);
            }
        }

        private final TimeoutPolicy policy;
        final LinkedFuture<T> result;
        @Nullable CompletionStage<T> stage; // set before the deadline is scheduled, which publishes it

        // java:S1845: the fields and their VarHandles share names, the usual VarHandle naming convention.
        @SuppressWarnings({"unused", "java:S1845"}) // accessed through LAST
        private volatile long last; // when the attempt started, then when its latest element arrived

        @SuppressWarnings({"unused", "java:S1845", "java:S3077"}) // accessed through PENDING
        private volatile @Nullable Object pending; // the scheduled re-check (a Future), or DONE

        Idle(TimeoutPolicy policy, long start) {
            this.policy = policy;
            this.result = new LinkedFuture<>(this);
            LAST.setOpaque(this, start);
        }

        /** An element arrived: one clock read and one plain write, read by the next check. */
        @Override
        public void element() {
            LAST.setOpaque(this, policy.ticker.getAsLong());
        }

        /** The first deadline passed; runs on a new virtual thread (or the thread advancing the ticker). */
        @Override
        public void run() {
            check();
        }

        private void check() {
            long remaining = (long) LAST.getAcquire(this) + policy.timeoutNanos - policy.ticker.getAsLong();
            if (remaining > 0) {
                recheckIn(remaining);
            } else if (result.fail(new CallTimeoutException(policy.id, policy.config.timeout(), null))) {
                policy.count(CallCounters.TIMEOUT_TIMED_OUT, started());
                // only when the timeout won against the stage's completion
                policy.publishTimedOut(policy.config.timeout());
                CompletionStage<T> attempt = stage;
                if (attempt != null) {
                    LinkedFuture.cancelInner(attempt);
                }
            }
        }

        private void recheckIn(long nanos) {
            Object current = PENDING.getAcquire(this);
            if (current == DONE) {
                return;
            }
            Future<?> next = policy.environment.later(nanos, context, this::check);
            if (next != null && !PENDING.compareAndSet(this, current, next)) {
                next.cancel(false); // the stage completed meanwhile
            }
        }

        void pending(Future<?> first) {
            if (!PENDING.compareAndSet(this, null, first)) {
                first.cancel(false);
            }
        }

        private void stop() {
            cancel();
            Object scheduled = PENDING.getAndSet(this, DONE);
            if (scheduled instanceof Future<?> future) {
                future.cancel(false); // so that a manual ticker's pendingTasks() and the timer's queue stay exact
            }
        }

        /** The stage completed. */
        @Override
        public void accept(@Nullable T value, @Nullable Throwable failure) {
            stop();
            policy.completed(result, value, failure, started());
        }

        /** When the call started, for {@code recordLatency}; only {@link CountedIdle} keeps it. */
        long started() {
            return 0L;
        }

        /** The value came after the timeout or the cancel. */
        @Override
        public void refused(Object value) {
            RefusedValue.giveBack(stage, value);
        }

        /** The caller cancelled the call's future: no deadline is needed any more, nor is the stage. */
        @Override
        public void cancelled() {
            stop();
            CompletionStage<T> attempt = stage;
            if (attempt != null) {
                LinkedFuture.cancelInner(attempt);
            }
        }
    }

    /** An {@link Idle} that keeps when its call started, for {@code recordLatency}: the field costs nothing when it is off. */
    private static final class CountedIdle<T> extends Idle<T> {
        private final long started;

        CountedIdle(TimeoutPolicy policy, long start) {
            super(policy, start);
            this.started = start;
        }

        @Override
        long started() {
            return started;
        }
    }

    /**
     * The deadline of one async call; also the callback that cancels it when the stage completes, and the
     * link of the call's future, so that cancelling the future cancels the deadline and then the stage.
     */
    private static class Expiry<T> extends TimerEntry
            implements BiConsumer<T, Throwable>, LinkedFuture.OnCancel, RefusedValue {
        private final TimeoutPolicy policy;
        private final CompletionStage<T> stage;
        final LinkedFuture<T> result;

        Expiry(TimeoutPolicy policy, CompletionStage<T> stage) {
            this.policy = policy;
            this.stage = stage;
            this.result = new LinkedFuture<>(this);
        }

        /** When the call started, for {@code recordLatency}; only {@link CountedExpiry} keeps it. */
        long started() {
            return 0L;
        }

        /** The deadline passed; runs on a new virtual thread. */
        @Override
        public void run() {
            expire(new CallTimeoutException(policy.id, policy.config.timeout(), null));
        }

        /** The call ran out of time: fails it with {@code timeout} unless it completed or was cancelled first. */
        void expire(CallTimeoutException timeout) {
            if (result.fail(timeout)) {
                policy.count(CallCounters.TIMEOUT_TIMED_OUT, started());
                policy.publishTimedOut(timeout.timeout()); // only when the timeout won against the stage's completion
                LinkedFuture.cancelInner(stage);
            }
        }

        /** The stage completed. */
        @Override
        public void accept(@Nullable T value, @Nullable Throwable failure) {
            cancel();
            policy.completed(result, value, failure, started());
        }

        /** The value came after the timeout or the cancel. */
        @Override
        public void refused(Object value) {
            RefusedValue.giveBack(stage, value);
        }

        /** The caller cancelled the call's future: the deadline is no longer needed, nor is the stage. */
        @Override
        public void cancelled() {
            cancel();
            LinkedFuture.cancelInner(stage);
        }
    }

    /** An {@link Expiry} that keeps when its call started, for {@code recordLatency}: the field costs nothing when it is off. */
    private static final class CountedExpiry<T> extends Expiry<T> {
        private final long started;

        CountedExpiry(TimeoutPolicy policy, CompletionStage<T> stage, long started) {
            super(policy, stage);
            this.started = started;
        }

        @Override
        long started() {
            return started;
        }
    }
}
