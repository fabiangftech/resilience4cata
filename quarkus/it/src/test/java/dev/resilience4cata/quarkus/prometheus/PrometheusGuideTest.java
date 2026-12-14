package dev.resilience4cata.quarkus.prometheus;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.resilience4cata.CallNotPermittedException;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The guide's Prometheus example: the application has quarkus-micrometer-registry-prometheus and
 * resilience4cata-micrometer, and nothing else to configure. Its scrape of /q/metrics is the sample on the page
 * ({@code prometheus-sample.txt}).
 */
@QuarkusTest
class PrometheusGuideTest {

    @Inject
    Inventory inventory;

    @Test
    void theScrapeOfTheMetricsEndpointIsTheGuidesSample() throws IOException {
        // Two calls fail twice each: the fourth failure opens the breaker, which rejects the third call.
        for (int i = 0; i < 2; i++) {
            assertThatThrownBy(() -> inventory.stock("sku-1")).isInstanceOf(IllegalStateException.class);
        }
        assertThatThrownBy(() -> inventory.stock("sku-1")).isInstanceOf(CallNotPermittedException.class);

        String scrape = given().when().get("/q/metrics").then().statusCode(200).extract().asString();

        assertThat(inventoryLines(scrape)).isEqualTo(inventoryLines(sample()));
    }

    /** The data lines of the inventory's meters, sorted (older Prometheus clients do not), without # HELP and # TYPE. */
    private static List<String> inventoryLines(String scrape) {
        return Arrays.stream(scrape.split("\n")).filter(line -> line.startsWith("r4c_"))
                .filter(line -> line.contains("name=\"inventory\"")).sorted().toList();
    }

    private static String sample() throws IOException {
        try (InputStream in = PrometheusGuideTest.class.getResourceAsStream("prometheus-sample.txt")) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
