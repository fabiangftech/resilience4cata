package dev.resilience4cata.quarkus.deadlines;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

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
 * The Quarkus guide's request deadline: {@link RequestDeadlineInterceptor} opens a deadline from the caller's
 * {@code X-Request-Timeout} header around each method of {@link QuoteResource}, on the thread that runs it, and the
 * annotated {@link QuoteService} that the resource calls honors it, also in the attempts an asynchronous retry starts
 * on another thread. The registry runs on the test's {@link ManualClock} and the deadline on the system clock, but
 * nothing waits for a deadline to pass: a request with no time left is rejected before the call, and a retry whose
 * delay is longer than the whole deadline gives up at once.
 */
@QuarkusTest
class RequestDeadlineTest {

    private static final Duration WAIT = Duration.ofSeconds(20);

    @Inject
    QuoteBackend backend;

    @Inject
    ManualClock clock;

    private final HttpClient http = HttpClient.newHttpClient();

    @BeforeEach
    void freshBackend() {
        backend.reset();
    }

    @AfterEach
    void close() {
        backend.reset();
        http.close();
    }

    @Test
    void theAnnotatedBeanSeesTheRequestsDeadline() {
        given().header("X-Request-Timeout", "800").get("/deadline-quotes/sku-1")
                .then().statusCode(200).body(equalTo("quote for sku-1"));

        assertThat(backend.seen()).singleElement().satisfies(left -> assertThat(left).hasValueSatisfying(
                remaining -> assertThat(remaining).isPositive().isLessThanOrEqualTo(Duration.ofMillis(800))));
    }

    @Test
    void withoutTheHeaderTheInterceptorAllowsTwoSeconds() {
        given().get("/deadline-quotes/sku-1").then().statusCode(200);

        assertThat(backend.seen()).singleElement().satisfies(left -> assertThat(left).hasValueSatisfying(
                remaining -> assertThat(remaining).isPositive().isLessThanOrEqualTo(Duration.ofSeconds(2))));
    }

    @Test
    void aRequestWithNoTimeLeftIsRejectedWithoutCallingTheService() {
        given().header("X-Request-Timeout", "0").get("/deadline-quotes/sku-1")
                .then().statusCode(504).body(equalTo("out of time"));

        assertThat(backend.seen()).as("the timeout rejects the call before the method").isEmpty();
    }

    @Test
    void theRetryStartsNoAttemptTheDeadlineWouldCut() {
        backend.fail(10);

        given().header("X-Request-Timeout", "500").get("/deadline-quotes/sku-1")
                .then().statusCode(500); // the last failure, unmapped

        assertThat(backend.seen()).as("a delay of 1s does not fit in 500ms: no second attempt").hasSize(1);
    }

    @Test
    void theNextAttemptsOfAnAsynchronousRetryKeepTheDeadline() throws Exception {
        backend.fail(1);
        int pending = clock.pendingTasks();
        HttpRequest request = HttpRequest.newBuilder(
                        URI.create("http://localhost:" + RestAssured.port + "/deadline-quotes/sku-1/async"))
                .header("X-Request-Timeout", "30000").timeout(WAIT).build();
        CompletableFuture<HttpResponse<String>> response = http.sendAsync(request, HttpResponse.BodyHandlers.ofString());
        await(() -> backend.seen().size() == 1 && clock.pendingTasks() > pending, "the retry's delay scheduled");

        clock.advance(Duration.ofMillis(10)); // the delay: the second attempt starts on another thread

        assertThat(response.get(WAIT.toSeconds(), TimeUnit.SECONDS).statusCode()).isEqualTo(200);
        assertThat(backend.seen()).as("the second attempt starts after the resource method has returned")
                .hasSize(2).allSatisfy(left -> assertThat(left).hasValueSatisfying(
                        remaining -> assertThat(remaining).isLessThanOrEqualTo(Duration.ofSeconds(30))));
    }

    private static void await(BooleanSupplier condition, String what) throws InterruptedException {
        long deadline = System.nanoTime() + WAIT.toNanos();
        while (!condition.getAsBoolean()) {
            assertThat(System.nanoTime()).as(what).isLessThan(deadline);
            Thread.sleep(5);
        }
    }
}
