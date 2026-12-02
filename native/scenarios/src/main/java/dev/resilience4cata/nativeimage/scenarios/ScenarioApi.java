package dev.resilience4cata.nativeimage.scenarios;

import dev.resilience4cata.Pipeline;
import dev.resilience4cata.ResilienceRegistry;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;

/**
 * What the {@code /scenarios} routes do, the same in every application: each framework's controller only maps its
 * routes here. Every answer is text, so that the tests read the same thing whatever the framework does with an
 * exception: the value, {@code failed: <exception>} for a call a policy refused or that failed, or
 * {@code fallback: <exception>}.
 *
 * <table>
 * <caption>Routes</caption>
 * <tr><th>Route</th><th>Method</th></tr>
 * <tr><td>{@code POST /scenarios/reset}</td><td>{@link #reset()}</td></tr>
 * <tr><td>{@code POST /scenarios/backend/failures/{count}}</td><td>{@link #fail(int)}</td></tr>
 * <tr><td>{@code GET /scenarios/backend/calls}</td><td>{@link #calls()}</td></tr>
 * <tr><td>{@code GET /scenarios/backend/held}</td><td>{@link #held()}</td></tr>
 * <tr><td>{@code POST /scenarios/backend/release}</td><td>{@link #release()}</td></tr>
 * <tr><td>{@code GET /scenarios/beans}</td><td>{@link #beans()}</td></tr>
 * <tr><td>{@code GET /scenarios/{name}}</td><td>{@link #run(String)}, for each name in {@link #NAMES}</td></tr>
 * <tr><td>{@code GET /scenarios/rate/permits}</td><td>{@link #permits()}</td></tr>
 * <tr><td>{@code GET /scenarios/breaker/transitions}</td><td>{@link #transitions()}</td></tr>
 * <tr><td>{@code POST /scenarios/breaker/force-open}</td><td>{@link #forceOpen()}</td></tr>
 * </table>
 */
public final class ScenarioApi {

    /** The scenarios' circuit breaker, which the applications' {@code down-when-open} names. */
    public static final String BREAKER = "scenario-breaker";

    /** The scenarios that {@code GET /scenarios/{name}} runs. */
    public static final List<String> NAMES = List.of(
            "configured", "breaker", "bulkhead", "rate", "adaptive", "timeout", "async-timeout", "hedge", "pipeline");

    private final ResilienceRegistry registry;
    private final ScenarioBackend backend;
    private final ScenarioCalls calls;
    private final ScenarioListener listener;
    private final Pipeline<String> pipeline;

    public ScenarioApi(ResilienceRegistry registry, ScenarioBackend backend, ScenarioCalls calls,
            ScenarioListener listener) {
        this.registry = registry;
        this.backend = backend;
        this.calls = calls;
        this.listener = listener;
        this.pipeline = Pipeline.builder(registry, "scenario-pipeline", String.class)
                .retry(retry -> retry.maxAttempts(2).delay(Duration.ofMillis(1)))
                .timeout(timeout -> timeout.timeout(Duration.ofSeconds(5)))
                .build();
    }

    /** Before each test: the backend answers again, held calls are released and the breaker is closed. */
    public String reset() {
        backend.reset();
        registry.circuitBreaker(BREAKER).reset();
        listener.transitions();
        return "reset";
    }

    public String fail(int count) {
        backend.fail(count);
        return "failing " + count;
    }

    public String calls() {
        return Integer.toString(backend.calls());
    }

    public String held() {
        return Integer.toString(backend.held());
    }

    public String release() {
        backend.release();
        return "released";
    }

    /** The class of the bean that implements the calls: the generated subclass, {@code ScenarioPolicies$Resilient}. */
    public String beans() {
        return calls.getClass().getName();
    }

    /** Runs one of {@link #NAMES}; an unknown name answers {@code unknown: <name>}. */
    public String run(String name) {
        return switch (name) {
            case "configured" -> outcome(calls::configured);
            case "breaker" -> outcome(calls::breaker);
            case "bulkhead" -> outcome(calls::bulkhead);
            case "rate" -> outcome(calls::rate);
            case "adaptive" -> outcome(calls::adaptive);
            case "timeout" -> outcome(calls::timeout);
            case "async-timeout" -> outcome(() -> calls.asyncTimeout().join());
            case "hedge" -> outcome(() -> calls.hedge().join());
            case "pipeline" -> outcome(() -> pipeline.execute(() -> backend.call("pipeline")));
            default -> "unknown: " + name;
        };
    }

    public String permits() {
        return Integer.toString(registry.rateLimiter("scenario-rate").availablePermits());
    }

    public String transitions() {
        return Integer.toString(listener.transitions());
    }

    /** Through the breaker's handle, for applications whose framework has no endpoint to do it. */
    public String forceOpen() {
        registry.circuitBreaker(BREAKER).forceOpen();
        return "forced open";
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
