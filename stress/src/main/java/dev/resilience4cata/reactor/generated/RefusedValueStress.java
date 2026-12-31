package dev.resilience4cata.reactor.generated;

import static org.openjdk.jcstress.annotations.Expect.ACCEPTABLE;
import static org.openjdk.jcstress.annotations.Expect.FORBIDDEN;

import dev.resilience4cata.Pipeline;
import dev.resilience4cata.ResilienceRegistry;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import org.openjdk.jcstress.annotations.Actor;
import org.openjdk.jcstress.annotations.Arbiter;
import org.openjdk.jcstress.annotations.JCStressTest;
import org.openjdk.jcstress.annotations.Outcome;
import org.openjdk.jcstress.annotations.State;
import org.openjdk.jcstress.infra.results.II_Result;
import org.reactivestreams.Subscription;
import reactor.core.CoreSubscriber;
import reactor.core.publisher.Mono;
import reactor.util.context.Context;

/**
 * A value that races the end of its call, through every layer between the {@code Mono} and the caller: it is the
 * call's result or it goes to the discard hook, exactly one of them. In the subscriber's package, like
 * {@link StageSubscriberStress}.
 */
public final class RefusedValueStress {

    private RefusedValueStress() {}

    private static final ResilienceRegistry REGISTRY = ResilienceRegistry.builder().build();
    private static final Pipeline<String> LAYERS = Pipeline.builder(REGISTRY, "layers", String.class)
            .circuitBreaker(c -> c.minimumCalls(1_000)).timeout(c -> c.timeout(Duration.ofMinutes(5)))
            .bulkhead(c -> c.maxConcurrent(1_000_000)).build();
    private static final Pipeline<String> HEDGED = Pipeline.builder(REGISTRY, "hedged", String.class)
            .hedge(c -> c.delay(Duration.ZERO).maxAttempts(2).budgetPercent(0)).bulkhead(c -> c.maxConcurrent(1_000_000)).build();

    /** Emits when told to. */
    static final class Source extends Mono<String> implements Subscription {
        volatile CoreSubscriber<? super String> subscriber;

        @Override
        public void subscribe(CoreSubscriber<? super String> actual) {
            subscriber = actual;
            actual.onSubscribe(this);
        }

        void emit(String value) {
            subscriber.onNext(value);
            subscriber.onComplete();
        }

        @Override
        public void request(long n) {
            // emits when told to
        }

        @Override
        public void cancel() {
            // emits anyway, as a value on its way does
        }
    }

    /** The caller's cancel races the value through three layers. */
    @JCStressTest
    @Outcome(id = {"1, 0", "0, 1"}, expect = ACCEPTABLE, desc = "The result, or discarded.")
    @Outcome(id = "0, 0", expect = FORBIDDEN, desc = "Lost.")
    @Outcome(expect = FORBIDDEN, desc = "Used twice.")
    @State
    public static class CancelVsValue {
        final AtomicInteger discards = new AtomicInteger();
        final AtomicInteger results = new AtomicInteger();
        final Source source = new Source();
        final Context context = StageSubscriberStress.discardContext(discards);
        final CompletableFuture<String> call = LAYERS.executeAsync(() -> Monos.stage(source, context));

        public CancelVsValue() {
            call.thenRun(results::incrementAndGet);
        }

        @Actor
        public void cancel() {
            call.cancel(true);
        }

        @Actor
        public void emit() {
            source.emit("value");
        }

        @Arbiter
        public void count(II_Result r) {
            r.r1 = results.get();
            r.r2 = discards.get();
        }
    }

    /** Two attempts answer at once: one is the result, the other is discarded. */
    @JCStressTest
    @Outcome(id = "1, 1", expect = ACCEPTABLE, desc = "One result, one discarded.")
    @Outcome(expect = FORBIDDEN, desc = "A value was lost, or used twice.")
    @State
    public static class AttemptVsAttempt {
        final AtomicInteger discards = new AtomicInteger();
        final AtomicInteger results = new AtomicInteger();
        final AtomicInteger started = new AtomicInteger();
        final Source first = new Source();
        final Source second = new Source();
        final Context context = StageSubscriberStress.discardContext(discards);
        final CompletableFuture<String> call = HEDGED.executeAsync(
                () -> Monos.stage(started.getAndIncrement() == 0 ? first : second, context));

        public AttemptVsAttempt() {
            call.thenRun(results::incrementAndGet);
        }

        @Actor
        public void one() {
            first.emit("one");
        }

        @Actor
        public void two() {
            second.emit("two");
        }

        @Arbiter
        public void count(II_Result r) {
            r.r1 = results.get();
            r.r2 = discards.get();
        }
    }
}
