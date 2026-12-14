package dev.resilience4cata.examples.docs.bulkhead;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.resilience4cata.BulkheadFullException;
import dev.resilience4cata.BulkheadHandle;
import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.Resilient;
import dev.resilience4cata.testkit.ManualClock;
import dev.resilience4cata.testkit.ResilienceTesting;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/** The "From simple to complete" steps of {@code docs/en/policies/bulkhead.md}. */
class BulkheadStepsTest {

    private static final String EXPORT_ID = "dev.resilience4cata.examples.docs.bulkhead.ExportApi#export(java.lang.String)";

    private final ManualClock clock = new ManualClock();
    private final ResilienceRegistry registry = ResilienceTesting.registry(clock).build();

    @Test
    void step1TheTwentySixthConcurrentCallIsRejectedAtOnce() {
        AtomicReference<ExportApi> self = new AtomicReference<>();
        AtomicInteger ran = new AtomicInteger();
        AtomicInteger rejectedAt = new AtomicInteger();
        self.set(Resilient.of(ExportApi.class, id -> {
            int depth = ran.incrementAndGet();         // calls running right now, nested on this thread
            try {
                return self.get().export("r-" + (depth + 1));
            } catch (BulkheadFullException full) {
                rejectedAt.set(depth + 1);
                return "rejected";
            }
        }, registry));

        assertThat(self.get().export("r-1")).isEqualTo("rejected");
        assertThat(ran).hasValue(25);          // 25 calls ran at the same time
        assertThat(rejectedAt).hasValue(26);   // the 26th was rejected, and its method not called
        assertThat(clock.elapsed()).isZero();  // no waiting
        assertThat(registry.bulkhead(EXPORT_ID).config().maxWait()).isZero();
    }

    @Test
    void step2TheTwoMethodsShareTheSlotsAndACallWaitsUpToMaxWait() throws Exception {
        ResilienceRegistry oneSlot = ResilienceTesting.registry(clock)
                .bulkheadInstance("orders-db", b -> b.maxConcurrent(1)).build();
        CountDownLatch inside = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        OrderRepository orders = Resilient.of(OrderRepository.class, new OrderRepository() {
            @Override
            public String find(String orderId) {
                inside.countDown();
                await(release);
                return "order " + orderId;
            }

            @Override
            public List<String> byCustomer(String customerId) {
                return List.of("order 1");
            }
        }, oneSlot);
        BulkheadHandle pool = oneSlot.bulkhead("orders-db");
        assertThat(pool.config().maxWait()).isEqualTo(Duration.ofMillis(100));

        CompletableFuture<String> holder = CompletableFuture.supplyAsync(() -> orders.find("o-1"), Thread::startVirtualThread);
        assertThat(inside.await(5, TimeUnit.SECONDS)).isTrue();

        // find holds the only slot: byCustomer, a different method, waits for it
        CompletableFuture<List<String>> late = CompletableFuture.supplyAsync(() -> orders.byCustomer("c-1"), Thread::startVirtualThread);
        awaitWaiting(pool, 1);
        clock.advance(Duration.ofMillis(100));   // maxWait passed, nothing was released
        assertThat(late).failsWithin(Duration.ofSeconds(5)).withThrowableThat().withCauseInstanceOf(BulkheadFullException.class);

        CompletableFuture<List<String>> inTime = CompletableFuture.supplyAsync(() -> orders.byCustomer("c-1"), Thread::startVirtualThread);
        awaitWaiting(pool, 1);
        release.countDown();                     // the slot is released within maxWait
        assertThat(inTime.get(5, TimeUnit.SECONDS)).containsExactly("order 1");
        assertThat(holder.get(5, TimeUnit.SECONDS)).isEqualTo("order o-1");
    }

    @Test
    void step3OneSlotPerJobAndARejectedJobIsNotRetried() {
        ResilienceRegistry oneSlot = ResilienceTesting.registry(clock)
                .bulkheadInstance("export-jobs", b -> b.maxConcurrent(1)).build();
        AtomicReference<ExportJobApi> self = new AtomicReference<>();
        AtomicInteger attempts = new AtomicInteger();
        AtomicInteger nestedCalls = new AtomicInteger();
        AtomicReference<Throwable> nested = new AtomicReference<>();
        AtomicReference<Duration> nestedTook = new AtomicReference<>();
        self.set(Resilient.of(ExportJobApi.class, id -> {
            if (!id.equals("job-1")) {
                nestedCalls.incrementAndGet();
                return "done " + id;
            }
            if (attempts.incrementAndGet() == 1) {
                Duration before = clock.elapsed();
                try {
                    self.get().submit("job-2");        // a second job while job-1 holds the only slot
                } catch (BulkheadFullException full) {
                    nested.set(full);
                }
                nestedTook.set(clock.elapsed().minus(before));
                throw new IllegalStateException("export service busy");   // job-1's first attempt fails
            }
            return "done " + id;
        }, oneSlot));

        assertThat(self.get().submit("job-1")).isEqualTo("done job-1");
        assertThat(attempts).hasValue(2);                  // job-1 was retried, inside its slot
        assertThat(nested.get()).isInstanceOf(BulkheadFullException.class);
        assertThat(nestedCalls).hasValue(0);               // job-2 never ran
        assertThat(nestedTook.get()).isZero();             // and was not retried: no delay
        assertThat(oneSlot.bulkhead("export-jobs").concurrentCalls()).isZero();
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void awaitWaiting(BulkheadHandle handle, int waiting) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (handle.waitingCalls() != waiting && System.nanoTime() < deadline) {
            Thread.sleep(1);
        }
        assertThat(handle.waitingCalls()).isEqualTo(waiting);
    }
}
