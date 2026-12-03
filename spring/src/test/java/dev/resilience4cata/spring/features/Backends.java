package dev.resilience4cata.spring.features;

import dev.resilience4cata.testkit.ManualClock;
import java.time.Duration;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.stereotype.Component;

/**
 * The dependencies of the guide's beans (HTTP clients in a real application), as test doubles that the test scripts:
 * failures, slow calls on the manual clock, and calls held until the test releases them.
 */
final class Backends {

    private Backends() {
    }

    /** A dependency's calls: counted, failing as scripted, and held while the gate is closed. */
    abstract static class Scripted {

        final AtomicInteger calls = new AtomicInteger();
        /** Thrown by the next calls, one each. */
        final Queue<RuntimeException> failures = new ConcurrentLinkedQueue<>();
        /** Thrown by every call once {@link #failures} is empty, unless null. */
        volatile RuntimeException failure;
        /** One permit per call that has started (before it waits at the gate). */
        final Semaphore entered = new Semaphore(0);
        private volatile CountDownLatch gate;

        /** Holds the next calls until {@link #release()}. */
        void hold() {
            gate = new CountDownLatch(1);
        }

        void release() {
            CountDownLatch open = gate;
            gate = null;
            if (open != null) {
                open.countDown();
            }
        }

        void reset() {
            release();
            calls.set(0);
            failures.clear();
            failure = null;
            entered.drainPermits();
        }

        final void call() {
            calls.incrementAndGet();
            entered.release();
            CountDownLatch closed = gate;
            if (closed != null) {
                try {
                    if (!closed.await(30, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("the test never released the call");
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(e);
                }
            }
            RuntimeException next = failures.poll();
            if (next == null) {
                next = failure;
            }
            if (next != null) {
                throw next;
            }
        }
    }

    @Component
    static class CarrierClient extends Scripted {

        String quote(String parcelId) {
            call();
            return "quote for " + parcelId;
        }
    }

    @Component
    static class InventoryClient extends Scripted {

        int stock(String sku) {
            call();
            return 7;
        }
    }

    @Component
    static class PartnerClient extends Scripted {

        String lookup(String sku) {
            call();
            return "partner offer for " + sku;
        }
    }

    @Component
    static class ReportRenderer extends Scripted {

        String render(String reportId) {
            call();
            return "report " + reportId;
        }
    }

    @Component
    static class SearchBackend extends Scripted {

        List<String> search(String query) {
            call();
            return List.of(query + "-1", query + "-2");
        }
    }

    @Component
    static class RecommendationClient extends Scripted {

        List<String> forUser(String userId) {
            call();
            return List.of("lamp for " + userId, "desk for " + userId);
        }
    }

    @Component
    static class PopularItems {

        List<String> top(int count) {
            return List.of("bestseller-1", "bestseller-2", "bestseller-3", "bestseller-4").subList(0, count);
        }
    }

    @Component
    static class CatalogClient extends Scripted {

        String product(String sku) {
            call();
            return "product " + sku;
        }
    }

    /** Exchange rates: a sync call that can be slow on the manual clock, and an async one that the test completes. */
    @Component
    static class RatesClient extends Scripted {

        private final ManualClock clock;
        volatile String rate = "1.08";
        /** How long a sync call takes, on the manual clock. */
        volatile Duration latency = Duration.ZERO;
        final List<CompletableFuture<String>> pending = new CopyOnWriteArrayList<>();

        RatesClient(ManualClock clock) {
            this.clock = clock;
        }

        String fetch(String currency) {
            call();
            if (!latency.isZero()) {
                try {
                    clock.sleep(latency); // a slow answer: the timeout interrupts the sleep
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("interrupted while fetching " + currency, e);
                }
            }
            return rate;
        }

        CompletableFuture<String> fetchAsync(String currency) {
            CompletableFuture<String> answer = new CompletableFuture<>();
            pending.add(answer);
            return answer;
        }

        @Override
        void reset() {
            super.reset();
            rate = "1.08";
            latency = Duration.ZERO;
            pending.clear();
        }
    }

    /** Price replicas: every attempt gets a future that the test completes. */
    @Component
    static class PriceReplicas {

        final List<CompletableFuture<String>> attempts = new CopyOnWriteArrayList<>();

        CompletableFuture<String> price(String sku) {
            CompletableFuture<String> attempt = new CompletableFuture<>();
            attempts.add(attempt);
            return attempt;
        }
    }

    /** A third-party geocoder whose classes cannot be annotated, registered by a {@code @Bean} method. */
    static class LegacyGeocoder extends Scripted {

        String city(String postcode) {
            call();
            return "Berlin";
        }
    }
}
