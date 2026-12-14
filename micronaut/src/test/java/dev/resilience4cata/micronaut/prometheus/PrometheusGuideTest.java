package dev.resilience4cata.micronaut.prometheus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.resilience4cata.CallNotPermittedException;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import io.micronaut.configuration.metrics.micrometer.prometheus.management.PrometheusEndpoint;
import io.micronaut.context.ApplicationContext;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The guide's Prometheus example: a Micronaut server with micronaut-micrometer-registry-prometheus and
 * resilience4cata-micrometer, configured by the guide's YAML. The scrape of its Prometheus registry, which the
 * /prometheus endpoint returns, is the sample on the page ({@code prometheus-sample.txt}). The test reads the registry
 * rather than the route: on the oldest supported Micronaut platform (core 5.2.0, micronaut-micrometer 6.0.2) the
 * endpoint's bean exists but no HTTP route is built for it, which is Micronaut's matter, not this module's.
 */
class PrometheusGuideTest {

    @Test
    void theScrapeOfThePrometheusRegistryIsTheGuidesSample() throws IOException {
        try (ApplicationContext context = ApplicationContext.run("prometheus")) {
            assertThat(context.containsBean(PrometheusEndpoint.class)).as("the /prometheus endpoint").isTrue();
            Inventory inventory = context.getBean(Inventory.class);
            // Two calls fail twice each: the fourth failure opens the breaker, which rejects the third call.
            for (int i = 0; i < 2; i++) {
                assertThatThrownBy(() -> inventory.stock("sku-1")).isInstanceOf(IllegalStateException.class);
            }
            assertThatThrownBy(() -> inventory.stock("sku-1")).isInstanceOf(CallNotPermittedException.class);

            String scrape = context.getBean(PrometheusMeterRegistry.class).scrape();

            assertThat(inventoryLines(scrape)).isEqualTo(inventoryLines(sample()));
        }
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
