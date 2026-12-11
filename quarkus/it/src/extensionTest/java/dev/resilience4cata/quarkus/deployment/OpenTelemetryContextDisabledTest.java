package dev.resilience4cata.quarkus.deployment;

import static org.assertj.core.api.Assertions.assertThat;

import dev.resilience4cata.ContextPropagator;
import dev.resilience4cata.ResilienceRegistry;
import io.quarkus.test.QuarkusExtensionTest;
import jakarta.enterprise.inject.Any;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

/** With {@code quarkus.resilience4cata.context-propagation.enabled=false}, no propagator: the attempt sees no context. */
class OpenTelemetryContextDisabledTest {

    // The build turns Quarkus OpenTelemetry's tracing off for every test application with a system property, which
    // wins over the application's configuration; the propagator needs it on (its tracer capability).
    static {
        System.setProperty("quarkus.otel.traces.enabled", "true");
    }


    @RegisterExtension
    static final QuarkusExtensionTest TEST = new QuarkusExtensionTest()
            .withApplicationRoot(jar -> jar.addClasses(ContextAttempts.class))
            .overrideConfigKey("quarkus.otel.exporter.otlp.enabled", "false")
            .overrideConfigKey("quarkus.resilience4cata.context-propagation.enabled", "false");

    @AfterAll
    static void tracingOffAgain() {
        System.setProperty("quarkus.otel.traces.enabled", "false"); // as the build sets it for the other tests
    }

    @Inject
    @Any
    Instance<ContextPropagator> propagators;

    @Inject
    ResilienceRegistry registry;

    @Test
    void theNextAttemptSeesNoContext() throws Exception {
        assertThat(propagators.isUnsatisfied()).isTrue();
        assertThat(ContextAttempts.secondAttemptSees(registry)).isEqualTo("null");
    }
}
