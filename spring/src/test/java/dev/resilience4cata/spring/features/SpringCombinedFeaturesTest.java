package dev.resilience4cata.spring.features;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.resilience4cata.CallNotPermittedException;
import dev.resilience4cata.CircuitBreakerState;
import dev.resilience4cata.RateLimitExceededException;
import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.spring.features.CombinedBackends.CrmClient;
import dev.resilience4cata.spring.features.CombinedBackends.ExportClient;
import dev.resilience4cata.spring.features.CombinedBackends.ProductIndex;
import dev.resilience4cata.spring.features.CombinedBackends.ProfileClient;
import dev.resilience4cata.spring.features.CombinedBackends.StockReplicas;
import dev.resilience4cata.spring.features.CombinedBackends.TaxClient;
import dev.resilience4cata.spring.features.CombinedBackends.TrackingClient;
import dev.resilience4cata.spring.features.CombinedBackends.WarehouseClient;
import dev.resilience4cata.testkit.ManualClock;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;

/**
 * The "Combined" step of each policy section of the Spring Boot guide's "Every feature, the Spring way", in the same
 * application as {@link SpringFeaturesTest} (same context, same {@code features.yml}).
 */
@SpringBootTest(classes = SpringFeaturesTest.App.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.config.name=features", "spring.main.web-application-type=servlet",
                "management.endpoints.web.exposure.include=resilience4cata"})
class SpringCombinedFeaturesTest {

    @Autowired ResilienceRegistry registry;
    @Autowired ManualClock clock;

    @Autowired TrackingService tracking;
    @Autowired TrackingClient trackingClient;
    @Autowired WarehouseService warehouse;
    @Autowired WarehouseClient warehouseClient;
    @Autowired CrmService crm;
    @Autowired CrmClient crmClient;
    @Autowired ExportService exports;
    @Autowired ExportClient exportClient;
    @Autowired ProductSearchService productSearch;
    @Autowired ProductIndex productIndex;
    @Autowired TaxService taxes;
    @Autowired TaxClient taxClient;
    @Autowired StockLevelService stockLevels;
    @Autowired StockReplicas stockReplicas;
    @Autowired ProfileService profiles;
    @Autowired ProfileClient profileClient;

    private final ExecutorService threads = Executors.newCachedThreadPool();

    @BeforeEach
    void freshState() {
        for (Backends.Scripted backend : List.of(trackingClient, warehouseClient, crmClient, exportClient, productIndex,
                taxClient, profileClient)) {
            backend.reset();
        }
        stockReplicas.attempts.clear();
        registry.circuitBreaker("warehouse").reset();
        clock.advance(Duration.ofMinutes(1)); // a full rate limiter, and no pending wait from an earlier test
    }

    @AfterEach
    void releaseHeldCalls() throws InterruptedException {
        exportClient.release();
        productIndex.release();
        threads.shutdown();
        assertThat(threads.awaitTermination(30, TimeUnit.SECONDS)).isTrue();
        Thread.interrupted();
    }

    @Test
    void theCombinedBeansAreTheGeneratedSubclasses() {
        assertThat(List.of(tracking, warehouse, crm, exports, productSearch, taxes, stockLevels, profiles))
                .allSatisfy(bean -> assertThat(bean.getClass().getName()).endsWith("$Resilient"));
    }

    @Test
    void retryCombinedAHungAttemptIsCutAndRetried() {
        trackingClient.latencies.add(Duration.ofSeconds(30)); // the first attempt hangs
        assertThat(tracking.track("p-1")).isEqualTo("parcel p-1 in transit");
        assertThat(trackingClient.calls).hasValue(2);
        assertThat(Thread.currentThread().isInterrupted()).isFalse();

        trackingClient.reset();
        trackingClient.failure = new HttpClientErrorException(HttpStatus.NOT_FOUND);
        assertThatThrownBy(() -> tracking.track("p-2")).isInstanceOf(HttpClientErrorException.class);
        assertThat(trackingClient.calls).as("a 4xx is not retried").hasValue(1);
    }

    @Test
    void breakerCombinedRecordsEveryAttemptAndStopsTheRetries() {
        assertThat(registry.circuitBreaker("warehouse").config().minimumCalls()).isEqualTo(4);
        assertThat(registry.circuitBreaker("warehouse").config().waitInOpen()).isEqualTo(Duration.ofSeconds(20));
        warehouseClient.failure = new ResourceAccessException("warehouse is down");

        assertThatThrownBy(() -> warehouse.available("sku")).isInstanceOf(ResourceAccessException.class);
        assertThatThrownBy(() -> warehouse.available("sku")).isInstanceOf(ResourceAccessException.class);
        assertThat(warehouseClient.calls).as("two calls, two attempts each").hasValue(4);
        assertThat(registry.circuitBreaker("warehouse").state()).isEqualTo(CircuitBreakerState.OPEN);

        assertThatThrownBy(() -> warehouse.available("sku")).isInstanceOf(CallNotPermittedException.class);
        assertThat(warehouseClient.calls).as("rejected, and not retried").hasValue(4);
    }

    @Test
    void rateLimiterCombinedEveryAttemptTakesAPermit() {
        crmClient.failures.add(new HttpServerErrorException(HttpStatus.SERVICE_UNAVAILABLE));
        assertThat(crm.contact("c-1")).isEqualTo("contact c-1");
        assertThat(crmClient.calls).as("the 503 was retried").hasValue(2);

        assertThatThrownBy(() -> crm.contact("c-2")).isInstanceOf(RateLimitExceededException.class);
        assertThat(crmClient.calls).as("both permits went to the first call; the rejection is not retried").hasValue(2);
    }

    @Test
    void bulkheadCombinedAThirdExportIsQueued() throws Exception {
        exportClient.hold();
        Future<String> first = threads.submit(() -> exports.export("a"));
        Future<String> second = threads.submit(() -> exports.export("b"));
        assertThat(exportClient.entered.tryAcquire(2, 30, TimeUnit.SECONDS)).isTrue();

        assertThat(exports.export("c")).isEqualTo("export c queued");
        assertThat(exportClient.calls).hasValue(2);

        exportClient.release();
        assertThat(first.get(30, TimeUnit.SECONDS)).isEqualTo("export a");
        assertThat(second.get(30, TimeUnit.SECONDS)).isEqualTo("export b");
    }

    @Test
    void adaptiveLimitCombinedOverTheLimitAnEmptyPage() throws Exception {
        assertThat(registry.adaptiveLimit("product-search").limit()).isEqualTo(1);
        productIndex.hold();
        Future<List<String>> held = threads.submit(() -> productSearch.search("lamp"));
        assertThat(productIndex.entered.tryAcquire(1, 30, TimeUnit.SECONDS)).isTrue();

        assertThat(productSearch.search("desk")).isEmpty();
        assertThat(productIndex.calls).hasValue(1);

        productIndex.release();
        assertThat(held.get(30, TimeUnit.SECONDS)).containsExactly("lamp-a", "lamp-b");
    }

    @Test
    void timeoutCombinedEachAttemptHasItsOwnSecond() {
        taxClient.latencies.add(Duration.ofSeconds(30));
        assertThat(taxes.rate("DE")).isEqualTo("19% in DE");
        assertThat(taxClient.calls).hasValue(2);
        assertThat(Thread.currentThread().isInterrupted()).isFalse();
    }

    @Test
    void hedgeCombinedEachAttemptTimesOutOnItsOwnThenTheFallbackAnswers() throws Exception {
        CompletableFuture<Integer> level = stockLevels.level("sku");
        assertThat(stockReplicas.attempts).hasSize(1);

        clock.advance(Duration.ofMillis(50));
        awaitUntil(() -> stockReplicas.attempts.size() == 2);
        clock.advance(Duration.ofMillis(250));
        assertThat(level).as("the first attempt timed out, the second still has 50 ms").isNotDone();

        clock.advance(Duration.ofMillis(50));
        assertThat(level.get(30, TimeUnit.SECONDS)).isEqualTo(-1);
        assertThat(stockReplicas.attempts).hasSize(2);
    }

    @Test
    void hedgeCombinedTheFirstAnswerWins() throws Exception {
        CompletableFuture<Integer> level = stockLevels.level("sku");
        clock.advance(Duration.ofMillis(50));
        awaitUntil(() -> stockReplicas.attempts.size() == 2);
        stockReplicas.attempts.get(1).complete(12);
        assertThat(level.get(30, TimeUnit.SECONDS)).isEqualTo(12);
    }

    @Test
    void fallbackCombinedAnswersAfterTheRetriesButNotForA4xx() {
        profileClient.failure = new ResourceAccessException("profiles are down");
        assertThat(profiles.profile("ana")).isEqualTo("guest profile");
        assertThat(profileClient.calls).as("after three attempts").hasValue(3);

        profileClient.reset();
        profileClient.failure = new HttpClientErrorException(HttpStatus.NOT_FOUND);
        assertThatThrownBy(() -> profiles.profile("bob")).isInstanceOf(HttpClientErrorException.class);
        assertThat(profileClient.calls).as("not retried, and skipped by the fallback").hasValue(1);
    }

    private static void awaitUntil(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (!condition.getAsBoolean()) {
            assertThat(System.nanoTime() - deadline).as("condition not met in 30 s").isNegative();
            Thread.sleep(5);
        }
    }
}
