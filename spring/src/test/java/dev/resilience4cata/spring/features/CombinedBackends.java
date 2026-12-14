package dev.resilience4cata.spring.features;

import dev.resilience4cata.testkit.ManualClock;
import java.time.Duration;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.stereotype.Component;

/** The dependencies of the "Combined" examples of the guide's policy sections, scripted like {@link Backends}. */
final class CombinedBackends {

    private CombinedBackends() {
    }

    /** A dependency whose calls can hang on the manual clock: one latency per call, from {@link #latencies}. */
    abstract static class Slow extends Backends.Scripted {

        private final ManualClock clock;
        final Queue<Duration> latencies = new ConcurrentLinkedQueue<>();

        Slow(ManualClock clock) {
            this.clock = clock;
        }

        final void slowCall() {
            call();
            Duration latency = latencies.poll();
            if (latency != null) {
                try {
                    clock.sleep(latency); // a hang: the timeout interrupts the sleep
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("interrupted", e);
                }
            }
        }

        @Override
        void reset() {
            super.reset();
            latencies.clear();
        }
    }

    @Component
    static class TrackingClient extends Slow {

        TrackingClient(ManualClock clock) {
            super(clock);
        }

        String track(String parcelId) {
            slowCall();
            return "parcel " + parcelId + " in transit";
        }
    }

    @Component
    static class WarehouseClient extends Backends.Scripted {

        int available(String sku) {
            call();
            return 12;
        }
    }

    @Component
    static class CrmClient extends Backends.Scripted {

        String contact(String id) {
            call();
            return "contact " + id;
        }
    }

    @Component
    static class ExportClient extends Backends.Scripted {

        String export(String id) {
            call();
            return "export " + id;
        }
    }

    @Component
    static class ProductIndex extends Backends.Scripted {

        List<String> search(String query) {
            call();
            return List.of(query + "-a", query + "-b");
        }
    }

    @Component
    static class TaxClient extends Slow {

        TaxClient(ManualClock clock) {
            super(clock);
        }

        String rate(String region) {
            slowCall();
            return "19% in " + region;
        }
    }

    /** Stock replicas: every attempt gets a future that the test completes, or leaves pending. */
    @Component
    static class StockReplicas {

        final List<CompletableFuture<Integer>> attempts = new CopyOnWriteArrayList<>();

        CompletableFuture<Integer> level(String sku) {
            CompletableFuture<Integer> attempt = new CompletableFuture<>();
            attempts.add(attempt);
            return attempt;
        }
    }

    @Component
    static class ProfileClient extends Backends.Scripted {

        String profile(String userId) {
            call();
            return "profile of " + userId;
        }
    }
}
