package dev.resilience4cata.examples;

import dev.resilience4cata.Classifier;
import dev.resilience4cata.annotation.Backoff;
import dev.resilience4cata.annotation.CircuitBreaker;
import dev.resilience4cata.annotation.ExhaustedResult;
import dev.resilience4cata.annotation.Fallback;
import dev.resilience4cata.annotation.Jitter;
import dev.resilience4cata.annotation.Retry;
import dev.resilience4cata.annotation.Timeout;
import java.io.IOException;
import org.jspecify.annotations.Nullable;

/** Synchronous retries whose attempts {@link AttemptMetricsEndToEndTest} counts, one instance per method. */
public interface AttemptMetricsClient {

    /** An HTTP-like reply. */
    record Reply(int status, String body) {
    }

    @Retry(name = "attempts-plain", maxAttempts = 3, delay = "100ms", backoff = Backoff.FIXED, jitter = Jitter.NONE)
    String plain() throws IOException;

    @Retry(name = "attempts-return", maxAttempts = 2, delay = "0", classifier = Status.class)
    Reply returning();

    @Retry(name = "attempts-throw", maxAttempts = 2, delay = "0", classifier = Status.class,
            onExhaustedResult = ExhaustedResult.THROW)
    Reply throwing();

    @Retry(name = "attempts-breaker", maxAttempts = 3, delay = "0")
    @CircuitBreaker(name = "attempts-breaker", windowSize = 10, minimumCalls = 10, classifier = Status.class)
    Reply guarded() throws IOException;

    @Retry(name = "attempts-interrupted", maxAttempts = 3, delay = "100ms", backoff = Backoff.FIXED,
            jitter = Jitter.NONE)
    String interrupted() throws IOException;

    @Retry(name = "attempts-fallback", maxAttempts = 2, delay = "0")
    @Fallback(method = "cached")
    String withFallback() throws IOException;

    @Retry(name = "attempts-rejected", maxAttempts = 3, delay = "0")
    @CircuitBreaker(name = "attempts-rejected")
    String rejected() throws IOException;

    @Retry(name = "attempts-deadline", maxAttempts = 3, delay = "0")
    @Timeout("1s")
    String deadlined() throws IOException;

    default String cached(Throwable failure) {
        return "cached";
    }

    /** 5xx is a failure; status 999 is a bug in the classifier. */
    final class Status implements Classifier<Reply> {
        @Override
        public Outcome classify(@Nullable Reply reply, @Nullable Throwable failure) {
            if (failure != null) {
                return Outcome.FAILURE;
            }
            int status = reply == null ? 500 : reply.status();
            if (status == 999) {
                throw new IllegalStateException("classifier bug");
            }
            return status >= 500 ? Outcome.FAILURE : Outcome.SUCCESS;
        }
    }
}
