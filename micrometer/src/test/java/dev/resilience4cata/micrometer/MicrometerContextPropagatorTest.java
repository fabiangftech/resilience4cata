package dev.resilience4cata.micrometer;

import static org.assertj.core.api.Assertions.assertThat;

import dev.resilience4cata.ContextPropagator;
import dev.resilience4cata.Pipeline;
import dev.resilience4cata.ResilienceRegistry;
import io.micrometer.context.ContextRegistry;
import io.micrometer.context.ContextSnapshotFactory;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * The values of Micrometer's thread-local accessors reach a retry's next attempt, started on a new virtual thread
 * after the first attempt failed on a thread of another request, and are gone from that thread afterwards.
 */
class MicrometerContextPropagatorTest {

    private static final ThreadLocal<String> TRACE = new ThreadLocal<>();

    private final ContextRegistry contexts = new ContextRegistry()
            .registerThreadLocalAccessor("trace", TRACE::get, TRACE::set, TRACE::remove);

    @AfterEach
    void clear() {
        TRACE.remove();
    }

    private ResilienceRegistry registry(ContextSnapshotFactory.Builder factory) {
        return ResilienceRegistry.builder()
                .contextPropagator(MicrometerContextPropagator.create(factory.contextRegistry(contexts).build()))
                .build();
    }

    private static Pipeline<String> retry(ResilienceRegistry registry) {
        return Pipeline.builder(registry, "p", String.class).retry(r -> r.maxAttempts(2).delay(Duration.ofMillis(1)))
                .build();
    }

    /** Fails {@code stage} from a thread that holds another request's value. */
    private static void failFromAnotherRequest(CompletableFuture<String> stage) throws InterruptedException {
        Thread client = Thread.ofPlatform().start(() -> {
            TRACE.set("request-2");
            stage.completeExceptionally(new IllegalStateException("boom"));
        });
        client.join();
    }

    @Test
    void aRetrysNextAttemptRunsWithTheCallersValuesNotThoseOfTheThreadThatFailedTheFirst() throws Exception {
        Pipeline<String> pipeline = retry(registry(ContextSnapshotFactory.builder()));
        CompletableFuture<String> first = new CompletableFuture<>();
        AtomicInteger attempts = new AtomicInteger();
        CompletableFuture<Thread> second = new CompletableFuture<>();
        TRACE.set("request-1");
        CompletableFuture<String> result = pipeline.executeAsync(() -> {
            if (attempts.incrementAndGet() == 1) {
                return first;
            }
            second.complete(Thread.currentThread());
            return CompletableFuture.completedFuture(TRACE.get());
        });
        TRACE.remove();
        failFromAnotherRequest(first);

        assertThat(result.get(5, TimeUnit.SECONDS)).isEqualTo("request-1");
        assertThat(second.get().isVirtual()).isTrue();
    }

    /** What {@code work} sees between restore and close of a snapshot captured with {@code captured} set. */
    private static String seen(MicrometerContextPropagator propagator, String captured) {
        TRACE.set(captured);
        ContextPropagator.Snapshot snapshot = propagator.capture();
        TRACE.set("the thread's own");
        ContextPropagator.Scope scope = snapshot.restore();
        String seen = TRACE.get();
        scope.close();
        assertThat(TRACE.get()).as("put back by close").isEqualTo("the thread's own");
        return seen;
    }

    @Test
    void onAThreadThatHasItsOwnValueTheWorkSeesTheCallersAndCloseGivesTheThreadItsOwnBack() {
        MicrometerContextPropagator propagator = MicrometerContextPropagator.create(
                ContextSnapshotFactory.builder().contextRegistry(contexts).build());

        assertThat(seen(propagator, "request-1")).isEqualTo("request-1");
    }

    @Test
    void withClearMissingTheWorkSeesNoValueTheCallerDidNotHave() {
        MicrometerContextPropagator keeps = MicrometerContextPropagator.create(
                ContextSnapshotFactory.builder().contextRegistry(contexts).build());
        MicrometerContextPropagator clears = MicrometerContextPropagator.create(
                ContextSnapshotFactory.builder().contextRegistry(contexts).clearMissing(true).build());

        assertThat(seen(keeps, null)).as("Micrometer's default").isEqualTo("the thread's own");
        assertThat(seen(clears, null)).isNull();
    }
}
