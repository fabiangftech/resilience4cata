package dev.resilience4cata.loadtest.r4j;

import dev.resilience4cata.loadtest.common.Outcome;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;

/** The outcome of a call that Resilience4j protected, in every Resilience4j service (core API, Spring, Micronaut). */
public final class R4jOutcomes {

    private R4jOutcomes() {
    }

    /**
     * The outcome of a failed call.
     *
     * @param failure the exception the call threw, possibly wrapped by a {@code CompletableFuture}
     * @return the outcome
     */
    public static Outcome of(Throwable failure) {
        Throwable cause = failure;
        while ((cause instanceof CompletionException || cause instanceof ExecutionException) && cause.getCause() != null) {
            cause = cause.getCause();
        }
        if (cause instanceof CallNotPermittedException || cause instanceof BulkheadFullException) {
            return Outcome.REJECTED;
        }
        if (cause instanceof TimeoutException) {
            return Outcome.TIMED_OUT;
        }
        return Outcome.ofOther(cause);
    }
}
