package dev.resilience4cata.examples;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.resilience4cata.BulkheadFullException;
import dev.resilience4cata.CallTimeoutException;
import dev.resilience4cata.CircuitBreakerState;
import dev.resilience4cata.Deadline;
import dev.resilience4cata.DeadlineExceededException;
import dev.resilience4cata.RateLimitExceededException;
import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.Resilient;
import dev.resilience4cata.event.HedgeEvent;
import dev.resilience4cata.event.ResilienceEvent;
import dev.resilience4cata.event.RetryEvent;
import dev.resilience4cata.testkit.ManualClock;
import dev.resilience4cata.testkit.ResilienceTesting;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * Generated code honors a {@link Deadline}: the timelines of the design (a timeout per attempt cut by the deadline,
 * a nested call that gets only what is left, a call that starts too late), synchronous and asynchronous, on a
 * {@link ManualClock}.
 */
class DeadlineEndToEndTest {

    private final ManualClock clock = new ManualClock();
    private final List<ResilienceEvent> events = new CopyOnWriteArrayList<>();
    private final ResilienceRegistry registry = ResilienceTesting.registry(clock)
            .listen(ResilienceEvent.class, events::add).build();
    private final AtomicInteger calls = new AtomicInteger();
    private final List<Duration> attemptStarts = new CopyOnWriteArrayList<>();
    private final List<Deadline> deadlinesSeen = new CopyOnWriteArrayList<>();
    private final AtomicReference<Deadline> fallbackSaw = new AtomicReference<>();
    private final CountDownLatch release = new CountDownLatch(1);
    private final CountDownLatch holding = new CountDownLatch(1);

    private final DeadlineClient client = Resilient.of(DeadlineClient.class, new DeadlineClient() {
        @Override
        public String quote(String sku) {
            attempt();
            return hang();
        }

        @Override
        public String reserve(String sku) {
            calls.incrementAndGet();
            sleep(Duration.ofMillis(600));
            return "reserved " + sku;
        }

        @Override
        public String charge(String payment) {
            attempt();
            return hang();
        }

        @Override
        public CompletableFuture<String> quoteAsync(String sku) {
            attempt();
            return new CompletableFuture<>(); // never completes: only the timeout ends the attempt
        }

        @Override
        public CompletableFuture<String> retriedAsync(String sku) {
            throw new UnsupportedOperationException("real-time registry only");
        }

        @Override
        public String withFallback(String sku) {
            calls.incrementAndGet();
            return "fresh " + sku;
        }

        @Override
        public String cached(String sku, Throwable failure) {
            fallbackSaw.set(Deadline.current());
            return "cached " + sku + " after " + failure.getClass().getSimpleName();
        }

        @Override
        public CompletableFuture<String> hedged(String key) {
            attempt();
            return new CompletableFuture<>();
        }

        @Override
        public CompletableFuture<String> queued(String id) {
            calls.incrementAndGet();
            return new CompletableFuture<>();
        }

        @Override
        public String held(String id) {
            calls.incrementAndGet();
            holding.countDown();
            try {
                release.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return "held " + id;
        }

        @Override
        public String paced(String id) {
            calls.incrementAndGet();
            return "paced " + id;
        }
    }, registry);

    @AfterEach
    void clearInterrupt() {
        release.countDown();
        Thread.interrupted();
    }

    private void attempt() {
        calls.incrementAndGet();
        attemptStarts.add(clock.elapsed());
        Deadline current = Deadline.current();
        if (current != null) {
            deadlinesSeen.add(current);
        }
    }

    /** Hangs until the timeout interrupts the call, one millisecond of the manual clock at a time. */
    private String hang() {
        try {
            while (true) {
                clock.sleep(Duration.ofMillis(1));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt(); // as well-behaved code does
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

    private Deadline deadline(long millis) {
        return Deadline.after(Duration.ofMillis(millis), clock);
    }

    private List<RetryEvent.Reason> gaveUp(String id) {
        return events.stream().filter(RetryEvent.GaveUp.class::isInstance).map(RetryEvent.GaveUp.class::cast)
                .filter(event -> event.id().equals(id)).map(RetryEvent.GaveUp::reason).toList();
    }

    @Test
    void withoutADeadlineEveryAttemptGetsItsWholeTimeout() {
        assertThatThrownBy(() -> client.quote("sku")).isInstanceOf(CallTimeoutException.class);

        assertThat(clock.elapsed()).isEqualTo(Duration.ofMillis(900)); // 200 + 150 + 200 + 150 + 200
        assertThat(calls).hasValue(3);
        assertThat(gaveUp("deadline-quote")).containsExactly(RetryEvent.Reason.MAX_ATTEMPTS);
    }

    /** 0: attempt 1, 200 ms. 200: wait 150. 350: attempt 2 gets the 150 ms left. 500: no time for attempt 3. */
    @Test
    void theDeadlineCutsTheAttemptThatWouldRunPastItAndNoFurtherAttemptStarts() {
        assertThatThrownBy(() -> deadline(500).run(() -> client.quote("sku")))
                .isInstanceOfSatisfying(CallTimeoutException.class, timeout -> {
                    assertThat(timeout.cutByDeadline()).isTrue();
                    assertThat(timeout.timeout()).isEqualTo(Duration.ofMillis(150));
                    assertThat(timeout).hasMessageContaining("all that was left of its deadline");
                });

        assertThat(clock.elapsed()).isEqualTo(Duration.ofMillis(500));
        assertThat(attemptStarts).containsExactly(Duration.ZERO, Duration.ofMillis(350));
        assertThat(gaveUp("deadline-quote")).containsExactly(RetryEvent.Reason.DEADLINE);
        assertThat(Deadline.current()).isNull(); // put back after the call
    }

    @Test
    void attemptsThatFailFastAllStartWhenTheDeadlineLeavesThemTime() {
        DeadlineClient failing = Resilient.of(DeadlineClient.class, new DeadlineClient() {
            @Override
            public String quote(String sku) {
                attempt();
                sleep(Duration.ofMillis(10));
                throw new IllegalStateException("failed fast");
            }

            @Override
            public String reserve(String sku) {
                throw new UnsupportedOperationException();
            }

            @Override
            public String charge(String payment) {
                throw new UnsupportedOperationException();
            }

            @Override
            public CompletableFuture<String> quoteAsync(String sku) {
                throw new UnsupportedOperationException();
            }

            @Override
            public CompletableFuture<String> retriedAsync(String sku) {
                throw new UnsupportedOperationException();
            }

            @Override
            public String withFallback(String sku) {
                throw new UnsupportedOperationException();
            }

            @Override
            public CompletableFuture<String> hedged(String key) {
                throw new UnsupportedOperationException();
            }

            @Override
            public CompletableFuture<String> queued(String id) {
                throw new UnsupportedOperationException();
            }

            @Override
            public String held(String id) {
                throw new UnsupportedOperationException();
            }

            @Override
            public String paced(String id) {
                throw new UnsupportedOperationException();
            }
        }, registry);

        assertThatThrownBy(() -> deadline(500).run(() -> failing.quote("sku")))
                .isInstanceOf(IllegalStateException.class);

        assertThat(attemptStarts).containsExactly(Duration.ZERO, Duration.ofMillis(160), Duration.ofMillis(320));
        assertThat(gaveUp("deadline-quote")).containsExactly(RetryEvent.Reason.MAX_ATTEMPTS);
    }

    /** reserve takes 600 ms of the 1 s; charge gets 400 ms instead of its 500, and no time for a retry. */
    @Test
    void aNestedCallGetsOnlyWhatIsLeft() {
        assertThatThrownBy(() -> deadline(1_000).call(() -> {
            client.reserve("sku");
            return client.charge("card");
        })).isInstanceOfSatisfying(CallTimeoutException.class,
                timeout -> assertThat(timeout.timeout()).isEqualTo(Duration.ofMillis(400)));

        assertThat(clock.elapsed()).isEqualTo(Duration.ofMillis(1_000));
        assertThat(attemptStarts).containsExactly(Duration.ofMillis(600));
        assertThat(gaveUp("deadline-charge")).containsExactly(RetryEvent.Reason.DEADLINE);
    }

    @Test
    void aCallThatStartsAfterItsDeadlineIsRejectedWithoutCallingTheMethodNorOpeningTheBreaker() {
        assertThatThrownBy(() -> deadline(0).run(() -> client.charge("card")))
                .isInstanceOf(DeadlineExceededException.class)
                .hasMessageContaining("Deadline passed before the call to");

        assertThat(calls).hasValue(0);
        assertThat(registry.circuitBreaker("deadline-charge").state()).isEqualTo(CircuitBreakerState.CLOSED);
        assertThat(gaveUp("deadline-charge")).containsExactly(RetryEvent.Reason.DEADLINE);
    }

    @Test
    void theFallbackRunsWithTheCallersDeadline() {
        Deadline passed = deadline(0);

        String result = passed.call(() -> client.withFallback("sku"));

        assertThat(result).isEqualTo("cached sku after DeadlineExceededException");
        assertThat(calls).hasValue(0);
        assertThat(fallbackSaw.get()).isSameAs(passed);
    }

    /** As the synchronous timeline, with every later attempt started from the manual clock's thread. */
    @Test
    void anAsyncCallKeepsItsDeadlineAcrossAttempts() {
        Deadline deadline = deadline(500);
        CompletableFuture<String> result = deadline.call(() -> client.quoteAsync("sku"));
        assertThat(Deadline.current()).isNull();

        clock.advanceUntilIdle();

        assertThat(result).isCompletedExceptionally();
        assertThatThrownBy(result::join).cause().isInstanceOfSatisfying(CallTimeoutException.class, timeout -> {
            assertThat(timeout.cutByDeadline()).isTrue();
            assertThat(timeout.timeout()).isEqualTo(Duration.ofMillis(150));
        });
        assertThat(clock.elapsed()).isEqualTo(Duration.ofMillis(500));
        assertThat(attemptStarts).containsExactly(Duration.ZERO, Duration.ofMillis(350));
        assertThat(deadlinesSeen).containsExactly(deadline, deadline);
        assertThat(gaveUp("deadline-quote-async")).containsExactly(RetryEvent.Reason.DEADLINE);
        assertThat(Deadline.current()).as("put back on the thread that advanced the clock").isNull();
        assertThat(clock.pendingTasks()).isZero();
    }

    @Test
    void anAsyncCallThatStartsAfterItsDeadlineFailsWithoutCallingTheMethod() {
        CompletableFuture<String> result = deadline(0).call(() -> client.quoteAsync("sku"));

        assertThatThrownBy(result::join).cause().isInstanceOf(DeadlineExceededException.class);
        assertThat(calls).hasValue(0);
    }

    @Test
    void aRetryOnANewVirtualThreadSeesTheCallersDeadline() throws Exception {
        AtomicReference<Deadline> seen = new AtomicReference<>();
        AtomicReference<Boolean> virtual = new AtomicReference<>();
        AtomicInteger attempts = new AtomicInteger();
        DeadlineClient realTime = Resilient.of(DeadlineClient.class, new DeadlineClient() {
            @Override
            public CompletableFuture<String> retriedAsync(String sku) {
                if (attempts.incrementAndGet() == 1) {
                    return CompletableFuture.failedFuture(new IOException("down"));
                }
                seen.set(Deadline.current());
                virtual.set(Thread.currentThread().isVirtual());
                return CompletableFuture.completedFuture("second " + sku);
            }

            @Override
            public String quote(String sku) {
                throw new UnsupportedOperationException();
            }

            @Override
            public String reserve(String sku) {
                throw new UnsupportedOperationException();
            }

            @Override
            public String charge(String payment) {
                throw new UnsupportedOperationException();
            }

            @Override
            public CompletableFuture<String> quoteAsync(String sku) {
                throw new UnsupportedOperationException();
            }

            @Override
            public String withFallback(String sku) {
                throw new UnsupportedOperationException();
            }

            @Override
            public CompletableFuture<String> hedged(String key) {
                throw new UnsupportedOperationException();
            }

            @Override
            public CompletableFuture<String> queued(String id) {
                throw new UnsupportedOperationException();
            }

            @Override
            public String held(String id) {
                throw new UnsupportedOperationException();
            }

            @Override
            public String paced(String id) {
                throw new UnsupportedOperationException();
            }
        }, ResilienceRegistry.builder().build());
        Deadline deadline = Deadline.after(Duration.ofMinutes(1));

        String result = deadline.call(() -> realTime.retriedAsync("sku")).get(30, TimeUnit.SECONDS);

        assertThat(result).isEqualTo("second sku");
        assertThat(seen.get()).isSameAs(deadline);
        assertThat(virtual.get()).isTrue();
    }

    /** Hedges at 50 ms and 100 ms; the deadline at 70 ms leaves time for the first only. */
    @Test
    void noHedgeStartsOnceTheDeadlineHasPassed() {
        CompletableFuture<String> result = deadline(70).call(() -> client.hedged("key"));

        clock.advance(Duration.ofMillis(150));

        assertThat(attemptStarts).containsExactly(Duration.ZERO, Duration.ofMillis(50));
        assertThat(events).filteredOn(HedgeEvent.Skipped.class::isInstance).map(HedgeEvent.Skipped.class::cast)
                .extracting(HedgeEvent.Skipped::reason).containsExactly(HedgeEvent.SkipReason.DEADLINE);
        result.cancel(true);
    }

    @Test
    void aQueuedAsyncCallWaitsNoLongerThanItsDeadline() {
        CompletableFuture<String> holder = client.queued("first");
        CompletableFuture<String> waiting = deadline(100).call(() -> client.queued("second"));
        assertThat(waiting).isNotDone();

        clock.advance(Duration.ofMillis(100));

        assertThatThrownBy(waiting::join).cause().isInstanceOf(BulkheadFullException.class);
        holder.cancel(true);
    }

    @Test
    void aQueuedAsyncCallWithNoTimeLeftIsRejectedAtOnce() {
        CompletableFuture<String> holder = client.queued("first");

        CompletableFuture<String> late = deadline(0).call(() -> client.queued("second"));

        assertThatThrownBy(late::join).cause().isInstanceOf(BulkheadFullException.class);
        assertThat(registry.bulkhead("deadline-bulkhead").waitingCalls()).isZero();
        holder.cancel(true);
    }

    @Test
    void aSynchronousCallerWithNoTimeLeftDoesNotWaitForASlot() throws Exception {
        Thread first = Thread.ofVirtual().start(() -> client.held("first"));
        assertThat(holding.await(30, TimeUnit.SECONDS)).isTrue();

        assertThatThrownBy(() -> deadline(0).run(() -> client.held("second")))
                .isInstanceOf(BulkheadFullException.class);

        release.countDown();
        first.join(Duration.ofSeconds(30));
        assertThat(calls).hasValue(1);
    }

    @Test
    void aRateLimiterDoesNotWaitPastTheDeadline() {
        assertThat(client.paced("first")).isEqualTo("paced first");

        assertThatThrownBy(() -> deadline(500).run(() -> client.paced("second")))
                .isInstanceOf(RateLimitExceededException.class);
        assertThat(clock.elapsed()).isZero(); // no wait: the permit would come after the deadline

        assertThat(deadline(2_000).call(() -> client.paced("third"))).isEqualTo("paced third");
        assertThat(clock.elapsed()).isEqualTo(Duration.ofSeconds(1)); // waited for the permit, within the deadline
    }

    @Test
    void deadlinesNestAndTheNearestApplies() {
        Deadline outer = deadline(300);
        outer.run(() -> deadline(5_000).run(() -> assertThat(Deadline.current()).isSameAs(outer)));
        Deadline inner = deadline(100);
        outer.run(() -> inner.run(() -> assertThat(Deadline.current()).isSameAs(inner)));
    }
}
