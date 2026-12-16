package dev.resilience4cata.micronaut.deadlines;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micronaut.runtime.server.EmbeddedServer;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The Micronaut guide's request deadline: {@link RequestDeadlineInterceptor} opens a deadline from the caller's
 * {@code X-Request-Timeout} header around each action of {@link QuoteController}, on the blocking thread that runs it,
 * and the annotated {@link QuoteService} that the action calls honors it, also in the attempts an asynchronous retry
 * starts on another thread. The registry runs on the system clock, but nothing waits for a deadline to pass: a request
 * with no time left is rejected before the call, and a retry whose delay is longer than the whole deadline gives up
 * at once.
 */
@MicronautTest(environments = "deadlines")
class RequestDeadlineTest {

    private static HttpClient http;

    @Inject
    EmbeddedServer server;

    @Inject
    QuoteBackend backend;

    @Inject
    MeterRegistry meters;

    @BeforeAll
    static void client() {
        http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
    }

    @AfterAll
    static void closeClient() {
        http.close();
    }

    @BeforeEach
    void freshBackend() {
        backend.reset();
    }

    @Test
    void theAnnotatedBeanSeesTheRequestsDeadline() throws Exception {
        HttpResponse<String> response = get("/quotes/sku-1", "800");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).isEqualTo("quote for sku-1");
        assertThat(backend.seen).singleElement().satisfies(left -> assertThat(left).hasValueSatisfying(
                remaining -> assertThat(remaining).isPositive().isLessThanOrEqualTo(Duration.ofMillis(800))));
    }

    @Test
    void withoutTheHeaderTheInterceptorAllowsTwoSeconds() throws Exception {
        assertThat(get("/quotes/sku-1", null).statusCode()).isEqualTo(200);
        assertThat(backend.seen).singleElement().satisfies(left -> assertThat(left).hasValueSatisfying(
                remaining -> assertThat(remaining).isPositive().isLessThanOrEqualTo(Duration.ofSeconds(2))));
    }

    @Test
    void aRequestWithNoTimeLeftIsRejectedWithoutCallingTheService() throws Exception {
        HttpResponse<String> response = get("/quotes/sku-1", "0");

        assertThat(response.statusCode()).as("DeadlineExceededException: 504").isEqualTo(504);
        assertThat(backend.seen).as("the timeout rejects the call before the method").isEmpty();
    }

    @Test
    void theRetryStartsNoAttemptTheDeadlineWouldCut() throws Exception {
        backend.failuresLeft.set(10);
        double before = gaveUpOnDeadline();

        HttpResponse<String> response = get("/quotes/sku-1", "500");

        assertThat(response.statusCode()).as("the last failure, unmapped").isEqualTo(500);
        assertThat(backend.seen).as("a delay of 1s does not fit in 500ms: no second attempt").hasSize(1);
        assertThat(gaveUpOnDeadline() - before).as("r4c.retry.gave.up, reason=deadline").isEqualTo(1);
    }

    @Test
    void theNextAttemptsOfAnAsynchronousRetryKeepTheDeadline() throws Exception {
        backend.failuresLeft.set(1);

        HttpResponse<String> response = get("/quotes/async/sku-1", "30000");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(backend.seen).as("the second attempt starts on another thread, after the action has returned")
                .hasSize(2).allSatisfy(left -> assertThat(left).hasValueSatisfying(
                        remaining -> assertThat(remaining).isLessThanOrEqualTo(Duration.ofSeconds(30))));
    }

    private double gaveUpOnDeadline() {
        Counter counter = meters.find("r4c.retry.gave.up").tag("name", "deadline-quotes").tag("reason", "deadline")
                .counter();
        return counter == null ? 0 : counter.count();
    }

    private HttpResponse<String> get(String path, String timeoutMillis) throws IOException, InterruptedException {
        HttpRequest.Builder request = HttpRequest.newBuilder(server.getURI().resolve(path))
                .timeout(Duration.ofSeconds(20));
        if (timeoutMillis != null) {
            request.header("X-Request-Timeout", timeoutMillis);
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }
}
