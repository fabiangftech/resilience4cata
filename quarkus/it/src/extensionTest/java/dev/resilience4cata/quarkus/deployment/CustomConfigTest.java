package dev.resilience4cata.quarkus.deployment;

import static org.assertj.core.api.Assertions.assertThat;

import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.config.ResilienceConfig;
import dev.resilience4cata.quarkus.deployment.fixtures.Tracked;
import dev.resilience4cata.quarkus.deployment.fixtures.Tracked$Resilient;
import io.quarkus.test.QuarkusExtensionTest;
import jakarta.enterprise.inject.Produces;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

/** An application that produces its own configuration replaces the extension's; the registry is built from it. */
class CustomConfigTest {

    @RegisterExtension
    static final QuarkusExtensionTest TEST = new QuarkusExtensionTest()
            .withApplicationRoot(jar -> jar.addClasses(Tracked.class, Tracked$Resilient.class, OwnConfig.class));

    @Inject
    ResilienceConfig config;

    @Inject
    ResilienceRegistry registry;

    @Inject
    Tracked tracked;

    @Test
    void theApplicationsConfigurationIsUsed() {
        tracked.call();
        assertThat(config).isSameAs(OwnConfig.CONFIG);
        assertThat(registry.circuitBreaker("tracked").config().minimumCalls()).isEqualTo(4);
    }

    @Singleton
    public static class OwnConfig {

        static final ResilienceConfig CONFIG = ResilienceConfig.builder().properties("own", properties()).build();

        private static Properties properties() {
            Properties properties = new Properties();
            properties.setProperty("defaults.circuitBreaker.minimumCalls", "4");
            return properties;
        }

        @Produces
        @Singleton
        ResilienceConfig config() {
            return CONFIG;
        }
    }
}
