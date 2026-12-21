package dev.resilience4cata.reactor.generated;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.reactivestreams.Subscription;
import reactor.core.publisher.BaseSubscriber;
import reactor.core.publisher.Hooks;

/**
 * {@link AttemptSubscriber} (through {@link FluxCall.Attempt}) signal by signal: its subscription arriving
 * twice or after a cancel, errors after its end, and the two ways the policies cancel it.
 */
class AttemptSubscriberTest {

    /** A subscription that records what is asked of it. */
    private static final class Recording implements Subscription {
        int cancels;

        @Override
        public void request(long n) {
            // demand is FluxCallTest's subject
        }

        @Override
        public void cancel() {
            cancels++;
        }
    }

    private final FluxCall<String> call = new FluxCall<>(new BaseSubscriber<String>() { });
    private final FluxCall.Attempt<String> attempt = new FluxCall.Attempt<>(call, 0);
    private final Recording subscription = new Recording();
    private final List<Throwable> dropped = new CopyOnWriteArrayList<>();

    @AfterEach
    void resetHooks() {
        Hooks.resetOnErrorDropped();
    }

    @Test
    void aSecondSubscriptionIsCancelled() {
        Recording second = new Recording();

        attempt.onSubscribe(subscription);
        attempt.onSubscribe(second);

        assertThat(subscription.cancels).isZero();
        assertThat(second.cancels).isOne();
        assertThat(attempt.upstreamCancelledForTest()).isFalse();
    }

    @Test
    void aSubscriptionAfterTheCancelIsCancelledWhenItArrives() {
        assertThat(attempt.cancel(true)).isTrue();

        attempt.onSubscribe(subscription);

        assertThat(subscription.cancels).isOne();
        assertThat(attempt.upstreamCancelledForTest()).isTrue();
    }

    @Test
    void cancellingCancelsTheSubscriptionOnceAndADoneAttemptNotAtAll() {
        attempt.onSubscribe(subscription);

        assertThat(attempt.cancel(true)).isTrue();
        assertThat(attempt.cancel(true)).isTrue();
        assertThat(subscription.cancels).isOne();

        FluxCall.Attempt<String> done = new FluxCall.Attempt<>(call, 1);
        Recording kept = new Recording();
        done.onSubscribe(kept);
        done.onComplete();
        assertThat(done.cancel(true)).isFalse();
        assertThat(kept.cancels).isZero();
        assertThat(done.upstreamCancelledForTest()).isFalse();
    }

    @Test
    void aCancellationFromThePoliciesCancelsTheSubscription() {
        attempt.onSubscribe(subscription);

        assertThat(attempt.completeExceptionally(new CancellationException())).isTrue();

        assertThat(subscription.cancels).isOne();
        assertThat(attempt.upstreamCancelledForTest()).isTrue();
        assertThat(attempt.completeExceptionally(new CancellationException())).as("done already").isFalse();
        assertThat(subscription.cancels).isOne();
    }

    @Test
    void anyOtherFailureFromThePoliciesLeavesTheSubscriptionAlone() {
        attempt.onSubscribe(subscription);

        assertThat(attempt.completeExceptionally(new IOException("other"))).isTrue();

        assertThat(subscription.cancels).isZero();
        assertThat(attempt.upstreamCancelledForTest()).isFalse();
    }

    @Test
    void anErrorAfterTheEndGoesToTheErrorDroppedHook() {
        Hooks.onErrorDropped(dropped::add);
        attempt.onSubscribe(subscription);
        attempt.onComplete();
        IOException late = new IOException("late");

        attempt.onError(late);

        assertThat(dropped).containsExactly(late);
    }

    @Test
    void anErrorAfterTheCancelIsIgnored() {
        Hooks.onErrorDropped(dropped::add);
        attempt.onSubscribe(subscription);
        attempt.cancel(true);

        attempt.onError(new IOException("after the cancel"));

        assertThat(dropped).isEmpty();
    }

    @Test
    void anErrorBeforeTheEndFailsTheAttempt() {
        Hooks.onErrorDropped(dropped::add);
        IOException failure = new IOException("broken");

        attempt.onError(failure);

        assertThat(attempt.exceptionNow()).isSameAs(failure);
        assertThat(dropped).isEmpty();
    }
}
