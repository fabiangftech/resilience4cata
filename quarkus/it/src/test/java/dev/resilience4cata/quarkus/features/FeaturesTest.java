package dev.resilience4cata.quarkus.features;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import dev.resilience4cata.CircuitBreakerState;
import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.testkit.ManualClock;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.RestAssured;
import jakarta.inject.Inject;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Every feature of the guide's "Every feature, the Quarkus way" section, over HTTP, as the text describes it.
 *
 * <p>A {@code @QuarkusTest}: this application has the test sources' {@code ManualClock} bean (TestClock), which
 * becomes the registry's clock. That is what makes every feature deterministic here: retry pauses take no time, a
 * breaker stays open until the test advances the clock past {@code waitInOpen}, a rate limiter's period never ends
 * on its own, an adaptive limit's window never closes, and a timeout or a hedge fires exactly when the test
 * advances the clock past its delay, never because the machine was slow. Calls that must be in flight together
 * (bulkhead, adaptive limit, timeouts, hedge) are sent asynchronously and wait in {@link PartnerApi}, which the test
 * releases: the only waiting is for a request to arrive, never a sleep to assert on. {@code FeaturesIT} runs the
 * timing features again on the system clock, against the packaged application.
 */
@QuarkusTest
class FeaturesTest {

    private static final Duration WAIT = Duration.ofSeconds(20);

    @Inject
    PartnerApi partner;

    @Inject
    ManualClock clock;

    @Inject
    ResilienceRegistry registry;

    private final HttpClient http = HttpClient.newHttpClient();

    @BeforeEach
    void reset() {
        partner.reset();
    }

    @AfterEach
    void closeBreakers() {
        partner.reset();
        // the breakers this class opens, once their beans exist (an @ApplicationScoped bean is created when first used)
        registry.snapshot().circuitBreakers().stream().map(b -> b.id()).filter(id -> id.startsWith("feature-"))
                .forEach(id -> registry.circuitBreaker(id).reset());
        http.close();
    }

    @Test
    void retryTakesItsAttemptsFromTheProperties() {
        partner.fail(3); // the annotation's 3 attempts would give up; application.properties allows 4
        given().get("/features/rates/eur").then().statusCode(200).body(equalTo("/rates/eur"));
        assertThat(partner.calls()).isEqualTo(4);
    }

    @Test
    void retryGivesUpAfterItsAttemptsWithTheLastFailure() {
        partner.fail(10);
        given().get("/features/rates/eur").then().statusCode(500); // IllegalStateException: no mapper
        assertThat(partner.calls()).isEqualTo(4);
    }

    @Test
    void circuitBreakerOpensAnswers503AndShowsInTheReadinessCheck() {
        partner.fail(5);
        for (int i = 0; i < 5; i++) {
            given().get("/features/shipping/75001").then().statusCode(500);
        }
        given().get("/features/shipping/75001").then().statusCode(503).body(equalTo("temporarily unavailable"));
        assertThat(partner.calls()).as("an open breaker does not call").isEqualTo(5);

        given().get("/q/health/ready").then().statusCode(200)
                .body("checks.find { it.name == 'resilience4cata' }.status", equalTo("UP"))
                .body("checks.find { it.name == 'resilience4cata' }.data.'feature-shipping'", equalTo("OPEN"));
        assertThat(given().get("/q/metrics").then().statusCode(200).extract().asString()).contains("feature-shipping");

        clock.advance(Duration.ofSeconds(30)); // waitInOpen: the next call is a probe
        given().get("/features/shipping/75001").then().statusCode(200).body(equalTo("/shipping/75001"));
        assertThat(registry.circuitBreaker("feature-shipping").state()).isEqualTo(CircuitBreakerState.HALF_OPEN);
    }

    @Test
    void rateLimiterAnswers429UntilTheNextPeriod() {
        // what earlier calls left of the current period, then none
        clock.advance(Duration.ofSeconds(1));
        for (int i = 0; i < 5; i++) {
            given().post("/features/sms/555").then().statusCode(200);
        }
        given().post("/features/sms/555").then().statusCode(429).header("Retry-After", "1");
        assertThat(partner.calls()).isEqualTo(5);

        clock.advance(Duration.ofSeconds(1));
        given().post("/features/sms/555").then().statusCode(200);
    }

    @Test
    void fullBulkheadAnswers503() throws Exception {
        partner.hold();
        CompletableFuture<HttpResponse<String>> first = send("/features/reports/1");
        CompletableFuture<HttpResponse<String>> second = send("/features/reports/2");
        await(() -> partner.held() == 2, "two reports in the bulkhead");

        given().get("/features/reports/3").then().statusCode(503);
        assertThat(partner.calls()).isEqualTo(2);

        partner.release();
        assertThat(body(first)).isEqualTo("/reports/1");
        assertThat(body(second)).isEqualTo("/reports/2");
        given().get("/features/reports/4").then().statusCode(200);
    }

    @Test
    void fullAdaptiveLimitAnswers503() throws Exception {
        partner.hold(); // the %test profile pins the limit at 2
        CompletableFuture<HttpResponse<String>> first = send("/features/search/a");
        CompletableFuture<HttpResponse<String>> second = send("/features/search/b");
        await(() -> partner.held() == 2, "two searches in flight");

        given().get("/features/search/c").then().statusCode(503);

        partner.release();
        assertThat(body(first)).isEqualTo("/search/a");
        assertThat(body(second)).isEqualTo("/search/b");
        given().get("/features/search/d").then().statusCode(200);
    }

    @Test
    void syncTimeoutInterruptsTheCallAndFallsBack() throws Exception {
        partner.hold();
        CompletableFuture<HttpResponse<String>> today = send("/features/forecast/paris");
        await(() -> partner.held() == 1, "the forecast call in flight");

        clock.advance(Duration.ofMillis(1999));
        assertThat(partner.held()).as("not timed out yet").isEqualTo(1);
        clock.advance(Duration.ofMillis(1));

        HttpResponse<String> response = today.get(WAIT.toSeconds(), TimeUnit.SECONDS);
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).isEqualTo("paris: no forecast right now");
        assertThat(partner.held()).as("the worker thread was interrupted").isZero();
    }

    @Test
    void syncFallbackForTimeoutsOnlyLetsOtherFailuresThrough() {
        partner.fail(1);
        given().get("/features/forecast/paris").then().statusCode(500);
    }

    @Test
    void asyncTimeoutFailsTheStageWith504() throws Exception {
        partner.leaveUnanswered(1);
        int pending = clock.pendingTasks();
        CompletableFuture<HttpResponse<String>> week = send("/features/forecast/paris/week");
        await(() -> partner.calls() == 1 && clock.pendingTasks() > pending, "the deadline scheduled");

        clock.advance(Duration.ofSeconds(2));

        HttpResponse<String> response = week.get(WAIT.toSeconds(), TimeUnit.SECONDS);
        assertThat(response.statusCode()).isEqualTo(504);
        assertThat(response.body()).isEqualTo("timed out");
    }

    @Test
    void hedgeStartsASecondAttemptAfterItsDelay() throws Exception {
        partner.leaveUnanswered(1); // the first attempt never answers
        int pending = clock.pendingTasks();
        CompletableFuture<HttpResponse<String>> product = send("/features/products/sku-1");
        await(() -> partner.calls() == 1 && clock.pendingTasks() > pending, "the hedge scheduled");

        clock.advance(Duration.ofMillis(99));
        assertThat(partner.calls()).as("no hedge before the delay").isEqualTo(1);
        clock.advance(Duration.ofMillis(1));

        assertThat(body(product)).isEqualTo("/products/sku-1");
        assertThat(partner.calls()).isEqualTo(2);
    }

    @Test
    void fallbackAnswersInsteadOfTheFailure() {
        partner.fail(1);
        given().get("/features/recommendations/ann").then().statusCode(200).body(equalTo("best-sellers"));
        given().get("/features/recommendations/ann").then().statusCode(200).body(equalTo("/recommendations/ann"));
    }

    @Test
    void combinedPoliciesRecordEveryAttemptInTheBreakerAndFallBackWhenAllFail() {
        partner.fail(2);
        given().get("/features/stock/sku-1").then().statusCode(200).body(equalTo("/stock/sku-1"));
        assertThat(partner.calls()).isEqualTo(3);

        partner.fail(3);
        given().get("/features/stock/sku-1").then().statusCode(200).body(equalTo("sku-1: unknown"));
        assertThat(partner.calls()).isEqualTo(6);
        // the breaker is inside the retry: it saw every attempt, the 5 failed and the 1 successful one
        assertThat(registry.circuitBreaker("feature-inventory").snapshot().failedCalls()).isEqualTo(5);
    }

    @Test
    void policyOrderPutsOneTimeoutAroundEveryAttempt() {
        partner.fail(10);
        // attempt 1, a 1 s pause, attempt 2, a 2 s pause: the clock passes 2 s during the second pause
        given().post("/features/reservations/sku-1").then().statusCode(504);
        assertThat(partner.calls()).isEqualTo(2);
    }

    @Test
    void pipelineRetriesALambdaWithTheExtensionsRegistry() {
        partner.fail(2);
        given().get("/features/taxes/fr").then().statusCode(200).body(equalTo("/taxes/fr"));
        assertThat(partner.calls()).isEqualTo(3);

        partner.fail(10);
        given().get("/features/taxes/fr").then().statusCode(200).body(equalTo("standard rate"));
        assertThat(registry.snapshot().retries()).extracting(r -> r.id()).contains("feature-taxes");
    }

    @Test
    void combinedRetryRetriesAnAttemptThatTimedOut() throws Exception {
        partner.hold();
        CompletableFuture<HttpResponse<String>> quote = send("/features/fx/eur-usd");
        await(() -> partner.held() == 1, "the first attempt in flight");

        clock.advance(Duration.ofSeconds(1)); // the first attempt's timeout
        await(() -> partner.calls() == 2 && partner.held() == 1, "the second attempt in flight");
        partner.release();

        assertThat(body(quote)).isEqualTo("/fx/eur-usd");
        assertThat(partner.calls()).isEqualTo(2);
    }

    @Test
    void combinedCircuitBreakerFallsBackOnlyWhileOpen() {
        partner.fail(5);
        for (int i = 0; i < 5; i++) {
            given().get("/features/delivery/75001").then().statusCode(500); // failures still reach the caller
        }
        given().get("/features/delivery/75001").then().statusCode(200).body(equalTo("75001: 3 to 5 days"));
        assertThat(partner.calls()).as("an open breaker does not call").isEqualTo(5);
    }

    @Test
    void combinedRateLimiterQueuesOverTheQuotaAndAnOpenBreakerSpendsNoPermits() {
        clock.advance(Duration.ofSeconds(1)); // a full period: 2 permits
        given().post("/features/push/d1").then().statusCode(200).body(equalTo("/push/d1")); // permit 1
        registry.circuitBreaker("feature-push").forceOpen();
        given().post("/features/push/d2").then().statusCode(503); // rejected before the limiter: no permit spent
        registry.circuitBreaker("feature-push").reset();

        given().post("/features/push/d2").then().statusCode(200).body(equalTo("/push/d2")); // permit 2
        given().post("/features/push/d3").then().statusCode(200).body(equalTo("d3: queued"));
        assertThat(partner.calls()).isEqualTo(2);
    }

    @Test
    void combinedBulkheadFreesTheSlotWhenTheTimeoutFires() throws Exception {
        partner.hold();
        CompletableFuture<HttpResponse<String>> first = send("/features/exports/1", "POST");
        await(() -> partner.held() == 1, "the first export in the bulkhead");

        given().post("/features/exports/2").then().statusCode(503); // one at a time
        assertThat(partner.calls()).isEqualTo(1);

        clock.advance(Duration.ofSeconds(5));
        assertThat(first.get(WAIT.toSeconds(), TimeUnit.SECONDS).statusCode()).isEqualTo(504);
        partner.release();
        given().post("/features/exports/3").then().statusCode(200).body(equalTo("/exports/3"));
    }

    @Test
    void combinedAdaptiveLimitRetriesFailuresButNotRejections() throws Exception {
        partner.fail(2);
        given().get("/features/geo/main-st").then().statusCode(200).body(equalTo("/geo/main-st"));
        assertThat(partner.calls()).isEqualTo(3);

        partner.reset();
        partner.hold(); // the %test profile pins this limit at 1
        CompletableFuture<HttpResponse<String>> first = send("/features/geo/a");
        await(() -> partner.held() == 1, "one lookup in flight");
        given().get("/features/geo/b").then().statusCode(503); // rejected, and not retried
        assertThat(partner.calls()).isEqualTo(1);
        partner.release();
        assertThat(body(first)).isEqualTo("/geo/a");
    }

    @Test
    void combinedTimeoutEndsTheCallWhileFailuresAreRetried() throws Exception {
        partner.fail(2);
        given().get("/features/tracking/p-1").then().statusCode(200).body(equalTo("/tracking/p-1"));
        assertThat(partner.calls()).isEqualTo(3);

        partner.reset();
        partner.hold();
        CompletableFuture<HttpResponse<String>> track = send("/features/tracking/p-2");
        await(() -> partner.held() == 1, "the tracking call in flight");
        clock.advance(Duration.ofSeconds(2));
        HttpResponse<String> response = track.get(WAIT.toSeconds(), TimeUnit.SECONDS);
        assertThat(response.statusCode()).isEqualTo(504);
        assertThat(partner.calls()).as("a timeout is not retried").isEqualTo(1);
    }

    @Test
    void combinedHedgeTimesOutEachAttemptThenFallsBack() throws Exception {
        partner.leaveUnanswered(2); // neither attempt answers
        int pending = clock.pendingTasks();
        CompletableFuture<HttpResponse<String>> price = send("/features/prices/sku-1");
        await(() -> partner.calls() == 1 && clock.pendingTasks() > pending, "the hedge scheduled");

        clock.advance(Duration.ofMillis(100));
        await(() -> partner.calls() == 2, "the second attempt");
        clock.advance(Duration.ofSeconds(1)); // both attempts' timeouts

        assertThat(body(price)).isEqualTo("sku-1: list price");
    }

    @Test
    void combinedFallbackAnswersOnlyAfterTheLastAttempt() {
        partner.fail(1);
        given().get("/features/reviews/sku-1").then().statusCode(200).body(equalTo("/reviews/sku-1"));
        assertThat(partner.calls()).isEqualTo(2);

        partner.reset();
        partner.fail(2);
        given().get("/features/reviews/sku-1").then().statusCode(200).body(equalTo("sku-1: no reviews yet"));
        assertThat(partner.calls()).isEqualTo(2);
    }

    private CompletableFuture<HttpResponse<String>> send(String path, String method) {
        return http.sendAsync(HttpRequest.newBuilder(URI.create("http://localhost:" + RestAssured.port + path))
                .timeout(WAIT).method(method, HttpRequest.BodyPublishers.noBody()).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private CompletableFuture<HttpResponse<String>> send(String path) {
        return http.sendAsync(HttpRequest.newBuilder(URI.create("http://localhost:" + RestAssured.port + path))
                .timeout(WAIT).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String body(CompletableFuture<HttpResponse<String>> response) throws Exception {
        HttpResponse<String> done = response.get(WAIT.toSeconds(), TimeUnit.SECONDS);
        assertThat(done.statusCode()).as(done.body()).isEqualTo(200);
        return done.body();
    }

    /** Waits for a request to arrive: the time it takes, never a sleep to assert on. */
    private static void await(BooleanSupplier condition, String what) throws InterruptedException {
        long deadline = System.nanoTime() + WAIT.toNanos();
        while (!condition.getAsBoolean()) {
            assertThat(System.nanoTime()).as(what).isLessThan(deadline);
            Thread.sleep(5);
        }
    }
}
