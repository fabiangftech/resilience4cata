package dev.resilience4cata.examples.docs.combining;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.resilience4cata.CallNotPermittedException;
import dev.resilience4cata.CircuitBreakerState;
import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.Resilient;
import dev.resilience4cata.testkit.ManualClock;
import dev.resilience4cata.testkit.ResilienceTesting;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** Every claim and snippet of {@code docs/en/guides/combining.md}. */
class CombiningPageTest {

    private final ManualClock clock = new ManualClock();
    private final ResilienceRegistry registry = ResilienceTesting.registry(clock).build();
    private final AtomicInteger calls = new AtomicInteger();

    @AfterEach
    void clearInterrupt() {
        Thread.interrupted();
    }

    @Test
    void step1TheRetryRepeatsOnlyWhatCanSucceed() throws IOException {
        InventoryRetry inventory = Resilient.of(InventoryRetry.class, sku -> {
            if (calls.incrementAndGet() < 3) {
                throw new IOException("connection reset");
            }
            return "in stock";
        }, registry);

        assertThat(inventory.availability("sku-1")).isEqualTo("in stock");
        assertThat(calls).hasValue(3);

        calls.set(0);
        InventoryRetry rejecting = Resilient.of(InventoryRetry.class, sku -> {
            calls.incrementAndGet();
            throw new IllegalArgumentException("no such sku");
        }, ResilienceTesting.registry(clock).build());
        assertThatThrownBy(() -> rejecting.availability("?")).isInstanceOf(IllegalArgumentException.class);
        assertThat(calls).hasValue(1);   // not an IOException: not retried
    }

    @Test
    void step2EachAttemptHasItsOwnTimeout() throws IOException {
        InventoryTimeout inventory = Resilient.of(InventoryTimeout.class, sku -> {
            if (calls.incrementAndGet() == 1) {
                try {
                    clock.sleep(Duration.ofSeconds(30));   // the first attempt hangs
                } catch (InterruptedException e) {
                    throw new InterruptedIOException("interrupted by the timeout");
                }
            }
            return "in stock";
        }, registry);

        assertThat(inventory.availability("sku-1")).isEqualTo("in stock");
        assertThat(calls).hasValue(2);   // the hung attempt timed out after 1s, and the retry tried again
    }

    @Test
    void step2WithoutCallTimeoutExceptionInRetryOnTheTimeoutIsFinal() {
        InventoryRetryAndTimeoutOnlyIo inventory = Resilient.of(InventoryRetryAndTimeoutOnlyIo.class, sku -> {
            calls.incrementAndGet();
            try {
                clock.sleep(Duration.ofSeconds(30));
            } catch (InterruptedException e) {
                throw new IllegalStateException("interrupted", e);
            }
            return "in stock";
        }, registry);

        assertThatThrownBy(() -> inventory.availability("sku-1")).isInstanceOf(dev.resilience4cata.CallTimeoutException.class);
        assertThat(calls).hasValue(1);
    }

    @Test
    void step3AnOpenBreakerStopsTheRetries() {
        InventoryBreaker inventory = Resilient.of(InventoryBreaker.class, sku -> {
            calls.incrementAndGet();
            throw new IOException("connection refused");
        }, registry);

        assertThatThrownBy(() -> inventory.availability("sku-1")).isInstanceOf(IOException.class);
        assertThat(calls).hasValue(3);   // three attempts, three failures recorded

        assertThatThrownBy(() -> inventory.availability("sku-1")).isInstanceOf(CallNotPermittedException.class);
        assertThat(calls).hasValue(4);   // the fourth failure opened the breaker; the next attempt was rejected
        assertThat(registry.circuitBreaker("inventory").state()).isEqualTo(CircuitBreakerState.OPEN);

        assertThatThrownBy(() -> inventory.availability("sku-1")).isInstanceOf(CallNotPermittedException.class);
        assertThat(calls).hasValue(4);   // while open, nothing reaches the dependency
    }

    @Test
    void step4TheFallbackAnswersWhenEverythingElseFailed() throws IOException {
        InventoryFallback inventory = Resilient.of(InventoryFallback.class, sku -> {
            calls.incrementAndGet();
            throw new IOException("connection refused");
        }, registry);

        assertThat(inventory.availability("sku-1")).isEqualTo("unknown, check again later");
        assertThat(calls).hasValue(3);   // after the retries
        assertThat(inventory.availability("sku-1")).isEqualTo("unknown, check again later");
        assertThat(inventory.availability("sku-1")).isEqualTo("unknown, check again later");
        assertThat(calls).hasValue(4);   // the breaker opened: the last call did not reach the dependency
    }

    @Test
    void aFullBulkheadGetsTheFallback() {
        ResilienceRegistry oneSlot = ResilienceTesting.registry(clock)
                .bulkheadInstance("reports", b -> b.maxConcurrent(1)).build();
        AtomicReference<ReportApi> self = new AtomicReference<>();
        List<String> inner = new ArrayList<>();
        self.set(Resilient.of(ReportApi.class, id -> {
            if (id.equals("r-1")) {
                inner.add(self.get().report("r-2"));   // a second call while the only slot is taken
            }
            return "report " + id;
        }, oneSlot));

        assertThat(self.get().report("r-1")).isEqualTo("report r-1");
        assertThat(inner).containsExactly("report r-2 is queued");
    }

    @Test
    void theRateLimiterWaitsWithinMaxWait() {
        SmsApi sms = Resilient.of(SmsApi.class, (phone, text) -> "sent to " + phone, registry);
        for (int i = 0; i < 10; i++) {
            assertThat(sms.send("+56 9 1234 5678", "code " + i)).startsWith("sent");
        }
        assertThat(clock.elapsed()).isZero();
        assertThat(sms.send("+56 9 1234 5678", "code 10")).startsWith("sent");
        assertThat(clock.elapsed()).isEqualTo(Duration.ofMillis(100));   // the next permit was 100 ms away
    }

    @Test
    void beyondMaxWaitTheFallbackQueuesIt() {
        ResilienceRegistry noWait = ResilienceTesting.registry(clock)
                .rateLimiterInstance("sms", r -> r.maxWait(Duration.ZERO)).build();
        SmsApi sms = Resilient.of(SmsApi.class, (phone, text) -> "sent to " + phone, noWait);
        for (int i = 0; i < 10; i++) {
            sms.send("+56 9 1234 5678", "code " + i);
        }
        assertThat(sms.send("+56 9 1234 5678", "code 10")).isEqualTo("queued for +56 9 1234 5678");
    }

    @Test
    void anAdaptiveLimitThatIsFullGetsTheFallback() {
        ResilienceRegistry oneAtATime = ResilienceTesting.registry(clock)
                .adaptiveLimitInstance("search", a -> a.initialLimit(1)).build();
        AtomicReference<SearchApi> self = new AtomicReference<>();
        List<List<String>> inner = new ArrayList<>();
        self.set(Resilient.of(SearchApi.class, query -> {
            if (query.equals("boots")) {
                inner.add(self.get().search("socks"));   // over the current limit of 1
            }
            return List.of(query + " 42");
        }, oneAtATime));

        assertThat(self.get().search("boots")).containsExactly("boots 42");
        assertThat(inner).containsExactly(List.of());
    }

    @Test
    void theBundleGivesEveryMethodTheSameStack() {
        PaymentsApi payments = Resilient.of(PaymentsApi.class, new PaymentsApi() {
            @Override
            public String status(String paymentId) {
                return "settled";
            }

            @Override
            public String charge(String orderId) {
                calls.incrementAndGet();
                throw new IllegalStateException("card declined");
            }

            @Override
            public String refund(String paymentId) {
                return "refunded";
            }
        }, registry);

        assertThat(payments.status("p-1")).isEqualTo("settled");
        assertThatThrownBy(() -> payments.charge("o-1")).isInstanceOf(IllegalStateException.class);
        assertThat(calls).hasValue(1);   // the charge was not repeated

        registry.circuitBreaker("partner").forceOpen();   // one breaker for the partner, shared by the three methods
        assertThat(payments.status("p-1")).isEqualTo("pending");
        assertThatThrownBy(() -> payments.refund("p-1")).isInstanceOf(CallNotPermittedException.class);
        assertThatThrownBy(() -> payments.charge("o-2")).isInstanceOf(CallNotPermittedException.class);
        assertThat(calls).hasValue(1);
    }
}
