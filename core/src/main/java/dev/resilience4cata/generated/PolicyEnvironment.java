package dev.resilience4cata.generated;

import dev.resilience4cata.ContextPropagator;
import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.Ticker;
import java.lang.ref.WeakReference;
import java.util.List;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.LongConsumer;
import java.util.function.LongSupplier;
import java.util.random.RandomGenerator;
import org.jspecify.annotations.Nullable;

/**
 * What the policies of one registry share besides their configuration: the clock, the sleeper, the
 * random generator for jitter, and the timers. Built once per {@link dev.resilience4cata.ResilienceRegistry}
 * and immutable; policies copy what they need into {@code final} fields when they are created.
 *
 * <p>{@link #DEFAULT} is the production environment: {@link System#nanoTime()}, {@link Thread#sleep},
 * {@link java.util.concurrent.ThreadLocalRandom}, the shared timeout watchdog and the shared timers. Its
 * clock and sleeper are one lambda each for the whole library, so the call sites that read them stay
 * monomorphic in production.
 *
 * <p>An environment made {@link #of(Ticker, RandomGenerator) of} a {@link Ticker} reads, sleeps and
 * schedules through that ticker, and has its own watchdog driven by the ticker's advances: synchronous
 * timeouts fire as soon as the ticker reports a time past their deadline, with no slack.
 */
@dev.resilience4cata.annotation.Internal
public final class PolicyEnvironment {

    private static final LongSupplier SYSTEM_TICKER = System::nanoTime;
    private static final RetryPolicy.Sleeper SYSTEM_SLEEPER = TimeUnit.NANOSECONDS::sleep;

    /** The production environment. */
    public static final PolicyEnvironment DEFAULT = new PolicyEnvironment(SYSTEM_TICKER, SYSTEM_SLEEPER, null, null, null);

    final LongSupplier ticker;
    final RetryPolicy.Sleeper sleeper;
    /** {@code null}: {@code ThreadLocalRandom}. */
    final @Nullable RandomGenerator random;
    /** {@code null}: real time, the shared watchdog and the shared timers. */
    final @Nullable Ticker manual;
    /** {@code null}: {@link Watchdog#shared()}, started on first use. */
    private final @Nullable Watchdog watchdog;
    /** The registry's event listeners; policies resolve their {@link EventSink}s from it once, in their constructor. */
    final EventDispatcher events;
    /** The registry's context propagators, as one; {@code null} for none ({@link CallContext}). */
    final @Nullable ContextPropagator propagator;

    private PolicyEnvironment(LongSupplier ticker, RetryPolicy.Sleeper sleeper, @Nullable RandomGenerator random,
            @Nullable Ticker manual, @Nullable Watchdog watchdog) {
        this.ticker = ticker;
        this.sleeper = sleeper;
        this.random = random;
        this.manual = manual;
        this.watchdog = watchdog;
        this.events = EventDispatcher.NONE;
        this.propagator = null;
    }

    private PolicyEnvironment(PolicyEnvironment base, EventDispatcher events, @Nullable ContextPropagator propagator) {
        this.ticker = base.ticker;
        this.sleeper = base.sleeper;
        this.random = base.random;
        this.manual = base.manual;
        this.watchdog = base.watchdog;
        this.events = events;
        this.propagator = propagator;
    }

    /**
     * Returns the event listeners.
     *
     * @return the listeners, {@link EventDispatcher#NONE} if there are none
     */
    public EventDispatcher events() {
        return events;
    }

    /**
     * Returns a copy of this environment with these event listeners.
     *
     * @param events the listeners
     * @return the environment; this one if nothing changes
     */
    public PolicyEnvironment withEvents(EventDispatcher events) {
        return events == this.events ? this : new PolicyEnvironment(this, events, propagator);
    }

    /**
     * Returns a copy of this environment with these context propagators.
     *
     * @param propagators the registry's propagators, in registration order
     * @return the environment; this one if there are none and it has none
     */
    public PolicyEnvironment withPropagators(List<ContextPropagator> propagators) {
        ContextPropagator composed = CallContext.compose(List.copyOf(propagators));
        return composed == null && propagator == null ? this : new PolicyEnvironment(this, events, composed);
    }

    /**
     * Captures the current thread's context for work a call may start later ({@link CallContext}). Called on the
     * caller's thread when an asynchronous call starts.
     */
    @Nullable Object capture() {
        return CallContext.capture(propagator);
    }

    /**
     * The propagators' part of {@link #capture()}, for a policy that starts its first attempt before it needs the
     * context: taken before that attempt, which may change the caller's thread-locals, and so that a
     * {@code capture()} that throws ends the call with nothing started. {@code null} without a propagator: such a
     * call pays one null check. {@link #captured} completes it.
     */
    @Nullable Object captureBeforeAttempt() {
        return propagator == null ? null : CallContext.captureWithoutDeadline(propagator);
    }

    /** The whole context, once the first attempt has started: {@link #captureBeforeAttempt}'s, with the deadline. */
    @Nullable Object captured(@Nullable Object before) {
        return before == null ? CallContext.capture(null) : CallContext.withDeadline(before);
    }

    /** {@link #capture()} without the deadline, which {@link CallContext#withDeadline} adds later. */
    @Nullable Object captureWithoutDeadline() {
        return CallContext.captureWithoutDeadline(propagator);
    }

    /** Package-private, for core tests: a fixed clock and sleeper, the shared timers, and these listeners. */
    static PolicyEnvironment forTest(LongSupplier ticker, RetryPolicy.Sleeper sleeper, EventDispatcher events) {
        return forTest(ticker, sleeper).withEvents(events);
    }

    /**
     * Returns an environment that uses {@code ticker} for time and {@code random} for jitter.
     *
     * @param ticker the time source; {@code null} for the system clock and the library's timers
     * @param random the generator for retry jitter; {@code null} for {@code ThreadLocalRandom}. Called
     *     from the threads whose calls fail, so it must be thread-safe if several threads can fail at once
     *     ({@link java.util.Random} is; {@link java.util.SplittableRandom} is not)
     * @return the environment
     */
    public static PolicyEnvironment of(@Nullable Ticker ticker, @Nullable RandomGenerator random) {
        if (ticker == null) {
            return random == null ? DEFAULT : new PolicyEnvironment(SYSTEM_TICKER, SYSTEM_SLEEPER, random, null, null);
        }
        Watchdog dog = Watchdog.manual(ticker.read());
        TickListener.register(ticker, dog);
        return new PolicyEnvironment(ticker::read, ticker::sleep, random, ticker, dog);
    }

    /**
     * Ticks a manual watchdog when the ticker advances. It holds the watchdog weakly, so that a ticker shared by many
     * registries does not keep the dropped ones alive: once the watchdog (and with it the registry) is collected, the
     * next advance removes the listener, if the ticker can remove listeners.
     */
    private static final class TickListener implements LongConsumer {
        private final WeakReference<Watchdog> dog;
        @SuppressWarnings("java:S3077") // a reference published once to the ticking thread; never mutated through it
        private volatile ResilienceRegistry.@Nullable Registration registration;

        private TickListener(Watchdog dog) {
            this.dog = new WeakReference<>(dog);
        }

        static void register(Ticker ticker, Watchdog dog) {
            TickListener listener = new TickListener(dog);
            listener.registration = ticker.addAdvanceListener(listener);
        }

        @Override
        public void accept(long now) {
            Watchdog watchdog = dog.get();
            if (watchdog != null) {
                watchdog.tick(now);
                return;
            }
            ResilienceRegistry.Registration own = registration;
            if (own != null) { // null only while register() has not stored it yet
                own.close();
            }
        }
    }

    /** Package-private, for core tests: a fixed clock and sleeper, with the shared timers. */
    static PolicyEnvironment forTest(LongSupplier ticker, RetryPolicy.Sleeper sleeper) {
        return new PolicyEnvironment(ticker, sleeper, null, null, null);
    }

    /** The watchdog for synchronous timeouts. */
    Watchdog watchdog() {
        Watchdog dog = watchdog;
        return dog != null ? dog : Watchdog.shared();
    }

    /** The timer for asynchronous timeouts, or {@code null} when they are scheduled on the {@link #manual} ticker. */
    @Nullable TimeoutTimer timeoutTimer() {
        return manual == null ? TimeoutTimer.shared() : null;
    }

    /**
     * Runs {@code task} after {@code delayNanos}. Without a ticker: at once on a new virtual thread if the
     * delay is not positive, otherwise on a new virtual thread from the shared timer. With a manual ticker,
     * always on the ticker, even with no delay: on the thread that next advances the ticker (with no delay,
     * by any amount, {@code advance(Duration.ZERO)} included), so tests stay deterministic.
     */
    @SuppressWarnings("java:S1452") // the JDK's own type for a scheduled Runnable; callers only cancel it
    @Nullable Future<?> later(long delayNanos, Runnable task) {
        return later(delayNanos, capture(), task);
    }

    /**
     * As {@link #later(long, Runnable)}, with a context captured when the call started: for work scheduled from
     * another thread than the caller's, such as the callback of a failed attempt. On a manual ticker the task runs
     * inside the context's snapshot, on the thread that advances the ticker, which keeps its own class loader.
     */
    @SuppressWarnings("java:S1452") // see later(long, Runnable)
    @Nullable Future<?> later(long delayNanos, @Nullable Object context, Runnable task) {
        Ticker time = manual;
        if (time == null) {
            return AsyncSupport.later(delayNanos, context, task);
        }
        return time.schedule(Math.max(delayNanos, 0), CallContext.around(context, task));
    }
}
