package dev.resilience4cata.spring.deadlines;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

/**
 * The Spring Boot guide's request deadline: {@link RequestDeadlineFilter} opens a deadline from the caller's
 * {@code X-Request-Timeout} header around the rest of the chain, and the annotated {@link QuoteService} that the
 * controller calls honors it, also in the attempts an asynchronous retry starts on another thread. The registry runs
 * on the system clock, but nothing waits for a deadline to pass: a request with no time left is rejected before the
 * call, and a retry whose delay is longer than the whole deadline gives up at once.
 */
@SpringBootTest(classes = RequestDeadlineTest.App.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.config.name=deadlines", "spring.main.web-application-type=servlet"})
class RequestDeadlineTest {

    @SpringBootApplication(scanBasePackageClasses = RequestDeadlineTest.class)
    static class App {
    }

    @LocalServerPort
    int port;

    @Autowired
    QuoteBackend backend;

    @Autowired
    MeterRegistry meters;

    private final HttpClient http = HttpClient.newHttpClient();

    @BeforeEach
    void freshBackend() {
        backend.reset();
    }

    @AfterEach
    void close() {
        http.close();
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
    void withoutTheHeaderTheFilterAllowsTwoSeconds() throws Exception {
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

        HttpResponse<String> response = get("/async-quotes/sku-1", "30000");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(backend.seen).as("the second attempt starts on another thread, after the filter has returned")
                .hasSize(2).allSatisfy(left -> assertThat(left).hasValueSatisfying(
                        remaining -> assertThat(remaining).isLessThanOrEqualTo(Duration.ofSeconds(30))));
    }

    private double gaveUpOnDeadline() {
        Counter counter = meters.find("r4c.retry.gave.up").tag("name", "deadline-quotes").tag("reason", "deadline")
                .counter();
        return counter == null ? 0 : counter.count();
    }

    private HttpResponse<String> get(String path, String timeoutMillis) throws IOException, InterruptedException {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path));
        Optional.ofNullable(timeoutMillis).ifPresent(millis -> request.header("X-Request-Timeout", millis));
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }
}
