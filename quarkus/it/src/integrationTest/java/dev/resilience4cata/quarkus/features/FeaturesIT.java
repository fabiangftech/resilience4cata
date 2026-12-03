package dev.resilience4cata.quarkus.features;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import io.quarkus.test.junit.QuarkusIntegrationTest;
import io.restassured.RestAssured;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The guide's features that depend on time, against the packaged application (the jar with {@code quarkusIntTest},
 * the native image with {@code testNative}), which has no {@code ManualClock}: the timeout's watchdog interrupts a
 * worker thread, the async timeout's timer fails a stage on the event loop, and a hedge starts on a virtual thread,
 * all on the system clock. {@code FeaturesTest} checks the exact delays on a {@code ManualClock}; here the tests
 * assert only outcomes (statuses, bodies, call counts), never how long a call took, so a slow runner cannot fail
 * them. The bulkhead is checked here too, since its rejection does not depend on time: the calls in it are held by
 * {@link PartnerApi} until the test releases them.
 */
@QuarkusIntegrationTest
class FeaturesIT {

    private static final Duration WAIT = Duration.ofSeconds(20);

    private final HttpClient http = HttpClient.newHttpClient();

    @BeforeEach
    void reset() {
        given().post("/features/partner/reset").then().statusCode(200);
    }

    @AfterEach
    void resetAndClose() {
        try {
            given().post("/features/partner/reset").then().statusCode(200);
        } finally {
            http.close();
        }
    }

    @Test
    void syncTimeoutInterruptsTheWorkerThreadAndFallsBack() {
        given().post("/features/partner/hold").then().statusCode(200);
        given().get("/features/forecast/paris").then().statusCode(200).body(equalTo("paris: no forecast right now"));
        assertThat(held()).as("the held call was interrupted").isZero();
    }

    @Test
    void asyncTimeoutFailsTheStageWith504() {
        given().post("/features/partner/unanswered/1").then().statusCode(200);
        given().get("/features/forecast/paris/week").then().statusCode(504).body(equalTo("timed out"));
    }

    @Test
    void hedgeAnswersWhenTheFirstAttemptDoesNot() {
        given().post("/features/partner/unanswered/1").then().statusCode(200);
        given().get("/features/products/sku-1").then().statusCode(200).body(equalTo("/products/sku-1"));
        assertThat(calls()).isEqualTo(2);
    }

    @Test
    void fullBulkheadAnswers503() throws Exception {
        given().post("/features/partner/hold").then().statusCode(200);
        CompletableFuture<HttpResponse<String>> first = send("/features/reports/1");
        CompletableFuture<HttpResponse<String>> second = send("/features/reports/2");
        awaitHeld(2);

        given().get("/features/reports/3").then().statusCode(503).body(equalTo("temporarily unavailable"));

        given().post("/features/partner/release").then().statusCode(200);
        assertThat(first.get(WAIT.toSeconds(), TimeUnit.SECONDS).statusCode()).isEqualTo(200);
        assertThat(second.get(WAIT.toSeconds(), TimeUnit.SECONDS).statusCode()).isEqualTo(200);
    }

    @Test
    void pipelineRetriesALambda() {
        given().post("/features/partner/fail/2").then().statusCode(200);
        given().get("/features/taxes/fr").then().statusCode(200).body(equalTo("/taxes/fr"));
        assertThat(calls()).isEqualTo(3);
    }

    private CompletableFuture<HttpResponse<String>> send(String path) {
        return http.sendAsync(HttpRequest.newBuilder(URI.create("http://localhost:" + RestAssured.port + path))
                .timeout(WAIT).build(), HttpResponse.BodyHandlers.ofString());
    }

    /** Waits for requests to arrive: the time they take, never a sleep to assert on. */
    private static void awaitHeld(int count) throws InterruptedException {
        long deadline = System.nanoTime() + WAIT.toNanos();
        while (held() != count) {
            assertThat(System.nanoTime()).as("%d held calls", count).isLessThan(deadline);
            Thread.sleep(5);
        }
    }

    private static int held() {
        return Integer.parseInt(given().get("/features/partner/held").then().statusCode(200).extract().asString());
    }

    private static int calls() {
        return Integer.parseInt(given().get("/features/partner/calls").then().statusCode(200).extract().asString());
    }
}
