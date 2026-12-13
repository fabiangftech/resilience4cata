package dev.resilience4cata.quarkus.deployment.soak;

import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.soak.HttpSoak;
import dev.resilience4cata.soak.Soak;
import io.micrometer.core.instrument.MeterRegistry;
import io.quarkus.builder.Version;
import io.quarkus.test.QuarkusExtensionTest;
import io.quarkus.test.common.http.TestHTTPResource;
import jakarta.inject.Inject;
import java.net.URI;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

/**
 * A Quarkus REST application, its resource on the worker threads, the registry's metrics in Quarkus's meter registry
 * (scraped once a second with the health checks), and OpenTelemetry's context carried into the retries, under
 * {@link HttpSoak}'s load for {@code -Psoak.duration}. Besides the heap and the library's threads, the meters and the
 * policy instances must stop changing once the load is warm (a few meters appear with the first event of their
 * kind), although every request creates a request-scoped instance. The build runs it with OpenTelemetry's tracing on,
 * which the context propagator needs.
 */
class QuarkusSoakTest {

    @RegisterExtension
    static final QuarkusExtensionTest TEST = new QuarkusExtensionTest()
            .withApplicationRoot(jar -> jar.addClasses(Marks.class, Downstream.class, SoakService.class,
                            ScopedQuotes.class, SoakResource.class)
                    .addClass("dev.resilience4cata.quarkus.deployment.soak.SoakService$Resilient")
                    .addClass("dev.resilience4cata.quarkus.deployment.soak.ScopedQuotes$Resilient"))
            .overrideConfigKey("quarkus.otel.exporter.otlp.enabled", "false")
            .overrideConfigKey("quarkus.resilience4cata.events.buffer-size", "50")
            .overrideConfigKey("quarkus.log.level", "WARN");

    @TestHTTPResource("/")
    URI root;

    @Inject
    ResilienceRegistry registry;

    @Inject
    MeterRegistry meters;

    @Inject
    Downstream downstream;

    @Test
    void nothingGrowsUnderALongLoad() throws Exception {
        Soak soak = Soak.fromSystemProperties("Quarkus " + Version.getVersion())
                .bounded("r4c meters", () -> (int) meters.getMeters().stream()
                        .filter(m -> m.getId().getName().startsWith("r4c.")).count(), 8)
                .constant("policy instances", () -> HttpSoak.instances(registry));
        HttpSoak.run(soak, root, downstream, List.of("q/health", "q/metrics"));
    }
}
