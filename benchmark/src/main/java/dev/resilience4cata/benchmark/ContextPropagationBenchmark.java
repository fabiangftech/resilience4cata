package dev.resilience4cata.benchmark;

import dev.resilience4cata.ContextPropagator;
import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.Resilient;
import dev.resilience4cata.RetryConfig;
import dev.resilience4cata.annotation.Retry;
import dev.resilience4cata.micrometer.MicrometerContextPropagator;
import dev.resilience4cata.opentelemetry.OpenTelemetryContextPropagator;
import io.github.resilience4j.bulkhead.ThreadPoolBulkhead;
import io.github.resilience4j.bulkhead.ThreadPoolBulkheadConfig;
import io.micrometer.context.ContextRegistry;
import io.micrometer.context.ContextSnapshotFactory;
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.core.propagation.PropagatedContextElement;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.ContextKey;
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
 *
 * <p>Two more carry the same value with the propagators the integrations register on their own, to measure what
 * turning them on by default costs: {@code resilience4cataMicrometerPropagator}, a {@link MicrometerContextPropagator}
 * over a {@link ContextRegistry} that knows only this value (Spring Boot, with {@code context-propagation} on the class
 * path), and {@code resilience4cataPropagatedContext}, Micronaut's {@link PropagatedContext} with the value as its one
 * element (Micronaut; the propagator is a copy of the integration's package-private one). And
 * {@code resilience4cataOpenTelemetry}, an {@link OpenTelemetryContextPropagator} with the value in OpenTelemetry's
 * {@link Context} (Quarkus with {@code quarkus-opentelemetry}; here OpenTelemetry's default thread-local storage).
 *
 * <p>{@code *Succeeds*} measure the calls that need no other thread: an asynchronous retry whose first attempt has
 * succeeded. Its retry still captures when the call starts, before it knows, so this is what a propagator costs every
 * call.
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

        /** Succeeds at once: no work starts later, but the retry still captures when the call starts. */
        @Retry(config = "context")
        CompletableFuture<String> succeed();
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

        @Override
        public CompletableFuture<String> succeed() {
            return CompletableFuture.completedFuture("ok");
        }
    }

    /** Like {@link RetriedCallImpl}, but answers with the value of the Micronaut context it sees. */
    static final class MicronautRetriedCall implements RetriedCall {
        private boolean failNext = true;

        @Override
        public CompletableFuture<String> failOnce() {
            boolean fail = failNext;
            failNext = !fail;
            if (fail) {
                return CompletableFuture.failedFuture(FakeService.FAILURE);
            }
            return CompletableFuture.completedFuture(PropagatedContext.find()
                    .flatMap(context -> context.find(RequestElement.class)).map(RequestElement::value).orElse("none"));
        }

        @Override
        public CompletableFuture<String> succeed() {
            return CompletableFuture.completedFuture("ok");
        }
    }

    /** Like {@link RetriedCallImpl}, but answers with the value of the OpenTelemetry context it sees. */
    static final class OpenTelemetryRetriedCall implements RetriedCall {
        private boolean failNext = true;

        @Override
        public CompletableFuture<String> failOnce() {
            boolean fail = failNext;
            failNext = !fail;
            if (fail) {
                return CompletableFuture.failedFuture(FakeService.FAILURE);
            }
            return CompletableFuture.completedFuture(String.valueOf(Context.current().get(OTEL_REQUEST)));
        }

        @Override
        public CompletableFuture<String> succeed() {
            return CompletableFuture.completedFuture("ok");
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

    /** OpenTelemetry's key for {@link #REQUEST}'s value. */
    static final ContextKey<String> OTEL_REQUEST = ContextKey.named("request");

    /** Micronaut's element for {@link #REQUEST}'s value. */
    record RequestElement(String value) implements PropagatedContextElement {
    }

    /** A copy of the Micronaut integration's {@code PropagatedContextBinding.PropagatedContextPropagator}. */
    static final class PropagatedContextPropagator implements ContextPropagator {
        private static final Scope NOTHING_TO_UNDO = () -> { };
        private static final Snapshot NO_CONTEXT = () -> NOTHING_TO_UNDO;

        @Override
        public Snapshot capture() {
            if (!PropagatedContext.exists()) {
                return NO_CONTEXT;
            }
            PropagatedContext captured = PropagatedContext.get();
            return () -> captured.propagate()::close;
        }
    }

    /** The registries and the bulkheads, shared by every thread. */
    @State(Scope.Benchmark)
    public static class Shared {

        ResilienceRegistry quiet;
        ResilienceRegistry propagating;
        ResilienceRegistry micrometer;
        ResilienceRegistry micronaut;
        ResilienceRegistry openTelemetry;
        ThreadPoolBulkhead resilience4jQuiet;
        ThreadPoolBulkhead resilience4jPropagating;

        @Setup
        public void setup() {
            quiet = registry(UnaryOperator.identity());
            propagating = registry(builder -> builder.contextPropagator(new RequestPropagator()));
            ContextRegistry contexts = new ContextRegistry()
                    .registerThreadLocalAccessor("request", REQUEST::get, REQUEST::set, REQUEST::remove);
            micrometer = registry(builder -> builder.contextPropagator(MicrometerContextPropagator.create(
                    ContextSnapshotFactory.builder().contextRegistry(contexts).build())));
            micronaut = registry(builder -> builder.contextPropagator(new PropagatedContextPropagator()));
            openTelemetry = registry(builder -> builder.contextPropagator(OpenTelemetryContextPropagator.create()));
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
        RetriedCall micrometer;
        RetriedCall micronaut;
        RetriedCall openTelemetry;
        Supplier<String> callee;
        PropagatedContext.Scope micronautScope;
        io.opentelemetry.context.Scope openTelemetryScope;

        @Setup
        @SuppressWarnings("deprecation") // PropagatedContext.propagate(): thread-local propagation, as in Micronaut 4
        public void setup(Shared shared) {
            REQUEST.set("request-" + Thread.currentThread().threadId());
            quiet = Resilient.of(RetriedCall.class, new RetriedCallImpl(), shared.quiet);
            propagating = Resilient.of(RetriedCall.class, new RetriedCallImpl(), shared.propagating);
            micrometer = Resilient.of(RetriedCall.class, new RetriedCallImpl(), shared.micrometer);
            micronaut = Resilient.of(RetriedCall.class, new MicronautRetriedCall(), shared.micronaut);
            openTelemetry = Resilient.of(RetriedCall.class, new OpenTelemetryRetriedCall(), shared.openTelemetry);
            callee = () -> String.valueOf(REQUEST.get());
            String expected = REQUEST.get();
            // The benchmark thread keeps this context for the whole trial, as a request's thread does for a request.
            micronautScope = PropagatedContext.getOrEmpty().plus(new RequestElement(expected)).propagate();
            check(propagating.failOnce().join(), expected);
            check(micrometer.failOnce().join(), expected);
            check(micronaut.failOnce().join(), expected);
            openTelemetryScope = Context.current().with(OTEL_REQUEST, expected).makeCurrent();
            check(openTelemetry.failOnce().join(), expected);
            check(shared.resilience4jPropagating.executeSupplier(callee).toCompletableFuture().join(), expected);
        }

        @TearDown(Level.Trial)
        public void close() {
            openTelemetryScope.close();
            micronautScope.close();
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
    public String resilience4cataMicrometerPropagator(Calls calls) {
        return calls.micrometer.failOnce().join();
    }

    @Benchmark
    public String resilience4cataPropagatedContext(Calls calls) {
        return calls.micronaut.failOnce().join();
    }

    @Benchmark
    public String resilience4cataOpenTelemetry(Calls calls) {
        return calls.openTelemetry.failOnce().join();
    }

    @Benchmark
    public String resilience4cataSucceedsOpenTelemetry(Calls calls) {
        return calls.openTelemetry.succeed().join();
    }

    @Benchmark
    public String resilience4cataSucceedsNoPropagator(Calls calls) {
        return calls.quiet.succeed().join();
    }

    @Benchmark
    public String resilience4cataSucceedsWithPropagator(Calls calls) {
        return calls.propagating.succeed().join();
    }

    @Benchmark
    public String resilience4cataSucceedsMicrometerPropagator(Calls calls) {
        return calls.micrometer.succeed().join();
    }

    @Benchmark
    public String resilience4cataSucceedsPropagatedContext(Calls calls) {
        return calls.micronaut.succeed().join();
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
