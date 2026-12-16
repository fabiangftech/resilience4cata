package dev.resilience4cata.examples;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.resilience4cata.CallTimeoutException;
import dev.resilience4cata.Deadline;
import dev.resilience4cata.DeadlineExceededException;
import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.Resilient;
import dev.resilience4cata.event.ResilienceEvent;
import dev.resilience4cata.event.RetryEvent;
import dev.resilience4cata.testkit.ManualClock;
import dev.resilience4cata.testkit.ResilienceTesting;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * {@code @Timeout(total = ...)} through generated code, on a {@link ManualClock}: the deadline it opens cuts the
 * attempts and the waits, a nested call gets what is left, and a call whose caller's deadline has passed is rejected
 * at entry, where the fallback sees it.
 */
class TimeoutTotalEndToEndTest {

    private final ManualClock clock = new ManualClock();
    private final List<ResilienceEvent> events = new CopyOnWriteArrayList<>();
    private final ResilienceRegistry registry = ResilienceTesting.registry(clock)
            .listen(ResilienceEvent.class, events::add).build();
    private final AtomicInteger calls = new AtomicInteger();
    private final List<Duration> attemptStarts = new CopyOnWriteArrayList<>();
    private final List<Duration> deadlinesLeft = new CopyOnWriteArrayList<>();
    private final AtomicReference<Throwable> fallbackSaw = new AtomicReference<>();
    private final List<Deadline> fallbackDeadline = new ArrayList<>();
    private final AtomicReference<TimeoutTotalClient> self = new AtomicReference<>();

    private final TimeoutTotalClient client = Resilient.of(TimeoutTotalClient.class, new TimeoutTotalClient() {
        @Override
        public String quote(String sku) {
            attempt();
            return hang();
        }

        @Override
        public CompletableFuture<String> quoteAsync(String sku) {
            attempt();
            return new CompletableFuture<>(); // never completes: only the timeout ends the attempt
        }

        @Override
        public String withFallback(String sku) {
            attempt();
            return hang();
        }

        @Override
        public CompletableFuture<String> withFallbackAsync(String sku) {
            attempt();
            return new CompletableFuture<>();
        }

        @Override
        public String totalOnly(String sku) {
            attempt();
            return hang();
        }

        @Override
        public String outer(String sku) {
            sleep(Duration.ofMillis(800));
            return self.get().totalOnly(sku);
        }

        @Override
        public String cached(String sku, Throwable failure) {
            fallbackSaw.set(failure);
            fallbackDeadline.add(Deadline.current());
            return "cached " + sku;
        }

        @Override
        public String cachedAsync(String sku, Throwable failure) {
            return cached(sku, failure);
        }
    }, registry);

    {
        self.set(client);
    }

    @AfterEach
    void clearInterrupt() {
        Thread.interrupted();
    }

    private void attempt() {
        calls.incrementAndGet();
        attemptStarts.add(clock.elapsed());
        Deadline current = Deadline.current();
        deadlinesLeft.add(current == null ? Duration.ofDays(1) : current.remaining());
    }

    /** Hangs until the timeout interrupts the call, one millisecond of the manual clock at a time. */
    private String hang() {
        try {
            while (true) {
                clock.sleep(Duration.ofMillis(1));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted", e);
        }
    }

    private void sleep(Duration duration) {
        try {
            clock.sleep(duration);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted", e);
        }
    }

    private List<RetryEvent.Reason> gaveUp(String id) {
        return events.stream().filter(RetryEvent.GaveUp.class::isInstance).map(RetryEvent.GaveUp.class::cast)
                .filter(event -> event.id().equals(id)).map(RetryEvent.GaveUp::reason).toList();
    }

    /** 0: attempt 1, 200 ms. 200: wait 150. 350: attempt 2 gets the 150 ms left. 500: no time for attempt 3. */
    @Test
    void theTotalCutsTheAttemptThatWouldRunPastItAndNoFurtherAttemptStarts() {
        assertThatThrownBy(() -> client.quote("sku")).isInstanceOfSatisfying(CallTimeoutException.class, timeout -> {
            assertThat(timeout.cutByDeadline()).isTrue();
            assertThat(timeout.timeout()).isEqualTo(Duration.ofMillis(150));
        });

        assertThat(clock.elapsed()).isEqualTo(Duration.ofMillis(500));
        assertThat(attemptStarts).containsExactly(Duration.ZERO, Duration.ofMillis(350));
        assertThat(deadlinesLeft).containsExactly(Duration.ofMillis(500), Duration.ofMillis(150));
        assertThat(gaveUp("total-quote")).containsExactly(RetryEvent.Reason.DEADLINE);
        assertThat(Deadline.current()).as("closed after the call").isNull();
    }

    @Test
    void anAsynchronousCallKeepsItsTotalAcrossAttempts() {
        CompletableFuture<String> result = client.quoteAsync("sku");
        assertThat(Deadline.current()).isNull();

        clock.advanceUntilIdle();

        assertThatThrownBy(result::join).cause().isInstanceOfSatisfying(CallTimeoutException.class,
                timeout -> assertThat(timeout.cutByDeadline()).isTrue());
        assertThat(clock.elapsed()).isEqualTo(Duration.ofMillis(500));
        assertThat(attemptStarts).containsExactly(Duration.ZERO, Duration.ofMillis(350));
        assertThat(gaveUp("total-quote-async")).containsExactly(RetryEvent.Reason.DEADLINE);
        assertThat(Deadline.current()).isNull();
    }

    @Test
    void theFallbackRunsOutsideTheTotalWithTheCallersDeadline() {
        assertThat(client.withFallback("sku")).isEqualTo("cached sku");

        assertThat(clock.elapsed()).isEqualTo(Duration.ofMillis(500));
        assertThat(fallbackSaw.get()).isInstanceOf(CallTimeoutException.class);
        assertThat(fallbackDeadline).containsExactly((Deadline) null);
    }

    /** The deviation of the first pull request: with total, a call too late reaches the fallback, not the method. */
    @Test
    void aCallWhoseCallersDeadlineHasPassedIsRejectedAtEntryAndTheFallbackSeesIt() {
        Deadline passed = Deadline.after(Duration.ZERO, clock);

        assertThat(passed.call(() -> client.withFallback("sku"))).isEqualTo("cached sku");

        assertThat(calls).hasValue(0);
        assertThat(fallbackSaw.get()).isInstanceOf(DeadlineExceededException.class);
        assertThat(gaveUp("total-fallback")).isEmpty();
        assertThat(fallbackDeadline).containsExactly(passed);
    }

    @Test
    void anAsynchronousCallWhoseCallersDeadlineHasPassedReachesTheFallback() {
        CompletableFuture<String> result = Deadline.after(Duration.ZERO, clock)
                .call(() -> client.withFallbackAsync("sku"));

        assertThat(result.join()).isEqualTo("cached sku");
        assertThat(calls).hasValue(0);
        assertThat(fallbackSaw.get()).isInstanceOf(DeadlineExceededException.class);
    }

    @Test
    void aTotalAloneIsAlsoTheTimeoutOfEachAttempt() {
        assertThatThrownBy(() -> client.totalOnly("sku")).isInstanceOfSatisfying(CallTimeoutException.class, timeout -> {
            assertThat(timeout.cutByDeadline()).isFalse();
            assertThat(timeout.timeout()).isEqualTo(Duration.ofMillis(300));
        });
        assertThat(clock.elapsed()).isEqualTo(Duration.ofMillis(300));
    }

    /**
     * 0: outer opens 1 s and works 800 ms. 800: totalOnly gets the 200 ms left of it, not its own 300. At 1000 both
     * time out: outer's own timeout (1 s, its total) ends the call, with the nested one as its cause.
     */
    @Test
    void aNestedCallGetsWhatIsLeftOfTheOuterTotal() {
        assertThatThrownBy(() -> client.outer("sku")).isInstanceOf(CallTimeoutException.class)
                .hasCauseInstanceOf(CallTimeoutException.class)
                .cause().satisfies(nested -> {
                    CallTimeoutException timeout = (CallTimeoutException) nested;
                    assertThat(timeout.cutByDeadline()).isTrue();
                    assertThat(timeout.timeout()).isEqualTo(Duration.ofMillis(200));
                });
        assertThat(clock.elapsed()).isEqualTo(Duration.ofMillis(1000));
        assertThat(deadlinesLeft).containsExactly(Duration.ofMillis(200));
    }

    @Test
    void aNearerCallersDeadlineWinsOverTheTotal() {
        assertThatThrownBy(() -> Deadline.after(Duration.ofMillis(100), clock).run(() -> client.quote("sku")))
                .isInstanceOfSatisfying(CallTimeoutException.class,
                        timeout -> assertThat(timeout.timeout()).isEqualTo(Duration.ofMillis(100)));
        assertThat(clock.elapsed()).isEqualTo(Duration.ofMillis(100));
        assertThat(gaveUp("total-quote")).containsExactly(RetryEvent.Reason.DEADLINE);
    }
}
