package dev.resilience4cata.nativeimage.scenarios;

import dev.resilience4cata.AttemptStats;
import dev.resilience4cata.CallTimeoutException;
import dev.resilience4cata.CircuitBreakerSnapshot;
import dev.resilience4cata.Deadline;
import dev.resilience4cata.DeadlineExceededException;
import dev.resilience4cata.Pipeline;
import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.RetryConfig;
import java.time.Duration;
import java.util.List;
import java.util.StringJoiner;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;

/**
 * What the {@code /features} routes do, the same in every application: the features that 1.4.0 added (deadlines,
 * {@code @Timeout(total)}, {@code @PolicyOrder} and {@code Pipeline.order}, attempt counts, context propagation), with
 * each framework's controller only mapping its routes here, as {@link ScenarioApi} does for the older scenarios. Every
 * answer is text: the value, {@code failed: <exception>} or {@code fallback: <exception>}.
 *
 * <table>
 * <caption>Routes</caption>
 * <tr><th>Route</th><th>Method</th></tr>
 * <tr><td>{@code POST /features/reset}</td><td>{@link #reset()}</td></tr>
 * <tr><td>{@code POST /features/backend/failures/{count}}</td><td>{@link #fail(int)}</td></tr>
 * <tr><td>{@code GET /features/backend/calls}</td><td>{@link #calls()}</td></tr>
 * <tr><td>{@code GET /features/beans}</td><td>{@link #beans()}</td></tr>
 * <tr><td>{@code GET /features/breaker/{id}}</td><td>{@link #breaker(String)}</td></tr>
 * <tr><td>{@code GET /features/attempts/stats}</td><td>{@link #attemptStats()}</td></tr>
 * <tr><td>{@code GET /features/context}</td><td>{@link #context()}</td></tr>
 * <tr><td>{@code GET /features/deadline/{name}}</td><td>{@link #underRequestDeadline(String)}, inside the deadline
 *     the application opens from the {@code X-Request-Timeout} header; out of time it answers 504</td></tr>
 * <tr><td>{@code GET /features/{name}}</td><td>{@link #run(String)}, for each name in {@link #NAMES}</td></tr>
 * </table>
 */
public final class FeatureApi {

    /** The annotated method's breaker, outside its retry ({@code @PolicyOrder}). */
    public static final String ORDER = "feature-order";

    /** The pipeline whose breaker is outside its retry ({@code Pipeline.Builder.order}). */
    public static final String PIPELINE_ORDER = "feature-pipeline-order";

    /** The retry whose attempts are counted ({@code recordAttempts} and {@code recordLatency}). */
    public static final String ATTEMPTS = "feature-attempts";

    /** The retry that a deadline stops. */
    public static final String DEADLINE_RETRY = "feature-deadline-retry";

    /** The header in which the client says how long it will wait, in milliseconds. */
    public static final String TIMEOUT_HEADER = "X-Request-Timeout";

    /** The value the caller puts in {@link FeatureContext} before {@link #context()}. */
    public static final String CONTEXT_VALUE = "request-7";

    /** The scenarios that {@code GET /features/{name}} runs. */
    public static final List<String> NAMES = List.of("deadline-retry", "deadline-expired", "deadline-current", "total",
            "total-expired", "ordered", "pipeline-order", "pipeline-total", "attempts");

    private final ResilienceRegistry registry;
    private final FeatureBackend backend;
    private final FeatureCalls calls;
    private final Pipeline<String> orderedPipeline;
    private final Pipeline<String> totalPipeline;

    public FeatureApi(ResilienceRegistry registry, FeatureBackend backend, FeatureCalls calls) {
        this.registry = registry;
        this.backend = backend;
        this.calls = calls;
        this.orderedPipeline = Pipeline.builder(registry, PIPELINE_ORDER, String.class)
                .retry(retry -> retry.maxAttempts(3).delay(Duration.ofMillis(1)))
                .circuitBreaker(breaker -> breaker.windowSize(10).minimumCalls(10))
                .order(Pipeline.Layer.CIRCUIT_BREAKER, Pipeline.Layer.RETRY)
                .build();
        this.totalPipeline = Pipeline.builder(registry, "feature-pipeline-total", String.class)
                .retry(retry -> retry.maxAttempts(3).delay(Duration.ofHours(1)).maxDelay(Duration.ofHours(1))
                        .jitter(RetryConfig.Jitter.NONE))
                .timeout(timeout -> timeout.total(Duration.ofMinutes(1)))
                .build();
    }

    /** Before each test: the backend answers again and the breakers are closed and empty. */
    public String reset() {
        backend.reset();
        registry.circuitBreaker(ORDER).reset();
        registry.circuitBreaker(PIPELINE_ORDER).reset();
        return "reset";
    }

    public String fail(int count) {
        backend.fail(count);
        return "failing " + count;
    }

    public String calls() {
        return Integer.toString(backend.calls());
    }

    /** The class of the bean that implements the calls: the generated subclass, {@code FeaturePolicies$Resilient}. */
    public String beans() {
        return calls.getClass().getName();
    }

    /** Runs one of {@link #NAMES}; an unknown name answers {@code unknown: <name>}. */
    public String run(String name) {
        return switch (name) {
            // A minute leaves no time for the retry's delay of an hour: it gives up after the first attempt.
            case "deadline-retry" -> outcome(() -> Deadline.after(Duration.ofMinutes(1)).call(calls::deadlineRetry));
            // A deadline that has already passed: rejected before the method is called.
            case "deadline-expired" -> outcome(() -> Deadline.after(Duration.ZERO).call(calls::deadlineTimeout));
            case "deadline-current" -> outcome(() -> Deadline.after(Duration.ofMinutes(1)).call(FeatureApi::current));
            case "total" -> outcome(calls::total);
            case "total-expired" -> outcome(() -> Deadline.after(Duration.ZERO).call(calls::total));
            case "ordered" -> outcome(calls::ordered);
            case "pipeline-order" -> outcome(() -> orderedPipeline.execute(() -> backend.call("pipeline-order")));
            case "pipeline-total" -> outcome(() -> totalPipeline.execute(() -> backend.call("pipeline-total")));
            case "attempts" -> outcome(calls::attempts);
            default -> "unknown: " + name;
        };
    }

    /** A breaker's window: {@code buffered=<calls> failed=<calls>}. */
    public String breaker(String id) {
        CircuitBreakerSnapshot snapshot = registry.circuitBreaker(id).snapshot();
        return "buffered=" + snapshot.bufferedCalls() + " failed=" + snapshot.failedCalls();
    }

    /**
     * The attempts of {@link #ATTEMPTS} through {@code RetryHandle.attemptStats()}: {@code <attempt>:<outcome>=<count>}
     * for each count above 0, then {@code timed=<boolean>} and {@code durations=<boolean>}, whether every counted
     * attempt has a duration.
     */
    public String attemptStats() {
        AttemptStats stats = registry.retry(ATTEMPTS).attemptStats();
        if (stats == null) {
            return "no attempt stats";
        }
        StringJoiner text = new StringJoiner(" ");
        boolean durations = true;
        for (String attempt : stats.attempts()) {
            for (String outcome : stats.outcomes()) {
                long count = stats.count(attempt, outcome);
                if (count > 0) {
                    text.add(attempt + ":" + outcome + "=" + count);
                    durations &= stats.totalNanos(attempt, outcome) > 0;
                }
            }
        }
        return text.add("timed=" + stats.timed()).add("durations=" + durations).toString();
    }

    /**
     * An asynchronous retry called with {@link #CONTEXT_VALUE} in {@link FeatureContext}: its first attempt fails, and
     * the second, on another thread, answers what it sees.
     */
    public String context() {
        CompletableFuture<String> stage;
        FeatureContext.set(CONTEXT_VALUE);
        try {
            backend.fail(1);
            stage = calls.contextRetry();
        } finally {
            FeatureContext.set(null);
        }
        return outcome(stage::join);
    }

    /**
     * Inside the deadline the application opened from {@link #TIMEOUT_HEADER}: {@code timeout} or {@code retry}. A
     * {@link DeadlineExceededException} or a {@link CallTimeoutException} goes to the framework, which answers 504;
     * any other failure is the answer.
     */
    public String underRequestDeadline(String name) {
        try {
            return switch (name) {
                case "timeout" -> calls.deadlineTimeout();
                case "retry" -> calls.deadlineRetry();
                default -> "unknown: " + name;
            };
        } catch (DeadlineExceededException | CallTimeoutException outOfTime) {
            throw outOfTime;
        } catch (RuntimeException e) {
            return "failed: " + e.getClass().getSimpleName();
        }
    }

    private static String current() {
        Deadline current = Deadline.current();
        if (current == null) {
            return "no deadline";
        }
        Duration left = current.remaining();
        return !current.expired() && left.compareTo(Duration.ofMinutes(1)) <= 0 ? "time left" : "wrong: " + left;
    }

    private static String outcome(Callable<String> call) {
        try {
            return call.call();
        } catch (Exception e) {
            Throwable cause = e;
            while ((cause instanceof CompletionException || cause instanceof ExecutionException) && cause.getCause() != null) {
                cause = cause.getCause();
            }
            return "failed: " + cause.getClass().getSimpleName();
        }
    }
}
