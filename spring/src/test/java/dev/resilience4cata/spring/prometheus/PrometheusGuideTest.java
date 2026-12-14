package dev.resilience4cata.spring.prometheus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.resilience4cata.CallNotPermittedException;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.TestPropertySource;

/**
 * The guide's Prometheus example: a Spring Boot application with Actuator, Micrometer's Prometheus registry and
 * resilience4cata-micrometer, configured by the guide's properties. Its scrape of /actuator/prometheus is the sample
 * on the page ({@code prometheus-sample.txt}).
 */
@SpringBootTest(classes = PrometheusApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestPropertySource(locations = "classpath:prometheus.properties")
class PrometheusGuideTest {

    @LocalServerPort
    int port;

    @Autowired
    Inventory inventory;

    @Test
    void theScrapeOfTheActuatorEndpointIsTheGuidesSample() throws Exception {
        // Two calls fail twice each: the fourth failure opens the breaker, which rejects the third call.
        for (int i = 0; i < 2; i++) {
            assertThatThrownBy(() -> inventory.stock("sku-1")).isInstanceOf(IllegalStateException.class);
        }
        assertThatThrownBy(() -> inventory.stock("sku-1")).isInstanceOf(CallNotPermittedException.class);

        HttpResponse<String> response = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/actuator/prometheus")).build(),
                HttpResponse.BodyHandlers.ofString());

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(inventoryLines(response.body())).isEqualTo(inventoryLines(sample()));
    }

    /** The data lines of the inventory's meters, sorted (older Prometheus clients do not), without # HELP and # TYPE. */
    static List<String> inventoryLines(String scrape) {
        return Arrays.stream(scrape.split("\n")).filter(line -> line.startsWith("r4c_"))
                .filter(line -> line.contains("name=\"inventory\"")).sorted().toList();
    }

    private static String sample() throws IOException {
        try (InputStream in = PrometheusGuideTest.class.getResourceAsStream("prometheus-sample.txt")) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
