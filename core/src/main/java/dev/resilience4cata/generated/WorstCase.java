package dev.resilience4cata.generated;

import dev.resilience4cata.AdaptiveLimitConfig;
import dev.resilience4cata.BulkheadConfig;
import dev.resilience4cata.CircuitBreakerConfig;
import dev.resilience4cata.HedgeConfig;
import dev.resilience4cata.PolicyConfig;
import dev.resilience4cata.RateLimiterConfig;
import dev.resilience4cata.RetryConfig;
import dev.resilience4cata.TimeoutConfig;
import dev.resilience4cata.internal.RegistryAccess;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/**
 * The longest a protected call can take, from its policies' configuration: what {@code @TimeBudget} is checked
 * against, by the processor with the annotations' values and by the generated constructor with the resolved ones.
 *
 * <p>The layers are folded from the method outwards. The method itself has no bound; a timeout bounds everything
 * inside it; a bulkhead and a rate limiter add their {@code maxWait}; a circuit breaker and an adaptive limit reject
 * at once and add nothing; a retry runs its attempts and waits between them, each wait its backoff delay before
 * jitter (which only shortens it), capped by {@code maxDuration} plus one attempt; a hedge starts its last attempt
 * after {@code (maxAttempts - 1)} delays; a timeout's {@code total} caps the whole call, since its deadline cuts the
 * timeout of the last attempt and every wait. A disabled layer adds nothing. Not counted: the fallback's own time, a
 * timer firing late (at most about two watchdog ticks), and synchronous code that ignores the timeout's interrupt.
 */
public final class WorstCase {

    /** {@link #nanos()} when nothing bounds the call. */
    public static final long UNBOUNDED = Long.MAX_VALUE;
    /** Waits listed one by one in {@link #explain()} up to this many; more are summed. */
    private static final int LISTED_WAITS = 5;

    private final long nanos;
    private final List<String> steps;

    private WorstCase(long nanos, List<String> steps) {
        this.nanos = nanos;
        this.steps = List.copyOf(steps);
    }

    /**
     * The worst case of a call through {@code layers}.
     *
     * @param layers the method's policies, outermost first (not its fallback)
     * @return the worst case, with how it was summed
     */
    public static WorstCase of(List<? extends PolicyConfig> layers) {
        List<String> steps = new ArrayList<>();
        long current = UNBOUNDED;
        steps.add("the method: no bound of its own");
        for (int i = layers.size() - 1; i >= 0; i--) {
            PolicyConfig layer = layers.get(i);
            String name = name(layer);
            if (!layer.enabled()) {
                steps.add(name + ": disabled, adds nothing");
                continue;
            }
            switch (layer) {
                case TimeoutConfig timeout -> {
                    long value = timeout.timeout().toNanos();
                    current = Math.min(value, current);
                    steps.add(name + ": at most " + format(value) + " = " + format(current));
                }
                case BulkheadConfig bulkhead -> current = waits(name, "a slot", bulkhead.maxWait().toNanos(), current, steps);
                case RateLimiterConfig limiter -> current = waits(name, "a permit", limiter.maxWait().toNanos(), current, steps);
                case CircuitBreakerConfig breaker -> steps.add(name + ": rejects at once, adds nothing");
                case AdaptiveLimitConfig limit -> steps.add(name + ": rejects at once, adds nothing");
                case RetryConfig retry -> current = retry(name, retry, current, steps);
                case HedgeConfig hedge -> current = hedge(name, hedge, current, steps);
            }
        }
        for (PolicyConfig layer : layers) {
            if (layer instanceof TimeoutConfig timeout && timeout.enabled() && !timeout.total().isZero()) {
                long total = timeout.total().toNanos();
                if (total < current) {
                    current = total;
                    steps.add("Timeout total: the whole call at most " + format(total) + " = " + format(current));
                }
            }
        }
        return new WorstCase(current, steps);
    }

    /**
     * Checks a method's {@code @TimeBudget} against its policies as configured: called by generated constructors.
     *
     * @param method the method, as {@code Type#name(parameter types)}
     * @param budgetNanos the budget, in nanoseconds
     * @param policies the method's policies, outermost first (not its fallback)
     * @throws IllegalStateException {@code R4C-REG-010} if the worst case is above the budget, or unbounded
     */
    public static void check(String method, long budgetNanos, Object... policies) {
        List<PolicyConfig> layers = new ArrayList<>(policies.length);
        for (Object policy : policies) {
            layers.add(config(policy));
        }
        WorstCase worst = of(layers);
        if (worst.nanos > budgetNanos) {
            throw RegistryAccess.get().overTimeBudget(method + " has @TimeBudget(\"" + format(budgetNanos)
                    + "\"), but with its policies as configured " + (worst.bounded()
                            ? "a call can take " + format(worst.nanos) : "nothing bounds a call")
                    + ":\n" + worst.explain() + "\nLower the policies' values (attempts, delays, timeouts, waits) in"
                    + " the annotations or in the configuration, or raise the budget.");
        }
    }

    private static PolicyConfig config(Object policy) {
        return switch (policy) {
            case RetryPolicy p -> p.config();
            case HedgePolicy p -> p.config();
            case CircuitBreakerPolicy p -> p.config();
            case RateLimiterPolicy p -> p.config();
            case AdaptiveLimitPolicy p -> p.config();
            case TimeoutPolicy p -> p.config();
            case BulkheadPolicy p -> p.config();
            default -> throw new IllegalArgumentException("not a policy: " + policy.getClass().getName());
        };
    }

    private static long waits(String name, String what, long wait, long inner, List<String> steps) {
        if (wait == 0) {
            steps.add(name + ": no wait for " + what + ", adds nothing");
            return inner;
        }
        long total = add(wait, inner);
        steps.add(name + ": waits up to " + format(wait) + " for " + what + " + " + format(inner) + " = " + format(total));
        return total;
    }

    private static long retry(String name, RetryConfig retry, long attempt, List<String> steps) {
        int attempts = retry.maxAttempts();
        boolean exponential = retry.backoff() == RetryConfig.Backoff.EXPONENTIAL;
        long delay = retry.delay().toNanos();
        long maxDelay = retry.maxDelay().toNanos();
        long total = multiply(attempt, attempts);
        List<String> waits = new ArrayList<>();
        long waited = 0;
        for (int failed = 1; failed < attempts; failed++) {
            long wait = baseDelay(exponential, delay, retry.multiplier(), maxDelay, failed);
            waited = add(waited, wait);
            if (failed <= LISTED_WAITS) {
                waits.add(format(wait));
            }
        }
        total = add(total, waited);
        StringBuilder step = new StringBuilder(name).append(": ").append(attempts)
                .append(attempts == 1 ? " attempt × " : " attempts × ").append(format(attempt));
        if (attempts > 1) {
            step.append(" + waits ").append(String.join(" + ", waits));
            if (attempts - 1 > LISTED_WAITS) {
                step.append(" + … (").append(attempts - 1).append(" waits, ").append(format(waited)).append(" in all)");
            }
        }
        step.append(" = ").append(format(total));
        long maxDuration = retry.maxDuration().toNanos();
        if (maxDuration > 0) {
            long capped = add(maxDuration, attempt); // no retry starts after maxDuration; the last one runs to its end
            if (capped < total) {
                step.append("; maxDuration ").append(format(maxDuration)).append(" + one attempt = ").append(format(capped));
                total = capped;
            }
        }
        steps.add(step.toString());
        return total;
    }

    /**
     * The delay before the retry that follows {@code attempts} failed attempts, before jitter (which only shortens
     * it). {@link RetryPolicy} waits these very delays, so the worst case cannot drift from them.
     */
    static long baseDelay(boolean exponential, long delayNanos, double multiplier, long maxDelayNanos, int attempts) {
        if (!exponential) {
            return delayNanos;
        }
        double delay = delayNanos * Math.pow(multiplier, attempts - 1.0);
        return delay >= maxDelayNanos ? maxDelayNanos : (long) delay;
    }

    private static long hedge(String name, HedgeConfig hedge, long attempt, List<String> steps) {
        int attempts = hedge.maxAttempts();
        long delay = hedge.delay().toNanos();
        long start = multiply(delay, attempts - 1L); // the last attempt starts at the latest after this
        long total = add(start, attempt);
        steps.add(name + ": the last of " + attempts + " attempts starts after " + (attempts - 1) + " × "
                + format(delay) + " + " + format(attempt) + " = " + format(total));
        return total;
    }

    private static String name(PolicyConfig layer) {
        return switch (layer) {
            case RetryConfig c -> "Retry";
            case HedgeConfig c -> "Hedge";
            case CircuitBreakerConfig c -> "CircuitBreaker";
            case RateLimiterConfig c -> "RateLimiter";
            case AdaptiveLimitConfig c -> "AdaptiveLimit";
            case TimeoutConfig c -> "Timeout";
            case BulkheadConfig c -> "Bulkhead";
        };
    }

    private static long add(long a, long b) {
        long sum = a + b;
        return a == UNBOUNDED || b == UNBOUNDED || sum < 0 ? UNBOUNDED : sum; // non-negative terms: overflow wraps
    }

    private static long multiply(long a, long b) { // non-negative terms: UNBOUNDED times one stays UNBOUNDED
        long high = Math.multiplyHigh(a, b);
        long product = a * b;
        return high != 0 || product < 0 ? UNBOUNDED : product;
    }

    /**
     * A duration for messages: {@code 9.4s}, {@code 200ms}, {@code 1.5us}, {@code 30ns}; {@code no bound} for
     * {@link #UNBOUNDED}.
     *
     * @param nanos the duration
     * @return it, readable
     */
    public static String format(long nanos) {
        if (nanos == UNBOUNDED) {
            return "no bound";
        }
        if (nanos < 1_000) {
            return nanos + "ns";
        }
        if (nanos < 1_000_000) {
            return decimal(nanos, 1_000) + "us";
        }
        if (nanos < 1_000_000_000) {
            return decimal(nanos, 1_000_000) + "ms";
        }
        return decimal(nanos, 1_000_000_000) + "s";
    }

    private static String decimal(long nanos, long unit) {
        return BigDecimal.valueOf(nanos).divide(BigDecimal.valueOf(unit)).stripTrailingZeros().toPlainString();
    }

    /**
     * The longest a call can take, in nanoseconds; {@link #UNBOUNDED} if nothing bounds it.
     *
     * @return the worst case
     */
    public long nanos() {
        return nanos;
    }

    /**
     * Whether something bounds the call: a timeout around the method, or around everything that may wait.
     *
     * @return {@code nanos() != UNBOUNDED}
     */
    public boolean bounded() {
        return nanos != UNBOUNDED;
    }

    /**
     * How the worst case was summed, one line per layer from the method outwards.
     *
     * @return the sum, term by term
     */
    public String explain() {
        StringBuilder out = new StringBuilder();
        for (String step : steps) {
            out.append(out.isEmpty() ? "  " : "\n  ").append(step);
        }
        return out.toString();
    }

    @Override
    public String toString() {
        return format(nanos) + "\n" + explain();
    }
}
