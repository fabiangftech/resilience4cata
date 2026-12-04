package dev.resilience4cata.nativeimage.spring.feign;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

/**
 * A Spring Cloud OpenFeign client with policies, on the JVM ({@code test}) and inside a GraalVM native image
 * ({@code nativeTest}): Spring Cloud OpenFeign's AOT support registers the client's proxy, and the integration wraps
 * it in the generated class as on the JVM.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class NativeFeignTest {

    @LocalServerPort
    int port;

    private final HttpClient http = HttpClient.newHttpClient();

    @AfterEach
    void closeClient() {
        http.close();
    }

    @Test
    void theFeignClientIsTheGeneratedClass() throws Exception {
        assertThat(get("/feign/bean").body()).isEqualTo(FeignPrices.class.getName() + "$Resilient");
    }

    @Test
    void serverErrorsAreRetried() throws Exception {
        prepare("failures=2&status=503");

        HttpResponse<String> response = get("/feign/prices/a");
        assertThat(response.body()).isEqualTo("42");
        assertThat(calls()).isEqualTo(3);
    }

    @Test
    void clientErrorsAreNotRetried() throws Exception {
        prepare("failures=1&status=404");

        HttpResponse<String> response = get("/feign/prices/a");
        assertThat(response.statusCode()).isEqualTo(500);
        assertThat(response.body()).isEqualTo("NotFound");
        assertThat(calls()).isEqualTo(1);
    }

    @Test
    void aSlowAnswerEndsOnTheReadTimeoutAndTheDefaultMethodFallbackAnswers() throws Exception {
        prepare("slow=true");

        assertThat(get("/feign/prices/a").body()).isEqualTo("unknown");
        assertThat(calls()).isEqualTo(3);
    }

    private void prepare(String query) throws IOException, InterruptedException {
        HttpResponse<String> response = http.send(HttpRequest.newBuilder(uri("/feign-backend/prepare?" + query))
                .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(200);
    }

    private int calls() throws IOException, InterruptedException {
        return Integer.parseInt(get("/feign-backend/calls").body());
    }

    private HttpResponse<String> get(String path) throws IOException, InterruptedException {
        return http.send(HttpRequest.newBuilder(uri(path)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private URI uri(String path) {
        return URI.create("http://localhost:" + port + path);
    }
}
