package dev.resilience4cata.generated;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.resilience4cata.BulkheadConfig;
import dev.resilience4cata.CallTimeoutException;
import dev.resilience4cata.ContextPropagator;
import dev.resilience4cata.Deadline;
import dev.resilience4cata.HedgeConfig;
import dev.resilience4cata.Pipeline;
import dev.resilience4cata.RateLimiterConfig;
import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.RetryConfig;
import dev.resilience4cata.Ticker;
import dev.resilience4cata.TimeoutConfig;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongConsumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * The registry's {@link ContextPropagator}s carry a caller's thread-local into every piece of work the policies start
 * later on another thread for an asynchronous call, around the whole of that work (the attempt, and the caller's
 * stages that complete there), and take it away afterwards; and the three failure rules of {@link ContextPropagator}.
 * The waits are on futures that the work completes, never on time.
 */
class ContextPropagationTest {

    private static final ThreadLocal<String> TRACE = new ThreadLocal<>();

    /** Carries {@link #TRACE}, and counts what it does. */
    private static final class Trace implements ContextPropagator {
        final AtomicInteger captures = new AtomicInteger();
        final AtomicInteger restores = new AtomicInteger();
        /** Released once per close, after the thread-local is put back. */
        final Semaphore closed = new Semaphore(0);

        @Override
        public Snapshot capture() {
            captures.incrementAndGet();
            String captured = TRACE.get();
            return () -> {
                restores.incrementAndGet();
                String previous = TRACE.get();
                set(captured);
                return () -> {
                    set(previous);
                    closed.release();
                };
            };
        }

        private static void set(String value) {
            if (value == null) {
                TRACE.remove();
            } else {
                TRACE.set(value);
            }
        }

        boolean closedOnce() throws InterruptedException {
            return closed.tryAcquire(5, TimeUnit.SECONDS);
        }
    }

    private final Trace trace = new Trace();
    /** Long enough for a slow machine to attach the caller's stage before the timeout: it runs on this thread otherwise. */
    private static final Duration BEFORE_THE_TIMEOUT = Duration.ofMillis(250);

    private final PolicyEnvironment environment = PolicyEnvironment.DEFAULT.withPropagators(List.of(trace));
    private final Thread.UncaughtExceptionHandler handler = Thread.getDefaultUncaughtExceptionHandler();
    private final LinkedBlockingQueue<Throwable> uncaught = new LinkedBlockingQueue<>();

    @AfterEach
    void clear() {
        TRACE.remove();
        Thread.setDefaultUncaughtExceptionHandler(handler);
    }

    private void catchUncaught() {
        Thread.setDefaultUncaughtExceptionHandler((thread, failure) -> uncaught.add(failure));
    }

    /** Fails {@code stage} from a thread that carries another request's value, as an HTTP client's thread would. */
    private static void failFromAnotherRequest(CompletableFuture<String> stage) throws InterruptedException {
        Thread client = Thread.ofPlatform().start(() -> {
            TRACE.set("another request");
            stage.completeExceptionally(new IllegalStateException("boom"));
        });
        client.join();
    }

    private static CompletableFuture<String> seen() {
        return CompletableFuture.completedFuture(String.valueOf(TRACE.get()));
    }

    @Test
    void aRetrysNextAttemptRunsWithTheCallersValueNotTheValueOfTheThreadThatFailedTheFirst() throws Exception {
        RetryPolicy retry = new RetryPolicy("r", RetryConfig.builder().maxAttempts(2).delay(Duration.ofMillis(1))
                .build(), environment);
        CompletableFuture<String> first = new CompletableFuture<>();
        AtomicInteger attempts = new AtomicInteger();
        TRACE.set("request-1");
        CompletableFuture<String> result = retry.executeAsync(() -> attempts.incrementAndGet() == 1 ? first : seen());
        CompletableFuture<String> dependent = result.thenApply(value -> value + " then " + TRACE.get());
        TRACE.remove();

        failFromAnotherRequest(first);

        assertThat(dependent.get(5, TimeUnit.SECONDS)).as("the attempt, and the caller's stage completed with it")
                .isEqualTo("request-1 then request-1");
        assertThat(trace.closedOnce()).isTrue();
        assertThat(trace.captures).hasValue(1);
        assertThat(trace.restores).hasValue(1);
    }

    @Test
    void aHedgeAfterItsDelayRunsWithTheCallersValue() throws Exception {
        HedgePolicy hedge = new HedgePolicy("h", HedgeConfig.builder().delay(Duration.ofMillis(1)).budgetPercent(0)
                .build(), environment);
        AtomicInteger attempts = new AtomicInteger();
        TRACE.set("request-1");
        CompletableFuture<String> result = hedge.executeAsync(() -> attempts.incrementAndGet() == 1
                ? new CompletableFuture<>() : seen());
        TRACE.remove();

        assertThat(result.get(5, TimeUnit.SECONDS)).isEqualTo("request-1");
        assertThat(trace.closedOnce()).isTrue();
    }

    @Test
    void aHedgeAfterAFailureRunsWithTheCallersValueNotTheValueOfTheThreadThatFailedTheFirst() throws Exception {
        HedgePolicy hedge = new HedgePolicy("h", HedgeConfig.builder().delay(Duration.ofSeconds(30)).budgetPercent(0)
                .build(), environment);
        CompletableFuture<String> first = new CompletableFuture<>();
        AtomicInteger attempts = new AtomicInteger();
        TRACE.set("request-1");
        CompletableFuture<String> result = hedge.executeAsync(() -> attempts.incrementAndGet() == 1 ? first : seen());
        TRACE.remove();

        failFromAnotherRequest(first);

        assertThat(result.get(5, TimeUnit.SECONDS)).isEqualTo("request-1");
        assertThat(trace.closedOnce()).isTrue();
    }

    @Test
    void aRateLimitersDelayedStartRunsWithTheCallersValue() throws Exception {
        RateLimiterPolicy limiter = new RateLimiterPolicy("l", RateLimiterConfig.builder().permits(1)
                .period(Duration.ofMillis(20)).maxWait(Duration.ofSeconds(5)).build(), environment);
        limiter.executeAsync(ContextPropagationTest::seen); // takes the only permit
        TRACE.set("request-2");
        CompletableFuture<String> delayed = limiter.executeAsync(ContextPropagationTest::seen);
        TRACE.remove();

        assertThat(delayed.get(5, TimeUnit.SECONDS)).isEqualTo("request-2");
        assertThat(trace.closedOnce()).isTrue();
    }

    @Test
    void aQueuedBulkheadCallRunsWithItsOwnCallersValueNotTheReleasers() throws Exception {
        BulkheadPolicy bulkhead = new BulkheadPolicy("b", BulkheadConfig.builder().maxConcurrent(1)
                .maxWait(Duration.ofSeconds(5)).build(), environment);
        CompletableFuture<String> holding = new CompletableFuture<>();
        TRACE.set("request-1");
        bulkhead.executeAsync(() -> holding);
        TRACE.set("request-2");
        CompletableFuture<String> queued = bulkhead.executeAsync(ContextPropagationTest::seen);
        TRACE.remove();
        assertThat(bulkhead.queuedCalls()).isOne();

        Thread releaser = Thread.ofPlatform().start(() -> {
            TRACE.set("request-1");
            holding.complete("done"); // the hand-off starts the queued call from this thread
        });
        releaser.join();

        assertThat(queued.get(5, TimeUnit.SECONDS)).isEqualTo("request-2");
        assertThat(trace.closedOnce()).isTrue();
    }

    @Test
    void anAsyncTimeoutCompletesTheCallersStagesWithTheCallersValue() throws Exception {
        TimeoutPolicy timeout = new TimeoutPolicy("t", TimeoutConfig.builder().timeout(Duration.ofMillis(10)).build(),
                environment);
        TRACE.set("request-1");
        CompletableFuture<String> handled = timeout.<String>executeAsync(CompletableFuture::new)
                .handle((value, failure) -> failure.getClass().getSimpleName() + " in " + TRACE.get());
        TRACE.remove();

        assertThat(handled.get(5, TimeUnit.SECONDS)).isEqualTo("CallTimeoutException in request-1");
        assertThat(trace.closedOnce()).isTrue();
    }

    /** A ticker whose tasks run on the thread that advances it, as with the testkit's {@code ManualClock}. */
    private static final class StepTicker implements Ticker {
        private final List<FutureTask<Void>> due = new ArrayList<>();

        @Override
        public long read() {
            return 0;
        }

        @Override
        public void sleep(long nanos) {
            // not used: no synchronous call here
        }

        @Override
        public synchronized Future<?> schedule(long delayNanos, Runnable task) {
            FutureTask<Void> future = new FutureTask<>(task, null);
            due.add(future);
            return future;
        }

        @Override
        public void onAdvance(LongConsumer listener) {
            // no watchdog needed here
        }

        void runDue() {
            List<FutureTask<Void>> now;
            synchronized (this) {
                now = new ArrayList<>(due);
                due.clear();
            }
            now.forEach(FutureTask::run);
        }
    }

    @Test
    void onAManualTickerTheWorkRunsWithTheCallersValueAndTheAdvancingThreadGetsItsOwnBack() throws Exception {
        StepTicker ticker = new StepTicker();
        RetryPolicy retry = new RetryPolicy("r", RetryConfig.builder().maxAttempts(2).delay(Duration.ofMillis(1))
                .build(), PolicyEnvironment.of(ticker, null).withPropagators(List.of(trace)));
        CompletableFuture<String> first = new CompletableFuture<>();
        AtomicInteger attempts = new AtomicInteger();
        TRACE.set("request-1");
        CompletableFuture<String> result = retry.executeAsync(() -> attempts.incrementAndGet() == 1 ? first : seen());
        failFromAnotherRequest(first);

        TRACE.set("the test thread's own");
        ticker.runDue(); // the next attempt runs here, on this thread

        assertThat(result.get(5, TimeUnit.SECONDS)).isEqualTo("request-1");
        assertThat(TRACE.get()).as("put back by close").isEqualTo("the test thread's own");
    }

    @Test
    void aCallCancelledBeforeItsWorkStartsNeverRestores() throws Exception {
        StepTicker ticker = new StepTicker();
        RetryPolicy retry = new RetryPolicy("r", RetryConfig.builder().maxAttempts(2).delay(Duration.ofMillis(1))
                .build(), PolicyEnvironment.of(ticker, null).withPropagators(List.of(trace)));
        CompletableFuture<String> first = new CompletableFuture<>();
        AtomicInteger attempts = new AtomicInteger();
        TRACE.set("request-1");
        CompletableFuture<String> result = retry.executeAsync(() -> attempts.incrementAndGet() == 1 ? first : seen());
        failFromAnotherRequest(first); // the next attempt now waits for its delay

        result.cancel(true);
        ticker.runDue();

        assertThat(trace.captures).hasValue(1);
        assertThat(trace.restores).as("the snapshot is dropped").hasValue(0);
        assertThat(attempts).hasValue(1);
    }

    @Test
    void theRegistrysPropagatorsReachPipelinesAndASynchronousCallCapturesNothing() throws Exception {
        ResilienceRegistry registry = ResilienceRegistry.builder().contextPropagator(trace).build();
        Pipeline<String> pipeline = Pipeline.builder(registry, "p", String.class)
                .retry(r -> r.maxAttempts(2).delay(Duration.ofMillis(1))).build();
        assertThat(pipeline.execute(() -> "sync")).isEqualTo("sync");
        assertThat(trace.captures).as("nothing runs on another thread for a synchronous call").hasValue(0);

        CompletableFuture<String> first = new CompletableFuture<>();
        AtomicInteger attempts = new AtomicInteger();
        TRACE.set("request-1");
        CompletableFuture<String> result = pipeline.executeAsync(() -> attempts.incrementAndGet() == 1 ? first : seen());
        TRACE.remove();
        failFromAnotherRequest(first);

        assertThat(result.get(5, TimeUnit.SECONDS)).isEqualTo("request-1");
    }

    @Test
    void aCaptureThatThrowsFailsTheCallBeforeItStarts() {
        IllegalStateException failure = new IllegalStateException("capture");
        RetryPolicy retry = new RetryPolicy("r", RetryConfig.builder().build(),
                PolicyEnvironment.DEFAULT.withPropagators(List.of(() -> {
                    throw failure;
                })));
        AtomicInteger attempts = new AtomicInteger();

        assertThatThrownBy(() -> retry.executeAsync(() -> {
            attempts.incrementAndGet();
            return seen();
        })).isSameAs(failure);
        assertThat(attempts).hasValue(0);
    }

    @Test
    void aCaptureThatThrowsStartsNoAttemptOfAHedgeOrATimeoutEither() {
        IllegalStateException failure = new IllegalStateException("capture");
        PolicyEnvironment environment = PolicyEnvironment.DEFAULT.withPropagators(List.of(() -> {
            throw failure;
        }));
        HedgePolicy hedge = new HedgePolicy("h", HedgeConfig.builder().build(), environment);
        TimeoutPolicy timeout = new TimeoutPolicy("t", TimeoutConfig.builder().build(), environment);
        AtomicInteger attempts = new AtomicInteger();
        AsyncCall<String> call = () -> {
            attempts.incrementAndGet();
            return new CompletableFuture<>();
        };

        assertThatThrownBy(() -> hedge.executeAsync(call)).isSameAs(failure);
        assertThatThrownBy(() -> timeout.executeAsync(call)).isSameAs(failure);
        assertThat(attempts).as("no attempt runs on, unwatched, after the caller got the failure").hasValue(0);
    }

    @Test
    void aHedgeRunsWithTheCallersContextNotWithWhatTheFirstAttemptLeftOnItsThread() throws Exception {
        HedgePolicy hedge = new HedgePolicy("h", HedgeConfig.builder().maxAttempts(2).delay(Duration.ofMillis(1))
                .build(), PolicyEnvironment.DEFAULT.withPropagators(List.of(new Trace())));
        AtomicInteger attempts = new AtomicInteger();
        TRACE.set("request-1");

        CompletableFuture<String> result = hedge.executeAsync(() -> {
            if (attempts.incrementAndGet() == 1) {
                TRACE.set("left by attempt 1");
                return new CompletableFuture<>();
            }
            return seen();
        });
        TRACE.remove();

        assertThat(result.get(5, TimeUnit.SECONDS)).isEqualTo("request-1");
    }

    @Test
    void theStagesOfATimedOutCallSeeTheCallersContextNotWhatTheMethodLeftOnItsThread() throws Exception {
        TimeoutPolicy timeout = new TimeoutPolicy("t", TimeoutConfig.builder().timeout(BEFORE_THE_TIMEOUT).build(),
                PolicyEnvironment.DEFAULT.withPropagators(List.of(new Trace())));
        TRACE.set("request-1");

        CompletableFuture<String> result = timeout.executeAsync(() -> {
            TRACE.set("left by the method");
            return new CompletableFuture<String>();
        }).handle((value, timedOut) -> TRACE.get());
        TRACE.remove();

        assertThat(result.get(5, TimeUnit.SECONDS)).isEqualTo("request-1");
    }

    @Test
    void aTimeoutInsideADeadlineAlsoCapturesBeforeTheMethodRuns() throws Exception {
        TimeoutPolicy timeout = new TimeoutPolicy("t", TimeoutConfig.builder().timeout(Duration.ofSeconds(30)).build(),
                PolicyEnvironment.DEFAULT.withPropagators(List.of(new Trace())));
        TRACE.set("request-1");

        CompletableFuture<String> result = Deadline.after(BEFORE_THE_TIMEOUT).call(() -> timeout.executeAsync(() -> {
            TRACE.set("left by the method");
            return new CompletableFuture<String>();
        }).handle((value, timedOut) -> TRACE.get()));
        TRACE.remove();

        assertThat(result.get(5, TimeUnit.SECONDS)).isEqualTo("request-1");
    }

    @Test
    void aRestoreThatThrowsEndsTheCallWithItAndStartsNoAttemptWithoutTheContext() throws Exception {
        IllegalStateException failure = new IllegalStateException("restore");
        RetryPolicy retry = new RetryPolicy("r", RetryConfig.builder().maxAttempts(3).delay(Duration.ofMillis(1))
                .build(), PolicyEnvironment.DEFAULT.withPropagators(List.of(() -> () -> {
                    throw failure;
                })));
        CompletableFuture<String> first = new CompletableFuture<>();
        AtomicInteger attempts = new AtomicInteger();
        CompletableFuture<String> result = retry.executeAsync(() -> attempts.incrementAndGet() == 1 ? first : seen());

        failFromAnotherRequest(first);

        assertThatThrownBy(() -> result.get(5, TimeUnit.SECONDS)).isInstanceOf(ExecutionException.class)
                .cause().isSameAs(failure);
        assertThat(attempts).as("the second attempt never started").hasValue(1);
    }

    @Test
    void aRestoreThatThrowsStillLetsATimeoutEndTheCallAndGoesToTheUncaughtHandler() throws Exception {
        catchUncaught();
        IllegalStateException failure = new IllegalStateException("restore");
        TimeoutPolicy timeout = new TimeoutPolicy("t", TimeoutConfig.builder().timeout(Duration.ofMillis(10)).build(),
                PolicyEnvironment.DEFAULT.withPropagators(List.of(() -> () -> {
                    throw failure;
                })));

        CompletableFuture<String> result = timeout.executeAsync(CompletableFuture::new);

        assertThatThrownBy(() -> result.get(5, TimeUnit.SECONDS)).cause().isInstanceOf(CallTimeoutException.class);
        assertThat(uncaught.poll(5, TimeUnit.SECONDS)).isSameAs(failure);
    }

    @Test
    void aCloseThatThrowsGoesToTheUncaughtHandlerAfterTheWorkIsDone() throws Exception {
        catchUncaught();
        IllegalStateException failure = new IllegalStateException("close");
        RetryPolicy retry = new RetryPolicy("r", RetryConfig.builder().maxAttempts(2).delay(Duration.ofMillis(1))
                .build(), PolicyEnvironment.DEFAULT.withPropagators(List.of(() -> () -> () -> {
                    throw failure;
                })));
        CompletableFuture<String> first = new CompletableFuture<>();
        AtomicInteger attempts = new AtomicInteger();
        CompletableFuture<String> result = retry.executeAsync(() -> attempts.incrementAndGet() == 1 ? first : seen());

        failFromAnotherRequest(first);

        assertThat(result.get(5, TimeUnit.SECONDS)).isEqualTo("null");
        assertThat(uncaught.poll(5, TimeUnit.SECONDS)).isSameAs(failure);
    }

    @Test
    void aRestoreThatReturnsNoScopeRunsTheWorkAndReportsNothing() {
        Thread thread = Thread.currentThread();
        Thread.UncaughtExceptionHandler own = thread.getUncaughtExceptionHandler();
        thread.setUncaughtExceptionHandler((t, failure) -> uncaught.add(failure));
        try {
            Object context = CallContext.capture(() -> () -> null);
            AtomicInteger ran = new AtomicInteger();

            ((CallContext) context).run(ran::incrementAndGet);

            assertThat(ran).hasValue(1);
            assertThat(uncaught).as("nothing to close").isEmpty();
        } finally {
            thread.setUncaughtExceptionHandler(own);
        }
    }

    @Test
    void severalPropagatorsRestoreInOrderAndCloseInReverseAndAFailedRestoreClosesWhatItOpened() {
        List<String> steps = new ArrayList<>();
        ContextPropagator a = () -> () -> {
            steps.add("restore a");
            return () -> steps.add("close a");
        };
        ContextPropagator b = () -> () -> {
            steps.add("restore b");
            return () -> steps.add("close b");
        };
        IllegalStateException failure = new IllegalStateException("restore c");
        ContextPropagator c = () -> () -> {
            throw failure;
        };

        Object context = CallContext.capture(CallContext.compose(List.of(a, b)));
        ((CallContext) context).run(() -> steps.add("work"));
        assertThat(steps).containsExactly("restore a", "restore b", "work", "close b", "close a");

        steps.clear();
        Object failing = CallContext.capture(CallContext.compose(List.of(a, b, c)));
        AtomicInteger ended = new AtomicInteger();
        ((CallContext) failing).run(new BoundTask(ended));
        assertThat(steps).containsExactly("restore a", "restore b", "close b", "close a");
        assertThat(ended).as("the work ended its call instead of running").hasValue(1);
    }

    /** Work that ends its call when the context cannot be restored; it must not run then. */
    private record BoundTask(AtomicInteger ended) implements Runnable, CallContext.Bound {
        @Override
        public void run() {
            throw new AssertionError("ran without its context");
        }

        @Override
        public void contextFailed(Throwable failure) {
            ended.incrementAndGet();
        }
    }
}
