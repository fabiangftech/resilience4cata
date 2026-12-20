package dev.resilience4cata.loadtest.spring.r4j;

import dev.resilience4cata.loadtest.common.DownstreamClient;
import io.github.resilience4j.bulkhead.annotation.Bulkhead;
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import io.github.resilience4j.retry.annotation.Retry;
import io.github.resilience4j.timelimiter.annotation.TimeLimiter;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.springframework.stereotype.Component;

/**
 * The downstream call with resilience4j-spring-boot4's annotations: its aspects run in a CGLIB proxy, nested as
 * {@code Retry(CircuitBreaker(TimeLimiter(Bulkhead(call))))}, the same order as resilience4cata's. The instance
 * {@code downstream} is configured in {@code application.properties} with the settings of every variant.
 *
 * <p>Fairness adjustment: {@code @TimeLimiter} only applies to methods that return a {@code CompletionStage}, so the
 * method runs the HttpClient call on a virtual thread of its own ({@code supplyAsync} on a virtual-thread-per-task
 * executor) and the controller waits for it; the four aspects then take their asynchronous path, the retry scheduling
 * its next attempt on the starter's scheduler. On timeout the starter cancels the future, but cancelling a
 * {@code CompletableFuture} does not interrupt the task: the HttpClient exchange runs on until the stub answers (or the
 * client's 2 s backstop), as it would in any application that uses the starter this way.
 */
@Component
public class DownstreamCalls implements AutoCloseable {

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

    @Override
    public void close() {
        executor.shutdownNow();
    }
}
