package dev.resilience4cata.examples;

import dev.resilience4cata.annotation.Retry;
import java.io.IOException;
import java.util.concurrent.CompletionStage;

/** A synchronous and an asynchronous retry, for {@link AttemptMetricsBaselineTest}. */
public interface AttemptBaselineClient {

    @Retry(name = "baseline-sync", maxAttempts = 3, delay = "0")
    String sync() throws IOException;

    @Retry(name = "baseline-async", maxAttempts = 3, delay = "0")
    CompletionStage<String> async();
}
