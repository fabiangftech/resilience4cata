package dev.resilience4cata.micronaut.soak;

import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.soak.HttpSoak;
import dev.resilience4cata.soak.Soak;
import io.micrometer.core.instrument.MeterRegistry;
import io.micronaut.context.annotation.Property;
import io.micronaut.core.version.VersionUtils;
import io.micronaut.runtime.server.EmbeddedServer;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * A Micronaut application on Netty, its controller on the blocking executor, the registry's metrics in Micronaut's
 * meter registry, the requests' propagated context carried into the retries, and the events history, health and
 * resilience4cata endpoints read once a second, under {@link HttpSoak}'s load for {@code -Psoak.duration}. Besides
 * the heap and the library's threads, the meters and the policy instances must stop changing once the load is warm
 * (a few meters appear with the first event of their kind), although every request creates a request-scoped
 * instance.
 */
@MicronautTest(environments = "soak")
@Property(name = "resilience4cata.micronaut.events.buffer-size", value = "50")
@Property(name = "endpoints.all.sensitive", value = "false")
@Property(name = "endpoints.health.details-visible", value = "ANONYMOUS")
class MicronautSoakTest {

    @Inject
    EmbeddedServer server;

    @Inject
    ResilienceRegistry registry;

    @Inject
    MeterRegistry meters;

    @Inject
    Downstream downstream;

    @Test
    void nothingGrowsUnderALongLoad() throws Exception {
        Soak soak = Soak.fromSystemProperties("Micronaut " + VersionUtils.MICRONAUT_VERSION)
                .bounded("r4c meters", () -> (int) meters.getMeters().stream()
                        .filter(m -> m.getId().getName().startsWith("r4c.")).count(), 8)
                .constant("policy instances", () -> HttpSoak.instances(registry));
        HttpSoak.run(soak, server.getURI().resolve("/"), downstream,
                List.of("health", "resilience4cata", "resilience4cataevents"));
    }
}
