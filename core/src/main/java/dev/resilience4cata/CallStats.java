package dev.resilience4cata;

import java.util.List;

/**
 * How many calls a policy instance has seen since it was created, by outcome, and with {@code recordLatency} how long
 * they took: what the metrics modules export as call counts and latency. Kept only when the instance's
 * {@code recordCalls} or {@code recordLatency} is on ({@link CircuitBreakerConfig#recordCalls()},
 * {@link RetryConfig#recordCalls()}, {@link TimeoutConfig#recordCalls()}, and their {@code recordLatency()}); the
 * handle's {@code callStats()} returns {@code null} otherwise. Counting reads no clock; timing reads it twice per
 * call.
 *
 * <p>The outcomes, in the order of {@link #outcomes()}:
 * <ul>
 *   <li>circuit breaker: {@code success}, {@code failure}, {@code ignored}, as the breaker classified the call.
 *       Calls it rejected are not counted here (the {@code r4c.calls.rejected} counter has them).</li>
 *   <li>retry: {@code success_without_retry}, {@code success_with_retry}, {@code failure_without_retry},
 *       {@code failure_with_retry}. The duration covers every attempt and the waits between them.</li>
 *   <li>timeout: {@code success}, {@code failure}, {@code timeout}.</li>
 * </ul>
 *
 * <p>Counts and totals only grow. They are read without locking while calls go on, so two reads may belong to
 * slightly different moments. Implemented by the library.
 *
 * @since 1.4.0
 */
public interface CallStats {

    /**
     * The outcomes this instance counts, in a fixed order.
     *
     * @return the outcome names
     */
    List<String> outcomes();

    /**
     * Calls that ended with {@code outcome}.
     *
     * @param outcome one of {@link #outcomes()}
     * @return the count
     * @throws IllegalArgumentException if {@code outcome} is not one of {@link #outcomes()}
     */
    long count(String outcome);

    /**
     * Whether durations are summed: the instance's {@code recordLatency} is on.
     *
     * @return {@code true} if {@link #totalNanos} has the durations
     */
    boolean timed();

    /**
     * The summed duration of the calls that ended with {@code outcome}, in nanoseconds of the registry's clock.
     *
     * @param outcome one of {@link #outcomes()}
     * @return the total, in nanoseconds; {@code 0} when not {@link #timed()}
     * @throws IllegalArgumentException if {@code outcome} is not one of {@link #outcomes()}
     */
    long totalNanos(String outcome);
}
