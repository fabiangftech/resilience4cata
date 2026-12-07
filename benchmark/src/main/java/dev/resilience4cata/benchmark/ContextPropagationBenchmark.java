package dev.resilience4cata.benchmark;

import dev.resilience4cata.ContextPropagator;
import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.Resilient;
import dev.resilience4cata.RetryConfig;
import dev.resilience4cata.annotation.Retry;
import io.github.resilience4j.bulkhead.ThreadPoolBulkhead;
import io.github.resilience4j.bulkhead.ThreadPoolBulkheadConfig;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Warmup;

/**
 * What carrying a thread-local value (an MDC entry, say) to another thread costs in each library, with and without a
 * context propagator. The two libraries move work to another thread in different places, so each runs its own:
 *
 * <ul>
 *   <li>resilience4cata: an asynchronous retry whose first attempt fails, so that the second starts on a new virtual
 *       thread, where a {@link ContextPropagator} on the registry restores the value
 *       ({@code resilience4cata*}).</li>
 *   <li>Resilience4j 2.4.0: a {@link ThreadPoolBulkhead} of four threads, the policy its
 *       {@link io.github.resilience4j.core.ContextPropagator} applies to, running a supplier on one of its threads
 *       ({@code resilience4j*}).</li>
 * </ul>
 *
 * <p>The totals are not comparable with each other (a new virtual thread against a pool thread); what is, is what
 * the propagator adds in each library: {@code *WithPropagator} minus {@code *NoPropagator}. Both propagators do the
 * same work, one read on the caller's thread, a set before the work and a reset after it. The callee returns the
 * value it sees, which the setup checks, so neither the value nor its propagation can be optimized away. The
 * registry and the bulkhead are shared by every thread.
 */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(value = 3, jvmArgsAppend = {"-Xms1g", "-Xmx1g"})
public class ContextPropagationBenchmark {

    /** The value that travels: one per benchmark thread. */
    static final ThreadLocal<String> REQUEST = new ThreadLocal<>();

    /** An asynchronous call retried once: the second attempt runs on a new virtual thread. */
    public interface RetriedCall {
        @Retry(config = "context")
        CompletableFuture<String> failOnce();
    }

    /** Fails every other call, then answers with the value it sees. Not thread-safe: one per thread. */
    static final class RetriedCallImpl implements RetriedCall {
        private boolean failNext = true;

        @Override
        public CompletableFuture<String> failOnce() {
            boolean fail = failNext;
            failNext = !fail;
            if (fail) {
                return CompletableFuture.failedFuture(FakeService.FAILURE);
            }
            return CompletableFuture.completedFuture(String.valueOf(REQUEST.get()));
        }
    }

    /** resilience4cata's propagator for {@link #REQUEST}. */
    static final class RequestPropagator implements ContextPropagator {
        @Override
        public Snapshot capture() {
            String value = REQUEST.get();
            return () -> {
                String previous = REQUEST.get();
                REQUEST.set(value);
                return () -> REQUEST.set(previous);
            };
        }
    }

    /** Resilience4j's propagator for {@link #REQUEST}. */
    static final class Resilience4jRequestPropagator implements io.github.resilience4j.core.ContextPropagator<String> {
        @Override
        public Supplier<Optional<String>> retrieve() {
            return () -> Optional.ofNullable(REQUEST.get());
        }

        @Override
        public Consumer<Optional<String>> copy() {
            return value -> value.ifPresent(REQUEST::set);
        }

        @Override
        public Consumer<Optional<String>> clear() {
            return value -> REQUEST.remove();
        }
    }

    /** The registries and the bulkheads, shared by every thread. */
    @State(Scope.Benchmark)
    public static class Shared {

        ResilienceRegistry quiet;
        ResilienceRegistry propagating;
        ThreadPoolBulkhead resilience4jQuiet;
        ThreadPoolBulkhead resilience4jPropagating;

        @Setup
        public void setup() {
            quiet = registry(UnaryOperator.identity());
            propagating = registry(builder -> builder.contextPropagator(new RequestPropagator()));
            resilience4jQuiet = ThreadPoolBulkhead.of("quiet", pool().build());
            resilience4jPropagating = ThreadPoolBulkhead.of("propagating",
                    pool().contextPropagator(new Resilience4jRequestPropagator()).build());
        }

        @TearDown(Level.Trial)
        public void close() throws Exception {
            resilience4jQuiet.close();
            resilience4jPropagating.close();
        }

        private static ResilienceRegistry registry(UnaryOperator<ResilienceRegistry.Builder> propagator) {
            return propagator.apply(ResilienceRegistry.builder())
                    .retry("context", r -> r.maxAttempts(2).delay(Duration.ZERO)
                            .backoff(RetryConfig.Backoff.FIXED).jitter(RetryConfig.Jitter.NONE))
                    .build();
        }

        private static ThreadPoolBulkheadConfig.Builder pool() {
            return ThreadPoolBulkheadConfig.custom().coreThreadPoolSize(4).maxThreadPoolSize(4).queueCapacity(1000);
        }
    }

    /** Each thread's value and calls. */
    @State(Scope.Thread)
    public static class Calls {

        RetriedCall quiet;
        RetriedCall propagating;
        Supplier<String> callee;

        @Setup
        public void setup(Shared shared) {
            REQUEST.set("request-" + Thread.currentThread().threadId());
            quiet = Resilient.of(RetriedCall.class, new RetriedCallImpl(), shared.quiet);
            propagating = Resilient.of(RetriedCall.class, new RetriedCallImpl(), shared.propagating);
            callee = () -> String.valueOf(REQUEST.get());
            String expected = REQUEST.get();
            check(propagating.failOnce().join(), expected);
            check(shared.resilience4jPropagating.executeSupplier(callee).toCompletableFuture().join(), expected);
        }

        private static void check(String seen, String expected) {
            if (!expected.equals(seen)) {
                throw new IllegalStateException("the value did not travel: " + seen + " instead of " + expected);
            }
        }
    }

    @Benchmark
    public String resilience4cataNoPropagator(Calls calls) {
        return calls.quiet.failOnce().join();
    }

    @Benchmark
    public String resilience4cataWithPropagator(Calls calls) {
        return calls.propagating.failOnce().join();
    }

    @Benchmark
    public String resilience4jNoPropagator(Shared shared, Calls calls) {
        return shared.resilience4jQuiet.executeSupplier(calls.callee).toCompletableFuture().join();
    }

    @Benchmark
    public String resilience4jWithPropagator(Shared shared, Calls calls) {
        return shared.resilience4jPropagating.executeSupplier(calls.callee).toCompletableFuture().join();
    }
}
