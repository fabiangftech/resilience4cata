package dev.resilience4cata.reactor.generated;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.invoke.VarHandle;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.reactivestreams.Subscription;
import reactor.core.CoreSubscriber;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Operators;
import reactor.util.context.Context;

/**
 * {@link FluxCall} driven signal by signal, without policies: the boundary of an attempt, the serializer of
 * elements against the end, the end itself, and the demand's drain loop.
 *
 * <p>The drain loop only runs when one thread finds the drain taken by another, and nothing inside the taken
 * region calls out, so no single-threaded test reaches it through the public methods. Its interleavings are
 * played here by hand: the test takes the drain itself ({@code wip}), lets the call queue what arrives meanwhile,
 * then runs the loop as the owner would when it lets go ({@link #finishDrain}). Both reach private members
 * through a private lookup, as the published class has no seam for them; {@code FluxCallStress} (jcstress) runs
 * the same races on real threads.
 */
class FluxCallTest {

    private static final VarHandle WIP;
    private static final VarHandle TERMINAL;
    private static final MethodHandle DRAIN_LOOP;

    static {
        try {
            MethodHandles.Lookup lookup = MethodHandles.privateLookupIn(FluxCall.class, MethodHandles.lookup());
            WIP = lookup.findVarHandle(FluxCall.class, "wip", int.class);
            TERMINAL = lookup.findVarHandle(FluxCall.class, "terminal", Object.class);
            DRAIN_LOOP = lookup.findVirtual(FluxCall.class, "drainLoop", MethodType.methodType(void.class));
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /** The call's subscriber: records its signals, and what is discarded through its context. */
    private static final class Recorder implements CoreSubscriber<String> {
        final List<String> signals = new CopyOnWriteArrayList<>();
        final List<Object> discarded = new CopyOnWriteArrayList<>();
        final Context context = Operators.enableOnDiscard(Context.empty(), discarded::add);
        @Nullable Runnable onNextAction;

        @Override
        public Context currentContext() {
            return context;
        }

        @Override
        public void onSubscribe(Subscription subscription) {
            signals.add("subscribe");
        }

        @Override
        public void onNext(String element) {
            signals.add("next " + element);
            Runnable action = onNextAction;
            if (action != null) {
                onNextAction = null;
                action.run();
            }
            signals.add("returned " + element);
        }

        @Override
        public void onError(Throwable failure) {
            signals.add("error " + failure.getClass().getSimpleName());
        }

        @Override
        public void onComplete() {
            signals.add("complete");
        }
    }

    /** An attempt's subscription: records what is asked of it. */
    private static final class Upstream implements Subscription {
        final List<Long> requests = new CopyOnWriteArrayList<>();
        int cancels;

        @Override
        public void request(long n) {
            requests.add(n);
        }

        @Override
        public void cancel() {
            cancels++;
        }
    }

    private final Recorder subscriber = new Recorder();
    private final FluxCall<String> call = new FluxCall<>(subscriber);

    private FluxCall.Attempt<String> subscribed(int number, Upstream upstream) {
        FluxCall.Attempt<String> attempt = new FluxCall.Attempt<>(call, number);
        attempt.onSubscribe(upstream);
        return attempt;
    }

    /** Takes the drain, as another thread inside {@code request} or {@code arbitrate} would. */
    private void takeDrain() {
        WIP.setVolatile(call, 1);
    }

    /** Lets the drain go, as its owner does: applies what was queued meanwhile. */
    private void finishDrain() throws Throwable {
        DRAIN_LOOP.invoke(call);
    }

    // ---- the boundary of an attempt

    @Test
    void aLayerThatReturnsNoStageIsAFailedAttempt() {
        CompletionStage<Void> stage = call.attempt(attempt -> null);

        assertThat(stage.toCompletableFuture()).isCompletedExceptionally();
        assertThat(stage.toCompletableFuture().exceptionNow())
                .isInstanceOf(NullPointerException.class).hasMessage("a layer returned no stage");
        assertThat(call.commit(0)).as("the attempt is closed").isFalse();
        assertThat(call.commit(1)).as("the next one may commit").isTrue();
    }

    @Test
    void aLayerThatThrowsIsAFailedAttempt() {
        IOException failure = new IOException("layer");

        CompletionStage<Void> stage = call.attempt(attempt -> {
            throw failure;
        });

        assertThat(stage.toCompletableFuture().exceptionNow()).isSameAs(failure);
        assertThat(call.commit(0)).isFalse();
    }

    @Test
    void aSingleAttemptWhoseLayerReturnsNoStageOrThrowsFails() {
        assertThat(call.single(attempt -> null).toCompletableFuture().exceptionNow())
                .isInstanceOf(NullPointerException.class).hasMessage("a layer returned no stage");
        IOException failure = new IOException("layer");
        assertThat(call.single(attempt -> {
            throw failure;
        }).toCompletableFuture().exceptionNow()).isSameAs(failure);
    }

    @Test
    void anAttemptThatEndedWhileSubscribingIsReturnedAsItIs() {
        call.request(1);
        CompletableFuture<Void> done = CompletableFuture.completedFuture(null);

        assertThat(call.attempt(attempt -> attempt.subscribe(Flux.just("a"))))
                .as("the shared stage of an attempt that ended while subscribing").isNotInstanceOf(FluxCall.Attempt.class)
                .satisfies(stage -> assertThat(stage.toCompletableFuture()).isCompletedWithValue(null))
                .isSameAs(new FluxCall.Attempt<>(call, 0).subscribe(Flux.empty()));
        assertThat(call.attempt(attempt -> done)).as("a plain completed future").isSameAs(done);
        assertThat(subscriber.signals).containsExactly("next a", "returned a");
    }

    @Test
    void anAttemptStillRunningGetsABoundary() {
        CompletableFuture<Void> running = new CompletableFuture<>();

        CompletionStage<Void> boundary = call.attempt(attempt -> running);

        assertThat(boundary).isNotSameAs(running);
        running.completeExceptionally(new IOException("before the commit"));
        assertThat(boundary.toCompletableFuture().exceptionNow()).isInstanceOf(IOException.class);
    }

    @Test
    void cancellingARunningBoundaryCancelsItsAttemptAndADoneOneNothing() {
        CompletableFuture<Void> running = new CompletableFuture<>();
        CompletionStage<Void> boundary = call.attempt(attempt -> running);

        assertThat(boundary.toCompletableFuture().cancel(true)).isTrue();
        assertThat(running).isCancelled();

        CompletableFuture<Void> finished = new CompletableFuture<>();
        CompletionStage<Void> done = call.attempt(attempt -> finished);
        finished.complete(null);
        assertThat(done.toCompletableFuture().cancel(true)).isFalse();
    }

    @Test
    void aCancellationCompletingABoundaryCancelsItsAttempt() {
        CompletableFuture<Void> running = new CompletableFuture<>();
        CompletableFuture<Void> boundary = call.attempt(attempt -> running).toCompletableFuture();

        assertThat(boundary.completeExceptionally(new CancellationException())).isTrue();

        assertThat(running).isCancelled();
        assertThat(boundary.completeExceptionally(new CancellationException())).as("done already").isFalse();
    }

    @Test
    void anyOtherFailureCompletingABoundaryLeavesItsAttemptRunning() {
        CompletableFuture<Void> running = new CompletableFuture<>();
        CompletableFuture<Void> boundary = call.attempt(attempt -> running).toCompletableFuture();

        assertThat(boundary.completeExceptionally(new IOException("other"))).isTrue();

        assertThat(running).isNotDone();
    }

    @Test
    void aNullFluxIsAFailedAttemptWithoutSubscribing() {
        assertThat(new FluxCall.Attempt<>(call, 0).subscribe(null).toCompletableFuture().exceptionNow())
                .isInstanceOf(NullPointerException.class)
                .hasMessage("A method that returns a Flux returned null instead of a Flux");
    }

    // ---- elements against the end

    @Test
    void anElementAfterTheEndIsDiscarded() {
        call.terminate(FluxCall.COMPLETE);

        call.emit("late");

        assertThat(subscriber.signals).containsExactly("complete");
        assertThat(subscriber.discarded).containsExactly("late");
    }

    @Test
    void theEndIsDeliveredOnce() {
        call.terminate(FluxCall.COMPLETE);
        call.terminate(new IOException("second"));
        call.fail(new IOException("third"));

        assertThat(subscriber.signals).containsExactly("complete");
    }

    @Test
    void noEndReachesASubscriberThatCancelled() {
        call.cancel();

        call.terminate(new IOException("after the cancel"));

        assertThat(subscriber.signals).isEmpty();
    }

    @Test
    void anElementEmittedFromInsideOnNextKeepsTheEndUntilTheOuterOnNextReturns() {
        // onNext("a") emits "b" (nested), whose onNext ends the call: the end waits for the outer onNext, not the inner.
        subscriber.onNextAction = () -> {
            subscriber.onNextAction = () -> call.terminate(FluxCall.COMPLETE);
            call.emit("b");
        };

        call.emit("a");

        assertThat(subscriber.signals).containsExactly("next a", "next b", "returned b", "returned a", "complete");
    }

    @Test
    void anEndOnAnotherThreadWaitsForTheElementBeingDelivered() throws Exception {
        // The element's thread stays inside onNext until the end has been claimed on the other thread (terminal set),
        // then gives it a little longer: a serializer that did not wait would deliver the end inside onNext now. The
        // wait only gives such a broken serializer its chance; the outcome of this test never depends on it.
        CountDownLatch claimed = new CountDownLatch(1);
        Thread[] ender = new Thread[1];
        subscriber.onNextAction = () -> {
            ender[0] = Thread.ofPlatform().start(() -> call.terminate(FluxCall.COMPLETE));
            while (TERMINAL.getVolatile(call) == null) {
                Thread.onSpinWait();
            }
            claimed.countDown();
            try {
                ender[0].join(Duration.ofMillis(200));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        };
        Thread emitter = Thread.ofPlatform().start(() -> call.emit("a"));

        assertThat(claimed.await(10, TimeUnit.SECONDS)).isTrue();
        emitter.join();
        ender[0].join();

        assertThat(subscriber.signals).containsExactly("next a", "returned a", "complete");
    }

    // ---- the call's future

    @Test
    void aCancelledFutureEndsTheCallWithACancellation() {
        CompletableFuture<Void> cancelled = new CompletableFuture<>();
        cancelled.cancel(true);

        call.start(cancelled);

        assertThat(subscriber.signals).containsExactly("error CancellationException");
    }

    @Test
    void aFailedFutureEndsTheCallWithItsUnwrappedFailure() {
        call.start(CompletableFuture.failedFuture(new CompletionException(new IOException("inside"))));

        assertThat(subscriber.signals).containsExactly("error IOException");
    }

    @Test
    void onlyACompletionExceptionWithACauseIsUnwrapped() {
        IOException cause = new IOException("inside");
        CompletionException bare = new CompletionException("no cause", null);
        CancellationException other = new CancellationException();

        assertThat(FluxCall.unwrap(new CompletionException(cause))).isSameAs(cause);
        assertThat(FluxCall.unwrap(bare)).isSameAs(bare);
        assertThat(FluxCall.unwrap(other)).isSameAs(other);
    }

    @Test
    void aFailureAfterTheCommitReachesTheSubscriberWhenTheCallEnds() {
        CompletableFuture<Void> running = new CompletableFuture<>();
        CompletableFuture<Void> started = new CompletableFuture<>();
        call.start(started);
        CompletionStage<Void> boundary = call.attempt(attempt -> running);
        assertThat(call.commit(0)).isTrue();

        running.completeExceptionally(new CompletionException(new IOException("after the commit")));

        assertThat(boundary.toCompletableFuture()).as("the retry sees a success").isCompletedWithValue(null);
        started.complete(null);
        assertThat(subscriber.signals).containsExactly("error IOException");
    }

    // ---- demand

    @Test
    void aNonPositiveRequestIsNotForwarded() {
        Upstream upstream = new Upstream();
        subscribed(0, upstream);

        call.request(0);
        call.request(-1);
        call.request(2);

        assertThat(upstream.requests).containsExactly(2L);
    }

    @Test
    void anAttemptNoNewerThanTheCurrentOneGetsNothing() {
        Upstream first = new Upstream();
        Upstream same = new Upstream();
        call.request(3);

        subscribed(0, first);
        subscribed(0, same);

        assertThat(first.requests).containsExactly(3L);
        assertThat(same.requests).isEmpty();
    }

    @Test
    void anAttemptThatSubscribesAfterTheCancelGetsNothing() {
        call.request(3);
        call.cancel();
        Upstream upstream = new Upstream();

        subscribed(0, upstream);
        call.request(1);

        assertThat(upstream.requests).isEmpty();
    }

    // ---- the drain loop, played by hand

    @Test
    void aRequestWhileTheDrainIsTakenIsForwardedByItsOwner() throws Throwable {
        Upstream upstream = new Upstream();
        subscribed(0, upstream);
        takeDrain();

        call.request(2);
        call.request(3);
        assertThat(upstream.requests).as("queued for the owner").isEmpty();

        finishDrain();
        assertThat(upstream.requests).containsExactly(5L);

        call.request(1);
        assertThat(upstream.requests).as("the drain is free again").containsExactly(5L, 1L);
    }

    @Test
    void anOwnerWithNothingQueuedLeavesTheDrainFree() throws Throwable {
        Upstream upstream = new Upstream();
        subscribed(0, upstream);
        takeDrain();

        finishDrain();
        call.request(1);

        assertThat(upstream.requests).containsExactly(1L);
    }

    @Test
    void aRequestQueuedBeforeAnyAttemptGoesToTheFirstAttempt() throws Throwable {
        takeDrain();
        call.request(4);

        finishDrain();
        Upstream upstream = new Upstream();
        subscribed(0, upstream);

        assertThat(upstream.requests).containsExactly(4L);
    }

    @Test
    void aNewerAttemptQueuedWhileTheDrainIsTakenGetsEverythingRequested() throws Throwable {
        Upstream old = new Upstream();
        subscribed(0, old);
        call.request(2);
        takeDrain();

        Upstream newer = new Upstream();
        subscribed(2, newer);
        Upstream late = new Upstream();
        subscribed(1, late); // older than the one waiting: dropped
        call.request(3);
        finishDrain();

        assertThat(old.requests).containsExactly(2L);
        assertThat(newer.requests).containsExactly(5L);
        assertThat(late.requests).isEmpty();

        call.request(1);
        assertThat(newer.requests).containsExactly(5L, 1L);
    }

    @Test
    void anOlderAttemptQueuedWhileTheDrainIsTakenGetsNothing() throws Throwable {
        Upstream current = new Upstream();
        subscribed(3, current);
        call.request(2);
        takeDrain();

        Upstream older = new Upstream();
        subscribed(1, older);
        finishDrain();

        assertThat(older.requests).isEmpty();
        call.request(1);
        assertThat(current.requests).containsExactly(2L, 1L);
    }

    @Test
    void aNewerAttemptQueuedAfterAnOlderOneReplacesIt() throws Throwable {
        call.request(2);
        takeDrain();

        Upstream older = new Upstream();
        subscribed(1, older);
        Upstream newer = new Upstream();
        subscribed(2, newer);
        finishDrain();

        assertThat(older.requests).isEmpty();
        assertThat(newer.requests).containsExactly(2L);
    }

    @Test
    void anAttemptAsOldAsTheCurrentOneQueuedWhileTheDrainIsTakenGetsNothing() throws Throwable {
        Upstream current = new Upstream();
        subscribed(3, current);
        call.request(2);
        takeDrain();

        Upstream same = new Upstream();
        subscribed(3, same);
        finishDrain();

        assertThat(same.requests).isEmpty();
        assertThat(current.requests).containsExactly(2L);
    }

    @Test
    void ofTwoAttemptsWithTheSameNumberQueuedTheFirstStays() throws Throwable {
        call.request(2);
        takeDrain();

        Upstream first = new Upstream();
        subscribed(2, first);
        Upstream second = new Upstream();
        subscribed(2, second);
        finishDrain();

        assertThat(first.requests).containsExactly(2L);
        assertThat(second.requests).isEmpty();
    }
}
