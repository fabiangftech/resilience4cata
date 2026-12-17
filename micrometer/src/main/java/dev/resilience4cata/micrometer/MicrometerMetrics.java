package dev.resilience4cata.micrometer;

import dev.resilience4cata.AdaptiveLimitHandle;
import dev.resilience4cata.AdaptiveLimitSnapshot;
import dev.resilience4cata.BulkheadHandle;
import dev.resilience4cata.BulkheadSnapshot;
import dev.resilience4cata.AttemptStats;
import dev.resilience4cata.CallStats;
import dev.resilience4cata.CircuitBreakerHandle;
import dev.resilience4cata.CircuitBreakerState;
import dev.resilience4cata.RateLimiterHandle;
import dev.resilience4cata.RateLimiterSnapshot;
import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.ResilienceSnapshot;
import dev.resilience4cata.RetryHandle;
import dev.resilience4cata.RetrySnapshot;
import dev.resilience4cata.TimeoutHandle;
import dev.resilience4cata.TimeoutSnapshot;
import dev.resilience4cata.event.ResilienceEvent;
import io.micrometer.core.instrument.FunctionCounter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.ToDoubleFunction;
import org.jspecify.annotations.Nullable;

/**
 * Micrometer metrics for resilience4cata: counters fed by the registry's events, and gauges that read
 * the circuit breakers, bulkheads, rate limiters and adaptive limits when the meters are collected.
 *
 * <pre>{@code
 * MicrometerMetrics metrics = MicrometerMetrics.create(meterRegistry);
 * ResilienceRegistry registry = metrics.register(ResilienceRegistry.builder()).build(); // counters
 * metrics.bindTo(registry);                                                             // gauges
 * }</pre>
 *
 * <p><b>Counters</b> ({@code r4c.calls.rejected}, {@code r4c.circuitbreaker.transitions},
 * {@code r4c.retry.retries}, {@code r4c.retry.gave.up}, {@code r4c.hedge.hedged}, {@code r4c.hedge.won},
 * {@code r4c.hedge.skipped}, {@code r4c.hedge.failed}, {@code r4c.adaptivelimit.limit.changes},
 * {@code r4c.timeout.timed.out}, {@code r4c.fallback.applied}) come from an event listener that {@link #register} adds to the
 * builder. A counter is registered with Micrometer at its first event and cached, so later events
 * only look it up and increment it. Successful calls publish no events, so they cost nothing.
 *
 * <p><b>Gauges</b> ({@code r4c.circuitbreaker.state}, {@code r4c.circuitbreaker.failure.rate},
 * {@code r4c.circuitbreaker.slow.call.rate}, {@code r4c.bulkhead.concurrent.calls},
 * {@code r4c.bulkhead.waiting.calls}, {@code r4c.bulkhead.max.concurrent},
 * {@code r4c.ratelimiter.available.permits}, {@code r4c.adaptivelimit.limit},
 * {@code r4c.adaptivelimit.concurrent.calls}) are registered by {@link #bindTo} for every instance
 * that exists then and, through {@link ResilienceRegistry#onInstanceCreated}, for every instance the
 * registry creates later. They read the policy only when Micrometer collects them.
 *
 * <p><b>Call counts and latency</b> ({@code r4c.circuitbreaker.calls}, {@code r4c.retry.calls},
 * {@code r4c.timeout.calls}, tagged with the {@code outcome}; and their {@code .duration}, in seconds) are function
 * counters registered by {@link #bindTo} like the gauges, for the instances whose {@code recordCalls} or
 * {@code recordLatency} is on: the durations only with {@code recordLatency}. They read the instance's
 * {@link CallStats} when Micrometer collects them; the calls themselves only add to striped counters. The average
 * duration of an outcome is the rate of its {@code .duration} over the rate of its calls.
 *
 * <p><b>Attempts</b> ({@code r4c.retry.attempts}, tagged with the {@code attempt}, {@code 1}, {@code 2}, {@code 3} or
 * {@code 4+}, and the {@code outcome}, {@code success}, {@code failure} or {@code rejected}; and
 * {@code r4c.retry.attempts.duration}, in seconds) are function counters registered the same way, for the retries
 * whose {@code recordAttempts} is on: the durations only with {@code recordLatency} too. They read the retry's
 * {@link AttemptStats}.
 *
 * <p><b>Lifecycle.</b> Gauges hold the policies weakly (Micrometer's default), so meters never keep a
 * {@link ResilienceRegistry} alive: once the registry is garbage collected its gauges report NaN, until a registry
 * bound later creates an instance with the same id, whose gauges then replace them.
 * The registry keeps this object (and so the {@link MeterRegistry}) reachable while it is bound.
 * {@link #close()} removes every meter this object registered and stops both the counters and the
 * discovery of new instances.
 *
 * <p>Use one {@code MicrometerMetrics} per {@link MeterRegistry} (a {@code CompositeMeterRegistry}
 * if you export to several backends). Meters are identified by name and tags only, so if two bound
 * registries have an instance with the same id, the gauges of the first one bound are reported. This
 * class is thread-safe.
 */
public final class MicrometerMetrics implements AutoCloseable {

    private static final CircuitBreakerState[] STATES = CircuitBreakerState.values();

    private final MeterRegistry meters;
    private final EventCounters counters;
    private final ReentrantLock lock = new ReentrantLock();
    /**
     * Guarded by {@link #lock}: the gauges registered per key, {@code <kind> <instance id>}, with the policy they read,
     * held weakly as the gauges hold it.
     */
    private final Map<String, Binding> bound = new HashMap<>();
    /** Guarded by {@link #lock}: every gauge and call counter registered, removed by {@link #close()}. */
    private final List<Meter> gauges = new ArrayList<>();
    /** Guarded by {@link #lock}: registries bound, held weakly. */
    private final Set<ResilienceRegistry> registries = Collections.newSetFromMap(new WeakHashMap<>());
    /** Guarded by {@link #lock}. */
    private final List<ResilienceRegistry.Registration> registrations = new ArrayList<>();
    private volatile boolean closed;

    private MicrometerMetrics(MeterRegistry meters) {
        this.meters = meters;
        this.counters = new EventCounters(meters);
    }

    /**
     * Creates the metrics for one meter registry. Nothing is registered with Micrometer until events
     * arrive or a registry is bound.
     *
     * @param meters where the meters go
     * @return the metrics
     */
    public static MicrometerMetrics create(MeterRegistry meters) {
        return new MicrometerMetrics(Objects.requireNonNull(meters, "meters"));
    }

    /**
     * Adds the event listener that feeds the counters. Call it before {@code build()}: listeners are
     * fixed when the registry is built. It can be called on several builders; their events go to the
     * same counters.
     *
     * @param builder the registry builder
     * @return {@code builder}, to keep configuring it
     */
    public ResilienceRegistry.Builder register(ResilienceRegistry.Builder builder) {
        return builder.listen(ResilienceEvent.class, counters);
    }

    /**
     * Registers the gauges of {@code registry}'s circuit breakers, bulkheads, rate limiters and adaptive
     * limits: those
     * that exist now, and those it creates later (when an interface is wrapped or a pipeline is built).
     * Binding the same registry again does nothing; several registries can be bound. Does nothing
     * after {@link #close()}.
     *
     * @param registry the registry to report
     */
    public void bindTo(ResilienceRegistry registry) {
        Objects.requireNonNull(registry, "registry");
        lock.lock();
        try {
            if (closed || !registries.add(registry)) {
                return;
            }
            // Subscribe first, then list what exists: an instance created in between is seen by one or both.
            registrations.add(registry.onInstanceCreated(new Discovery(this, registry)));
        } finally {
            lock.unlock();
        }
        refresh(registry);
    }

    /**
     * Removes every meter this object registered from the meter registry, stops counting events and
     * stops registering gauges for new instances. Calling it again does nothing.
     */
    @Override
    public void close() {
        lock.lock();
        try {
            if (closed) {
                return;
            }
            closed = true;
            counters.close();
            registrations.forEach(ResilienceRegistry.Registration::close);
            registrations.clear();
            gauges.forEach(meters::remove);
            gauges.clear();
            bound.clear();
            registries.clear();
        } finally {
            lock.unlock();
        }
    }

    /** Registers the gauges of every instance of {@code registry} that has none yet. */
    void refresh(ResilienceRegistry registry) {
        lock.lock();
        try {
            if (closed) {
                return;
            }
            for (CircuitBreakerHandle breaker : registry.circuitBreakers()) {
                if (claim("circuitbreaker " + breaker.id())) {
                    bind("circuitbreaker " + breaker.id(), breaker, () -> bindCircuitBreaker(breaker));
                }
            }
            ResilienceSnapshot snapshot = registry.snapshot(); // the only list of bulkheads, rate limiters and adaptive limits
            for (RetrySnapshot retry : snapshot.retries()) {
                RetryHandle handle = registry.retry(retry.id());
                CallStats stats = handle.callStats();
                AttemptStats attempts = handle.attemptStats();
                // One key and one binding for both, so that the weak reference covers the calls and the attempts.
                if ((stats != null || attempts != null) && claim("retry " + retry.id())) {
                    bind("retry " + retry.id(), handle, () -> bindRetry(retry.id(), stats, attempts));
                }
            }
            for (TimeoutSnapshot timeout : snapshot.timeouts()) {
                TimeoutHandle handle = registry.timeout(timeout.id());
                CallStats stats = handle.callStats();
                if (stats != null && claim("timeout " + timeout.id())) {
                    bind("timeout " + timeout.id(), handle,
                            () -> bindCalls("r4c.timeout.calls", "timeout", timeout.id(), stats));
                }
            }
            for (BulkheadSnapshot bulkhead : snapshot.bulkheads()) {
                BulkheadHandle handle = registry.bulkhead(bulkhead.id());
                if (claim("bulkhead " + bulkhead.id())) {
                    bind("bulkhead " + bulkhead.id(), handle, () -> bindBulkhead(handle));
                }
            }
            for (RateLimiterSnapshot limiter : snapshot.rateLimiters()) {
                RateLimiterHandle handle = registry.rateLimiter(limiter.id());
                if (claim("ratelimiter " + limiter.id())) {
                    bind("ratelimiter " + limiter.id(), handle, () -> bindRateLimiter(handle));
                }
            }
            for (AdaptiveLimitSnapshot limit : snapshot.adaptiveLimits()) {
                AdaptiveLimitHandle handle = registry.adaptiveLimit(limit.id());
                if (claim("adaptivelimit " + limit.id())) {
                    bind("adaptivelimit " + limit.id(), handle, () -> bindAdaptiveLimit(handle));
                }
            }
        } finally {
            lock.unlock();
        }
    }

    /** The gauges of one key and the policy they read, weakly. */
    private record Binding(WeakReference<Object> policy, List<Meter> meters) {
    }

    /**
     * Whether {@code key} may get gauges: when it has none yet, or when the policy its gauges read
     * was garbage collected with its registry. Those gauges report NaN, and Micrometer would hand them back for the
     * same name and tags, so they are removed first. A key whose policy is alive keeps its gauges: the registry
     * bound first wins.
     */
    private boolean claim(String key) {
        Binding existing = bound.get(key);
        if (existing == null) {
            return true;
        }
        Object reads = existing.policy().get();
        if (reads != null) {
            return false; // the same policy, or a live one of another registry with the same id
        }
        existing.meters().forEach(meter -> {
            meters.remove(meter);
            gauges.remove(meter);
        });
        bound.remove(key);
        return true;
    }

    /** Registers {@code key}'s gauges, through {@code register}, and records them. */
    private void bind(String key, Object policy, Runnable register) {
        int before = gauges.size();
        register.run();
        bound.put(key, new Binding(new WeakReference<>(policy), List.copyOf(gauges.subList(before, gauges.size()))));
    }

    private void bindCircuitBreaker(CircuitBreakerHandle breaker) {
        for (CircuitBreakerState state : STATES) {
            gauge("r4c.circuitbreaker.state", "1 for the circuit breaker's current state, 0 for the others",
                    breaker.id(), breaker, b -> b.state() == state ? 1 : 0, null, "state", lower(state));
        }
        gauge("r4c.circuitbreaker.failure.rate",
                "Failure rate of the circuit breaker's window, in percent; no value until it holds minimumCalls calls",
                breaker.id(), breaker, b -> percent(b.snapshot().failureRate()), "percent");
        gauge("r4c.circuitbreaker.slow.call.rate",
                "Slow call rate of the circuit breaker's window, in percent; no value until it holds minimumCalls"
                        + " calls, or without slow-call detection",
                breaker.id(), breaker, b -> percent(b.snapshot().slowCallRate()), "percent");
        CallStats stats = breaker.callStats();
        if (stats != null) {
            bindCalls("r4c.circuitbreaker.calls", "circuit breaker", breaker.id(), stats);
        }
    }

    /**
     * The call counts of one instance, one counter per outcome, and with {@code recordLatency} their durations. The
     * counters hold {@code stats} weakly, as the gauges hold the policies: the policy keeps it alive.
     */
    private void bindCalls(String name, String policy, String instance, CallStats stats) {
        for (String outcome : stats.outcomes()) {
            gauges.add(FunctionCounter.builder(name, stats, s -> s.count(outcome))
                    .description("Calls through the " + policy + ", by outcome; with recordCalls or recordLatency")
                    .tag("name", instance).tag("outcome", outcome).register(meters));
            if (stats.timed()) {
                gauges.add(FunctionCounter.builder(name + ".duration", stats, s -> s.totalNanos(outcome) / 1e9)
                        .description("Total duration of the calls through the " + policy
                                + ", by outcome, in seconds; with recordLatency")
                        .baseUnit("seconds").tag("name", instance).tag("outcome", outcome).register(meters));
            }
        }
    }

    /** A retry's call counts, with {@code recordCalls} or {@code recordLatency}, and its attempts, with {@code recordAttempts}. */
    private void bindRetry(String instance, @Nullable CallStats calls, @Nullable AttemptStats attempts) {
        if (calls != null) {
            bindCalls("r4c.retry.calls", "retry", instance, calls);
        }
        if (attempts != null) {
            bindAttempts(instance, attempts);
        }
    }

    /**
     * The attempts of one retry, one counter per attempt label and outcome, and with {@code recordLatency} their
     * durations. Held weakly, as {@link #bindCalls} holds the call counts.
     */
    private void bindAttempts(String instance, AttemptStats stats) {
        for (String attempt : stats.attempts()) {
            for (String outcome : stats.outcomes()) {
                gauges.add(FunctionCounter.builder("r4c.retry.attempts", stats, s -> s.count(attempt, outcome))
                        .description("Attempts made by the retry, by attempt number and outcome; with recordAttempts")
                        .tag("name", instance).tag("attempt", attempt).tag("outcome", outcome).register(meters));
                if (stats.timed()) {
                    gauges.add(FunctionCounter.builder("r4c.retry.attempts.duration", stats,
                                    s -> s.totalNanos(attempt, outcome) / 1e9)
                            .description("Total duration of the attempts made by the retry, by attempt number and"
                                    + " outcome, in seconds; with recordAttempts and recordLatency")
                            .baseUnit("seconds").tag("name", instance).tag("attempt", attempt).tag("outcome", outcome)
                            .register(meters));
                }
            }
        }
    }

    private void bindBulkhead(BulkheadHandle bulkhead) {
        gauge("r4c.bulkhead.concurrent.calls", "Calls running in the bulkhead",
                bulkhead.id(), bulkhead, BulkheadHandle::concurrentCalls, null);
        gauge("r4c.bulkhead.waiting.calls", "Calls waiting for a place in the bulkhead",
                bulkhead.id(), bulkhead, BulkheadHandle::waitingCalls, null);
        gauge("r4c.bulkhead.max.concurrent", "The bulkhead's maxConcurrent",
                bulkhead.id(), bulkhead, b -> b.config().maxConcurrent(), null);
    }

    private void bindRateLimiter(RateLimiterHandle limiter) {
        gauge("r4c.ratelimiter.available.permits", "Permits the rate limiter can grant now",
                limiter.id(), limiter, RateLimiterHandle::availablePermits, null);
    }

    private void bindAdaptiveLimit(AdaptiveLimitHandle limit) {
        gauge("r4c.adaptivelimit.limit", "The adaptive limit's current limit",
                limit.id(), limit, AdaptiveLimitHandle::limit, null);
        gauge("r4c.adaptivelimit.concurrent.calls", "Calls running in the adaptive limit",
                limit.id(), limit, AdaptiveLimitHandle::concurrentCalls, null);
    }

    private <T> void gauge(String name, String description, String instance, T policy, ToDoubleFunction<T> value,
            @Nullable String unit, String... tags) {
        // Weak reference to the policy (Micrometer's default): meters never keep the registry alive.
        gauges.add(Gauge.builder(name, policy, value).description(description).baseUnit(unit)
                .tag("name", instance).tags(tags).register(meters));
    }

    /** The snapshot reports -1 until the window holds minimumCalls calls: no value yet. */
    private static double percent(double rate) {
        return rate < 0 ? Double.NaN : rate;
    }

    static String lower(Enum<?> value) {
        return value.name().toLowerCase(Locale.ROOT);
    }

    /**
     * The action given to {@link ResilienceRegistry#onInstanceCreated}. It holds the registry weakly
     * so that this object, if kept by the application, does not keep a discarded registry alive.
     */
    private static final class Discovery implements Runnable {

        private final MicrometerMetrics metrics;
        private final WeakReference<ResilienceRegistry> registry;

        Discovery(MicrometerMetrics metrics, ResilienceRegistry registry) {
            this.metrics = metrics;
            this.registry = new WeakReference<>(registry);
        }

        @Override
        public void run() {
            ResilienceRegistry target = registry.get();
            if (target != null) {
                metrics.refresh(target);
            }
        }
    }

    /** For tests: the gauge keys bound so far. */
    Set<String> boundForTest() {
        lock.lock();
        try {
            return Set.copyOf(bound.keySet());
        } finally {
            lock.unlock();
        }
    }

    /** For tests: the counters' cache. */
    Map<String, Object> counterCacheForTest() {
        return counters.cacheForTest();
    }
}
