package dev.resilience4cata.micronaut.features;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.resilience4cata.AdaptiveLimitFullException;
import dev.resilience4cata.CallNotPermittedException;
import dev.resilience4cata.CallTimeoutException;
import dev.resilience4cata.CircuitBreakerState;
import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.testkit.ManualClock;
import io.micrometer.core.instrument.MeterRegistry;
import io.micronaut.runtime.server.EmbeddedServer;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Runs the code of the Micronaut guide's "Every feature, the Micronaut way" section, in the {@code features}
 * environment ({@code application-features.yml}), on a {@link ManualClock} and over the embedded server for the HTTP
 * statuses. Held calls are released by latches, so nothing depends on timing.
 */
@MicronautTest(environments = "features")
class MicronautFeaturesTest {

    private static HttpClient http;

    @Inject
    EmbeddedServer server;

    @Inject
    ResilienceRegistry registry;

    @Inject
    ManualClock clock;

    @Inject
    RemoteApi remote;

    @Inject
    MeterRegistry meters;

    @Inject
    CatalogService catalog;

    @Inject
    PaymentGateway payments;

    @Inject
    SearchClient search;

    @Inject
    PricingService pricing;

    @Inject
    QuoteService quotes;

    @Inject
    RecommendationService recommendations;

    @Inject
    ShippingService shipping;

    @Inject
    ExchangeRates rates;

    @BeforeAll
    static void client() {
        http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
    }

    @AfterAll
    static void closeClient() {
        http.close();
    }

    @BeforeEach
    void reset() {
        remote.reset();
        registry.circuitBreaker("payments").reset();
    }

    private HttpRequest request(String path) {
        return HttpRequest.newBuilder(server.getURI().resolve(path)).timeout(Duration.ofSeconds(20)).build();
    }

    private HttpResponse<String> get(String path) throws IOException, InterruptedException {
        return http.send(request(path), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void retryTakesItsAttemptsFromTheYamlAndRetriesCallsOnThis() {
        assertThat(catalog.getClass().getSimpleName()).isEqualTo("CatalogService$Resilient");
        remote.fail(3);
        assertThat(catalog.product("a")).isEqualTo("/products/a ok");
        assertThat(remote.calls()).as("instances.catalog.retry.max-attempts: 4").isEqualTo(4);

        remote.reset();
        remote.fail(1);
        assertThat(catalog.products("a", "b")).isEqualTo("/products/a ok, /products/b ok");
        assertThat(remote.calls()).isEqualTo(3);

        remote.reset();
        remote.fail(10);
        assertThatThrownBy(() -> catalog.product("a")).isInstanceOf(UncheckedIOException.class);
        assertThat(remote.calls()).isEqualTo(4);
        assertThat(registry.snapshot().retries()).anySatisfy(retry -> {
            assertThat(retry.id()).isEqualTo("catalog");
            assertThat(retry.config().delay()).isEqualTo(Duration.ofMillis(100));
        });
    }

    @Test
    void theBreakerOpensShowsInTheEndpointAndAnswers503() throws Exception {
        assertThat(payments.getClass().getSimpleName()).isEqualTo("PaymentGateway$Resilient");
        remote.fail(100);
        for (int i = 0; i < 5; i++) {
            assertThatThrownBy(() -> payments.charge("o-1")).isInstanceOf(UncheckedIOException.class);
        }
        assertThat(registry.circuitBreaker("payments").state()).isEqualTo(CircuitBreakerState.OPEN);
        assertThatThrownBy(() -> payments.charge("o-1")).isInstanceOf(CallNotPermittedException.class);
        assertThat(remote.calls()).as("rejected without calling the provider").isEqualTo(5);

        assertThat(get("/resilience4cata/payments").body()).contains("\"state\":\"OPEN\"");
        HttpResponse<String> charge = get("/shop/orders/o-2/charge");
        assertThat(charge.statusCode()).isEqualTo(503);
        assertThat(charge.body()).contains("payments");
        assertThat(meters.find("r4c.calls.rejected").tag("kind", "circuitbreaker").tag("name", "payments").counter()
                .count()).isEqualTo(2.0);
    }

    @Test
    void theRateLimiterAnswers429OverItsQuota() throws Exception {
        clock.advance(Duration.ofSeconds(1)); // a fresh period, whatever the other tests took
        for (int i = 0; i < 5; i++) {
            assertThat(get("/shop/geocode/main-street-" + i).statusCode()).isEqualTo(200);
        }
        assertThat(get("/shop/geocode/main-street-5").statusCode()).isEqualTo(429);
        assertThat(remote.calls()).isEqualTo(5);

        clock.advance(Duration.ofSeconds(1));
        assertThat(get("/shop/geocode/main-street-6").statusCode()).as("the next period").isEqualTo(200);
    }

    @Test
    void aFullBulkheadAnswers503() throws Exception {
        remote.hold();
        List<CompletableFuture<HttpResponse<String>>> held = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            held.add(http.sendAsync(request("/shop/reports/r-" + i), HttpResponse.BodyHandlers.ofString()));
        }
        assertThat(remote.awaitHeld(2)).as("both renders started").isTrue();
        assertThat(registry.bulkhead("reports").concurrentCalls()).isEqualTo(2);

        assertThat(get("/shop/reports/r-2").statusCode()).isEqualTo(503);
        remote.release();
        for (CompletableFuture<HttpResponse<String>> response : held) {
            assertThat(response.get(20, TimeUnit.SECONDS).statusCode()).isEqualTo(200);
        }
        assertThat(remote.calls()).isEqualTo(2);
    }

    @Test
    void aFullAdaptiveLimitRejectsAtOnce() {
        assertThat(search.getClass().getSimpleName()).isEqualTo("SearchClient$Resilient");
        remote.leavePending(10);
        List<CompletableFuture<String>> running = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            running.add(search.search("q" + i));
        }
        assertThat(search.search("q10")).failsWithin(Duration.ZERO).withThrowableThat()
                .withCauseInstanceOf(AdaptiveLimitFullException.class);
        assertThat(remote.calls()).isEqualTo(10);

        remote.pending().forEach(future -> future.complete("found"));
        assertThat(running).allSatisfy(future -> assertThat(future).isCompletedWithValue("found"));
        assertThat(registry.adaptiveLimit("search").snapshot().concurrentCalls()).isZero();
    }

    @Test
    void aSyncTimeoutInterruptsTheCallAndFallsBack() {
        assertThat(pricing.getClass().getSimpleName()).isEqualTo("PricingService$Resilient");
        remote.delay(Duration.ofSeconds(5));
        assertThat(pricing.price("a")).isEqualTo("list price of a");
        assertThat(Thread.currentThread().isInterrupted()).isFalse();
    }

    @Test
    void anAsyncTimeoutFailsTheFutureAndCancelsTheCall() {
        remote.leavePending(1);
        CompletableFuture<String> price = pricing.priceAsync("a");
        assertThat(price).isNotDone();
        clock.advance(Duration.ofSeconds(2));
        assertThat(price).failsWithin(Duration.ZERO).withThrowableThat()
                .withCauseInstanceOf(CallTimeoutException.class);
        assertThat(remote.pending().get(0)).isCancelled();
    }

    @Test
    void aHedgeAnswersFromTheSecondAttempt() {
        remote.leavePending(1);
        CompletableFuture<String> quote = quotes.quote("a");
        assertThat(quote).isNotDone();
        clock.advance(Duration.ofMillis(100)); // the hedge starts on this thread, and its attempt answers at once
        assertThat(quote).isCompletedWithValue("/quotes/a ok");
        assertThat(remote.calls()).isEqualTo(2);
        assertThat(remote.pending().get(0)).as("the slow attempt, cancelled").isCancelled();
    }

    @Test
    void theFallbackAnswersWithAnotherBeanButNotForABadRequest() {
        remote.fail(10);
        assertThat(recommendations.forCustomer("c-1")).containsExactly("sku-1", "sku-2", "sku-3");
        assertThat(remote.calls()).isEqualTo(2);

        assertThatThrownBy(() -> recommendations.forCustomer(" ")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theStackRetriesThenFallsBack() {
        remote.fail(10);
        assertThat(shipping.rate("p-1")).isEqualTo("flat rate for p-1");
        assertThat(remote.calls()).isEqualTo(3);
    }

    @Test
    void policyOrderPutsOneDeadlineAroundTheRetries() throws Exception {
        remote.fail(100);
        long start = clock.read();
        assertThatThrownBy(() -> shipping.tracking("p-1")).isInstanceOf(CallTimeoutException.class);
        assertThat(remote.calls()).as("attempts at 0, 0.5 and 1.5 s; the pause to 3.5 s is cut at 2 s")
                .isEqualTo(3);
        assertThat(Duration.ofNanos(clock.read() - start)).isGreaterThanOrEqualTo(Duration.ofSeconds(2));

        assertThat(get("/shop/parcels/p-2/tracking").statusCode()).isEqualTo(504);
    }

    @Test
    void aPipelineProtectsACallThatCannotBeAnnotated() throws IOException {
        remote.fail(4);
        assertThat(rates.rate("EUR", "USD")).isEqualTo(new BigDecimal("1.08"));
        assertThat(remote.calls()).as("instances.exchange-rates.retry.max-attempts: 5").isEqualTo(5);
        assertThat(registry.circuitBreaker("exchange-rates").config().failureRateThreshold())
                .isEqualTo(25.0);

        remote.reset();
        remote.fail(10);
        assertThatThrownBy(() -> rates.rate("EUR", "USD")).isInstanceOf(IOException.class);
    }
}
