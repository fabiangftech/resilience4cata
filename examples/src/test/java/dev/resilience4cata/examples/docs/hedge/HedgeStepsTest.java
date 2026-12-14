package dev.resilience4cata.examples.docs.hedge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.resilience4cata.CallTimeoutException;
import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.Resilient;
import dev.resilience4cata.testkit.ManualClock;
import dev.resilience4cata.testkit.ResilienceTesting;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;

/** The "From simple to complete" section of {@code docs/en/policies/hedge.md}. */
class HedgeStepsTest {

    private final ManualClock clock = new ManualClock();
    private final ResilienceRegistry registry = ResilienceTesting.registry(clock).build();
    private final List<CompletableFuture<String>> attempts = new CopyOnWriteArrayList<>();

    private CompletableFuture<String> pending() {
        CompletableFuture<String> attempt = new CompletableFuture<>();
        attempts.add(attempt);
        return attempt;
    }

    @Test
    void step1TheSecondAttemptStartsAfterOneSecond() {
        ProfileApi profiles = Resilient.of(ProfileApi.class, id -> pending(), registry);

        CompletableFuture<String> profile = profiles.profile("u-1");
        clock.advance(Duration.ofMillis(999));
        assertThat(attempts).hasSize(1);
        clock.advance(Duration.ofMillis(1));
        assertThat(attempts).hasSize(2);

        attempts.get(1).complete("Ada");
        assertThat(profile).isCompletedWithValue("Ada");
        assertThat(attempts.get(0)).isCancelled();
        clock.advance(Duration.ofSeconds(5));
        assertThat(attempts).hasSize(2);   // two attempts at most
    }

    @Test
    void step1AFailureStartsTheSecondAttemptAtOnce() {
        ProfileApi profiles = Resilient.of(ProfileApi.class, id -> pending(), registry);

        CompletableFuture<String> profile = profiles.profile("u-1");
        attempts.getFirst().completeExceptionally(new IllegalStateException("replica down"));
        clock.advance(Duration.ZERO);
        assertThat(attempts).hasSize(2);   // no wait for the delay
        attempts.get(1).complete("Ada");
        assertThat(profile).isCompletedWithValue("Ada");
    }

    @Test
    void step2ThreeAttempts40msApart() {
        SearchApi search = Resilient.of(SearchApi.class, q -> pending(), registry);

        CompletableFuture<String> result = search.search("boots");
        clock.advance(Duration.ofMillis(40));
        assertThat(attempts).hasSize(2);
        clock.advance(Duration.ofMillis(40));
        assertThat(attempts).hasSize(3);
        clock.advance(Duration.ofMillis(200));
        assertThat(attempts).hasSize(3);

        attempts.get(2).complete("12 results");
        assertThat(result).isCompletedWithValue("12 results");
        assertThat(attempts.get(0)).isCancelled();
        assertThat(attempts.get(1)).isCancelled();
    }

    @Test
    void step2ABadQueryEndsTheCallAtOnce() {
        SearchApi search = Resilient.of(SearchApi.class, q -> pending(), registry);

        CompletableFuture<String> result = search.search("((");
        clock.advance(Duration.ofMillis(40));
        IllegalArgumentException bad = new IllegalArgumentException("unbalanced parentheses");
        attempts.get(1).completeExceptionally(bad);

        assertThatThrownBy(result::join).isInstanceOf(CompletionException.class).hasCause(bad);
        assertThat(attempts.get(0)).isCancelled();
        clock.advance(Duration.ofSeconds(1));
        assertThat(attempts).hasSize(2);   // no further attempt
    }

    @Test
    void step3TheLosersFreeTheirSlots() {
        ReplicaApi replicas = Resilient.of(ReplicaApi.class, key -> pending(), registry);

        CompletableFuture<String> value = replicas.read("k-1");
        clock.advance(Duration.ofMillis(100));
        assertThat(attempts).hasSize(3);
        assertThat(registry.bulkhead("replicas").snapshot().concurrentCalls()).isEqualTo(3);

        attempts.get(2).complete("v1");
        assertThat(value).isCompletedWithValue("v1");
        assertThat(registry.bulkhead("replicas").snapshot().concurrentCalls()).isZero();
    }

    @Test
    void step3EachAttemptHasItsOwnTimeout() {
        ReplicaApi replicas = Resilient.of(ReplicaApi.class, key -> pending(), registry);

        CompletableFuture<String> value = replicas.read("k-1");
        clock.advance(Duration.ofMillis(399));
        assertThat(value).isNotDone();          // the third attempt started at 100 ms
        clock.advance(Duration.ofMillis(1));
        assertThatThrownBy(value::join).isInstanceOf(CompletionException.class)
                .hasCauseInstanceOf(CallTimeoutException.class);
        assertThat(registry.bulkhead("replicas").snapshot().concurrentCalls()).isZero();
    }
}
