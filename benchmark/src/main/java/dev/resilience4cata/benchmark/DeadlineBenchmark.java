package dev.resilience4cata.benchmark;

import dev.resilience4cata.Deadline;
import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.Resilient;
import dev.resilience4cata.annotation.Hedge;
import dev.resilience4cata.annotation.Retry;
import dev.resilience4cata.annotation.Timeout;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;

/**
 * What deadlines cost the policies that honor them, on calls that succeed at once: a retry around a timeout, called
 * synchronously and asynchronously, and a hedge.
 *
 * <ul>
 *   <li>{@code *NoDeadline}: no deadline was ever created in the JVM. JMH runs each benchmark in forks of its own, so
 *       these never see one; this is what every application that does not use deadlines pays.</li>
 *   <li>{@code *DeadlineElsewhere}: the setup has used a deadline once, so the policies read the thread-local on every
 *       call, and find nothing: an application that uses deadlines on some requests, measured on the others.</li>
 *   <li>{@code *WithDeadline}: every call runs inside {@link Deadline#call}, one hour long: the policies read the
 *       clock to work out the time left. {@link #deadlineOnly} is what {@code Deadline.call} itself costs around a
 *       call that does nothing, to subtract.</li>
 * </ul>
 *
 * <p>The before-and-after comparison of the existing benchmarks (no deadline) is in {@code docs/en/benchmarks.md}.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(value = 3, jvmArgsAppend = {"-Xms1g", "-Xmx1g"})
public class DeadlineBenchmark {

    /** The protected calls. */
    public interface Calls {
        @Retry
        @Timeout("1s")
        String sync();

        @Retry
        @Timeout("1s")
        CompletableFuture<String> async();

        @Hedge(delay = "1s", budgetPercent = 0)
        CompletableFuture<String> hedged();
    }

    /** Succeeds at once. Thread-safe. */
    static final class Impl implements Calls {
        private final String value = "ok";
        private final CompletableFuture<String> done = CompletableFuture.completedFuture(value);

        @Override
        public String sync() {
            return value;
        }

        @Override
        public CompletableFuture<String> async() {
            return done;
        }

        @Override
        public CompletableFuture<String> hedged() {
            return done;
        }
    }

    private Calls calls;

    /** Builds the client; creates no deadline. */
    @Setup
    public void setup() {
        calls = Resilient.of(Calls.class, new Impl(), ResilienceRegistry.builder().build());
    }

    @Benchmark
    public String syncNoDeadline() {
        return calls.sync();
    }

    @Benchmark
    public CompletionStage<String> asyncNoDeadline() {
        return calls.async();
    }

    @Benchmark
    public CompletionStage<String> hedgeNoDeadline() {
        return calls.hedged();
    }

    /** The deadline used once in the setup; see {@link Elsewhere}. */
    @Benchmark
    public String syncDeadlineElsewhere(Elsewhere elsewhere) {
        return elsewhere.calls.sync();
    }

    @Benchmark
    public CompletionStage<String> asyncDeadlineElsewhere(Elsewhere elsewhere) {
        return elsewhere.calls.async();
    }

    @Benchmark
    public CompletionStage<String> hedgeDeadlineElsewhere(Elsewhere elsewhere) {
        return elsewhere.calls.hedged();
    }

    @Benchmark
    public String syncWithDeadline(Elsewhere elsewhere) {
        return elsewhere.deadline.call(elsewhere.calls::sync);
    }

    @Benchmark
    public CompletionStage<String> asyncWithDeadline(Elsewhere elsewhere) {
        return elsewhere.deadline.call(elsewhere.calls::async);
    }

    @Benchmark
    public CompletionStage<String> hedgeWithDeadline(Elsewhere elsewhere) {
        return elsewhere.deadline.call(elsewhere.calls::hedged);
    }

    @Benchmark
    public String deadlineOnly(Elsewhere elsewhere) {
        return elsewhere.deadline.call(elsewhere::constant);
    }

    /** A client whose JVM has used a deadline: created in the setup, one hour long. */
    @State(Scope.Benchmark)
    public static class Elsewhere {
        Calls calls;
        Deadline deadline;

        /** Builds the client and uses a deadline once. */
        @Setup
        public void setup() {
            calls = Resilient.of(Calls.class, new Impl(), ResilienceRegistry.builder().build());
            deadline = Deadline.after(Duration.ofHours(1));
            deadline.run(calls::sync);
        }

        String constant() {
            return "ok";
        }
    }
}
