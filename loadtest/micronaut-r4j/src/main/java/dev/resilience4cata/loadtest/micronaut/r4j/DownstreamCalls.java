package dev.resilience4cata.loadtest.micronaut.r4j;

import dev.resilience4cata.loadtest.common.DownstreamClient;
import io.github.resilience4j.micronaut.annotation.Bulkhead;
import io.github.resilience4j.micronaut.annotation.CircuitBreaker;
import io.github.resilience4j.micronaut.annotation.Retry;
import io.github.resilience4j.micronaut.annotation.TimeLimiter;
import jakarta.annotation.PreDestroy;
import jakarta.inject.Singleton;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The downstream call with resilience4j-micronaut's annotations: Micronaut's compile-time AOP proxy runs its
 * interceptors, nested as {@code Retry(CircuitBreaker(TimeLimiter(Bulkhead(call))))}, the same order as
 * resilience4cata's. The instance {@code downstream} is configured in {@code application.properties} with the settings
 * of every variant.
 *
 * <p>Fairness adjustment, as in the Spring Boot service: on a synchronous method the integration's time limiter runs
 * the call with {@code CompletableFuture.supplyAsync} on the common {@code ForkJoinPool}, whose few threads a blocking
 * HTTP call would exhaust. So the method returns a {@code CompletableFuture}, running the HttpClient call on a virtual
 * thread of its own, and the controller waits for it; the interceptors take their asynchronous path, the retry
 * scheduling its next attempt on Micronaut's scheduled executor. On timeout the future is cancelled, which does not
 * interrupt the task: the exchange runs on until the stub answers (or the client's 2 s backstop).
 *
 * <p>Observed, not adjusted: a retried attempt does not go through the inner interceptors again. With the stub
 * answering in 300 ms, a call's first attempt times out after 100 ms and its second answers 200 after about 430 ms in
 * all, with no time limiter (local check, 2026-12-18). The retry interceptor calls {@code proceed()} on the same
 * invocation context again, which most likely resumes Micronaut's interceptor chain after its last interceptor. That
 * is how the integration behaves, so it is measured as it is: in this service only the first attempt of a call is
 * timed, counted by the breaker and held in the bulkhead.
 */
@Singleton
public class DownstreamCalls {

    private final DownstreamClient client = DownstreamClient.fromEnvironment();
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    /**
     * Calls the stub.
     *
     * @return the response body, when it arrives
     */
    @Retry(name = "downstream")
    @CircuitBreaker(name = "downstream")
    @TimeLimiter(name = "downstream")
    @Bulkhead(name = "downstream")
    public CompletableFuture<String> call() {
        return CompletableFuture.supplyAsync(client::callUnchecked, executor);
    }

    @PreDestroy
    void close() {
        executor.shutdownNow();
    }
}
