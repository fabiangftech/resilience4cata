package dev.resilience4cata.spring.features;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.resilience4cata.AdaptiveLimitFullException;
import dev.resilience4cata.BulkheadFullException;
import dev.resilience4cata.CallNotPermittedException;
import dev.resilience4cata.CallTimeoutException;
import dev.resilience4cata.CircuitBreakerSnapshot;
import dev.resilience4cata.CircuitBreakerState;
import dev.resilience4cata.RateLimitExceededException;
import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.spring.features.Backends.CarrierClient;
import dev.resilience4cata.spring.features.Backends.CatalogClient;
import dev.resilience4cata.spring.features.Backends.InventoryClient;
import dev.resilience4cata.spring.features.Backends.LegacyGeocoder;
import dev.resilience4cata.spring.features.Backends.PartnerClient;
import dev.resilience4cata.spring.features.Backends.PriceReplicas;
import dev.resilience4cata.spring.features.Backends.RatesClient;
import dev.resilience4cata.spring.features.Backends.RecommendationClient;
import dev.resilience4cata.spring.features.Backends.ReportRenderer;
import dev.resilience4cata.spring.features.Backends.SearchBackend;
import dev.resilience4cata.testkit.ManualClock;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;

/**
 * Every feature of the Spring Boot guide's "Every feature, the Spring way" section, in one Spring MVC application on
 * Tomcat configured by {@code features.yml}: each policy behaves as the guide says, and its rejections reach HTTP
 * clients as the statuses of {@link ResilienceErrors}. The registry follows a {@link ManualClock}, and concurrent calls
 * are held by latches, so nothing depends on timing.
 */
@SpringBootTest(classes = SpringFeaturesTest.App.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.config.name=features", "spring.main.web-application-type=servlet",
                "management.endpoints.web.exposure.include=resilience4cata"})
class SpringFeaturesTest {

    @SpringBootApplication(scanBasePackageClasses = SpringFeaturesTest.class)
    static class App {

        @Bean
        ManualClock clock() {
            return new ManualClock();
        }

        @Bean
        LegacyGeocoder legacyGeocoder() {
            return new LegacyGeocoder();
        }
    }

    @LocalServerPort
    int port;

    @Autowired
    ResilienceRegistry registry;

    @Autowired
    ManualClock clock;

    @Autowired
    MeterRegistry meters;

    @Autowired
    ShippingService shipping;

    @Autowired
    CarrierClient carrier;

    @Autowired
    InventoryService inventory;

    @Autowired
    InventoryClient inventoryClient;

    @Autowired
    PartnerCatalog partners;

    @Autowired
    PartnerClient partnerClient;

    @Autowired
    ReportService reports;

    @Autowired
    ReportRenderer renderer;

    @Autowired
    SearchService search;

    @Autowired
    SearchBackend searchBackend;

    @Autowired
    ExchangeRates rates;

    @Autowired
    RatesClient ratesClient;

    @Autowired
    PriceService prices;

    @Autowired
    PriceReplicas replicas;

    @Autowired
    RecommendationService recommendations;

    @Autowired
    RecommendationClient recommendationClient;

    @Autowired
    CatalogService catalog;

    @Autowired
    CatalogClient catalogClient;

    @Autowired
    Geocoding geocoding;

    @Autowired
    LegacyGeocoder geocoder;

    private final ExecutorService threads = Executors.newCachedThreadPool();
    private final HttpClient http = HttpClient.newHttpClient();

    @BeforeEach
    void freshState() {
        for (Backends.Scripted backend : List.of(carrier, inventoryClient, partnerClient, renderer, searchBackend,
                ratesClient, recommendationClient, catalogClient, geocoder)) {
            backend.reset();
        }
        replicas.attempts.clear();
        registry.circuitBreaker("inventory").reset();
        clock.advance(Duration.ofMinutes(1)); // a full rate limiter, and no pending wait from an earlier test
    }

    @AfterEach
    void releaseHeldCalls() throws InterruptedException {
        renderer.release();
        searchBackend.release();
        threads.shutdown();
        assertThat(threads.awaitTermination(30, TimeUnit.SECONDS)).isTrue();
        http.close();
    }

    @Test
    void theBeansAreTheGeneratedSubclasses() {
        assertThat(List.of(shipping, inventory, partners, reports, search, rates, prices, recommendations, catalog))
                .allSatisfy(bean -> assertThat(bean.getClass().getName()).endsWith("$Resilient"));
    }

    @Test
    void retryRetriesIoErrorsAndServerErrorsAsOftenAsTheYamlSays() {
        double retriesBefore = retries();
        carrier.failures.add(new ResourceAccessException("connection reset"));
        carrier.failures.add(new HttpServerErrorException(HttpStatus.SERVICE_UNAVAILABLE));
        carrier.failures.add(new ResourceAccessException("read timed out"));

        assertThat(shipping.quote("p-1")).isEqualTo("quote for p-1");
        assertThat(carrier.calls).as("max-attempts: 4 from features.yml beats the annotation's 3").hasValue(4);
        assertThat(retries() - retriesBefore).as("r4c.retry.retries").isEqualTo(3);
        assertThat(registry.retry("shipping").config().delay()).isEqualTo(Duration.ofMillis(500));
    }

    @Test
    void retryDoesNotRetryAClientError() {
        carrier.failure = new HttpClientErrorException(HttpStatus.NOT_FOUND);

        assertThatThrownBy(() -> shipping.quote("p-2")).isInstanceOf(HttpClientErrorException.class);
        assertThat(carrier.calls).hasValue(1);
    }

    @Test
    void theBreakerOpensAfterTheYamlsMinimumCallsAndClosesAfterItsProbes() throws Exception {
        inventoryClient.failure = new ResourceAccessException("inventory is down");
        for (int i = 0; i < 9; i++) {
            assertThatThrownBy(() -> inventory.stock("sku")).isInstanceOf(ResourceAccessException.class);
        }
        assertThat(registry.circuitBreaker("inventory").state()).isEqualTo(CircuitBreakerState.CLOSED);
        assertThatThrownBy(() -> inventory.stock("sku")).isInstanceOf(ResourceAccessException.class);
        assertThat(registry.circuitBreaker("inventory").state()).as("10 calls, all failed").isEqualTo(CircuitBreakerState.OPEN);

        assertThatThrownBy(() -> inventory.stock("sku")).isInstanceOf(CallNotPermittedException.class);
        assertThat(inventoryClient.calls).as("the open breaker does not call the client").hasValue(10);
        HttpResponse<String> endpoint = get("/actuator/resilience4cata/inventory");
        assertThat(endpoint.statusCode()).isEqualTo(200);
        assertThat(endpoint.body()).contains("\"state\":\"OPEN\"");

        clock.advance(Duration.ofSeconds(30)); // wait-in-open
        inventoryClient.failure = null;
        assertThat(inventory.stock("sku")).isEqualTo(7);
        assertThat(inventory.stock("sku")).isEqualTo(7);
        assertThat(registry.circuitBreaker("inventory").state()).as("two probes succeeded").isEqualTo(CircuitBreakerState.CLOSED);
    }

    @Test
    void theRateLimiterRejectsCallsOverTheYamlsQuota() {
        double rejectedBefore = rejected("ratelimiter", "partner-api");
        for (int i = 0; i < 5; i++) {
            assertThat(partners.lookup("sku-" + i)).isEqualTo("partner offer for sku-" + i);
        }
        assertThatThrownBy(() -> partners.lookup("sku-5")).isInstanceOf(RateLimitExceededException.class);
        assertThat(partnerClient.calls).hasValue(5);
        assertThat(rejected("ratelimiter", "partner-api") - rejectedBefore).isEqualTo(1);

        clock.advance(Duration.ofMillis(200)); // permits are spaced period / permits apart
        assertThat(partners.lookup("sku-6")).isEqualTo("partner offer for sku-6");
    }

    @Test
    void theBulkheadRejectsACallWhileTwoRun() throws Exception {
        renderer.hold();
        Future<String> first = threads.submit(() -> reports.render("a"));
        Future<String> second = threads.submit(() -> reports.render("b"));
        assertThat(renderer.entered.tryAcquire(2, 30, TimeUnit.SECONDS)).isTrue();
        assertThat(registry.bulkhead("reports").concurrentCalls()).isEqualTo(2);

        assertThatThrownBy(() -> reports.render("c")).isInstanceOf(BulkheadFullException.class);
        assertThat(get("/reports/d").statusCode()).as("through ResilienceErrors").isEqualTo(503);

        renderer.release();
        assertThat(first.get(30, TimeUnit.SECONDS)).isEqualTo("report a");
        assertThat(second.get(30, TimeUnit.SECONDS)).isEqualTo("report b");
        assertThat(reports.render("e")).isEqualTo("report e");
    }

    @Test
    void theAdaptiveLimitStartsAtTheYamlsInitialLimit() throws Exception {
        assertThat(registry.adaptiveLimit("search").limit()).isEqualTo(4);
        searchBackend.hold();
        List<Future<List<String>>> held = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            String query = "q" + i;
            held.add(threads.submit(() -> search.search(query)));
        }
        assertThat(searchBackend.entered.tryAcquire(4, 30, TimeUnit.SECONDS)).isTrue();

        assertThatThrownBy(() -> search.search("q4")).isInstanceOf(AdaptiveLimitFullException.class);
        assertThat(get("/actuator/resilience4cata/search").body()).contains("\"limit\":4", "\"concurrentCalls\":4");

        searchBackend.release();
        for (Future<List<String>> call : held) {
            assertThat(call.get(30, TimeUnit.SECONDS)).hasSize(2);
        }
    }

    @Test
    void aSlowRateFallsBackToTheLastKnownOne() {
        assertThat(rates.rate("EUR")).isEqualTo("1.08");

        ratesClient.rate = "1.10";
        ratesClient.latency = Duration.ofSeconds(5); // on the manual clock: the 2 s timeout interrupts it
        assertThat(rates.rate("EUR")).isEqualTo("1.08");
        assertThat(rates.rate("GBP")).isEqualTo("unavailable");
        assertThat(Thread.currentThread().isInterrupted()).isFalse();

        ratesClient.latency = Duration.ZERO;
        ratesClient.failure = new ResourceAccessException("rates are down");
        assertThatThrownBy(() -> rates.rate("EUR")).as("only a timeout falls back").isInstanceOf(ResourceAccessException.class);
    }

    @Test
    void anAsyncRateTimesOutAfterTheYamlsThreeSeconds() throws Exception {
        CompletableFuture<String> rate = rates.rateAsync("EUR");
        clock.advance(Duration.ofSeconds(2));
        assertThat(rate).as("3s from features.yml, not the annotation's 2s").isNotDone();

        clock.advance(Duration.ofSeconds(1));
        assertThatThrownBy(() -> rate.get(30, TimeUnit.SECONDS)).isInstanceOf(ExecutionException.class)
                .hasCauseInstanceOf(CallTimeoutException.class);
        awaitUntil(() -> ratesClient.pending.get(0).isCancelled());
    }

    @Test
    void aSlowPriceIsHedgedAfterTheYamlsDelay() throws Exception {
        CompletableFuture<String> price = prices.price("sku");
        assertThat(replicas.attempts).hasSize(1);

        clock.advance(Duration.ofMillis(50));
        assertThat(replicas.attempts).as("80ms from features.yml, not the annotation's 50ms").hasSize(1);
        clock.advance(Duration.ofMillis(30));
        awaitUntil(() -> replicas.attempts.size() == 2);

        replicas.attempts.get(1).complete("9.99 from the second replica");
        assertThat(price.get(30, TimeUnit.SECONDS)).isEqualTo("9.99 from the second replica");
        awaitUntil(() -> replicas.attempts.get(0).isCancelled());
    }

    @Test
    void theFallbackAnswersWithPopularItemsButLetsClientErrorsThrough() {
        assertThat(recommendations.forUser("ana")).containsExactly("lamp for ana", "desk for ana");

        recommendationClient.failure = new ResourceAccessException("recommendations are down");
        assertThat(recommendations.forUser("ana")).containsExactly("bestseller-1", "bestseller-2", "bestseller-3");

        recommendationClient.failure = new HttpClientErrorException(HttpStatus.BAD_REQUEST);
        assertThatThrownBy(() -> recommendations.forUser("ana")).isInstanceOf(HttpClientErrorException.class);
    }

    @Test
    void theStackRetriesInsideTheBreakerAndFallsBack() {
        assertThat(registry.retry("catalog").config().maxAttempts()).isEqualTo(4);
        assertThat(registry.circuitBreaker("catalog").config().failureRateThreshold()).isEqualTo(25f);
        assertThat(registry.bulkhead("catalog").config().maxConcurrent()).isEqualTo(50);
        CircuitBreakerSnapshot before = registry.circuitBreaker("catalog").snapshot();

        assertThat(catalog.product("p-1")).isEqualTo("product p-1");
        catalogClient.failure = new ResourceAccessException("catalog is down");
        assertThat(catalog.product("p-1")).as("the last known product").isEqualTo("product p-1");
        assertThat(catalogClient.calls).as("one call, then four attempts").hasValue(5);

        CircuitBreakerSnapshot after = registry.circuitBreaker("catalog").snapshot();
        assertThat(after.bufferedCalls() - before.bufferedCalls()).as("one per operation, not per attempt").isEqualTo(2);
        assertThat(after.failedCalls() - before.failedCalls()).isEqualTo(1);
    }

    @Test
    void thePipelineProtectsTheThirdPartyClient() throws Exception {
        geocoder.failures.add(new IllegalStateException("geocoder busy"));
        geocoder.failures.add(new IllegalStateException("geocoder busy"));
        assertThat(geocoding.city("10115")).isEqualTo("Berlin");
        assertThat(geocoder.calls).hasValue(3);

        geocoder.failure = new IllegalStateException("geocoder down");
        assertThat(geocoding.city("10115")).isEqualTo("unknown");
        assertThat(geocoder.calls).hasValue(6);
        assertThat(get("/actuator/resilience4cata/geocoder").body()).as("the pipeline's instances are the registry's")
                .contains("\"id\":\"geocoder\"");
    }

    @Test
    void rejectionsAndTimeoutsBecomeHttpStatuses() throws Exception {
        for (int i = 0; i < 5; i++) {
            assertThat(get("/partners/sku-" + i).statusCode()).isEqualTo(200);
        }
        HttpResponse<String> limited = get("/partners/sku-5");
        assertThat(limited.statusCode()).isEqualTo(429);
        assertThat(limited.headers().firstValue("Retry-After")).hasValue("1");
        assertThat(limited.body()).contains("partner-api");

        registry.circuitBreaker("inventory").forceOpen();
        assertThat(get("/stock/sku").statusCode()).isEqualTo(503);
        registry.circuitBreaker("inventory").reset();
        assertThat(get("/stock/sku").body()).isEqualTo("7");

        int timers = clock.pendingTasks();
        CompletableFuture<HttpResponse<String>> slow = http.sendAsync(request("/rates/EUR"),
                HttpResponse.BodyHandlers.ofString());
        awaitUntil(() -> clock.pendingTasks() > timers); // the timeout's deadline is on the clock
        clock.advance(Duration.ofSeconds(3));
        assertThat(slow.get(30, TimeUnit.SECONDS).statusCode()).isEqualTo(504);
    }

    private double retries() {
        var counter = meters.find("r4c.retry.retries").tag("name", "shipping").counter();
        return counter == null ? 0 : counter.count();
    }

    private double rejected(String kind, String name) {
        var counter = meters.find("r4c.calls.rejected").tag("kind", kind).tag("name", name).counter();
        return counter == null ? 0 : counter.count();
    }

    private HttpRequest request(String path) {
        return HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).timeout(Duration.ofSeconds(30)).build();
    }

    private HttpResponse<String> get(String path) throws Exception {
        return http.send(request(path), HttpResponse.BodyHandlers.ofString());
    }

    /** Waits, at most 30 s, for something another thread does; nothing is asserted on how long it takes. */
    private static void awaitUntil(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (!condition.getAsBoolean()) {
            assertThat(System.nanoTime() - deadline).as("condition not met in 30 s").isNegative();
            Thread.sleep(5);
        }
    }
}
