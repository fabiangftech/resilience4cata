package dev.resilience4cata.examples;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.resilience4cata.Pipeline;
import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.Resilient;
import java.time.Duration;
import org.junit.jupiter.api.Test;

/**
 * A {@code total} set in configuration: it changes the total of a method whose {@code @Timeout} declares one, and
 * fails with {@code R4C-REG-011} when the instance is created for a method whose annotation declares none, since its
 * generated code never opens that deadline. A {@code Pipeline} applies it as configured.
 */
class ConfiguredTotalTest {

    private static final String DECLARED = ConfiguredTotalClient.class.getName() + "#declared()";
    private static final String UNDECLARED = ConfiguredTotalClient.class.getName() + "#undeclared()";

    private static final ConfiguredTotalClient IMPLEMENTATION = new ConfiguredTotalClient() {
        @Override
        public String declared() {
            return "declared";
        }

        @Override
        public String undeclared() {
            return "undeclared";
        }
    };

    /** The named config the two methods share, with nothing set. */
    private static ResilienceRegistry.Builder withSharedConfig() {
        return ResilienceRegistry.builder().timeout("shared", t -> { });
    }

    private static ConfiguredTotalClient create(ResilienceRegistry registry) {
        return Resilient.of(ConfiguredTotalClient.class, IMPLEMENTATION, registry);
    }

    @Test
    void configurationChangesADeclaredTotal() {
        ResilienceRegistry registry = withSharedConfig()
                .timeoutInstance(DECLARED, t -> t.total(Duration.ofSeconds(2))).build();

        assertThat(create(registry).declared()).isEqualTo("declared");
        assertThat(registry.timeout(DECLARED).config().total()).isEqualTo(Duration.ofSeconds(2));
        assertThat(registry.timeout(UNDECLARED).config().total()).isZero();
    }

    @Test
    void aTotalOnAMethodWithoutOneFailsWhenTheInstanceIsCreated() {
        ResilienceRegistry registry = withSharedConfig()
                .timeoutInstance(UNDECLARED, t -> t.total(Duration.ofSeconds(2))).build();

        assertThatThrownBy(() -> create(registry)).isInstanceOf(IllegalStateException.class)
                .hasMessageStartingWith("[R4C-REG-011] " + UNDECLARED + " gets a timeout total of PT2S from its"
                        + " per-instance overrides: instances.\"" + UNDECLARED + "\".timeout.total, or timeoutInstance(")
                .hasMessageContaining("but its @Timeout declares no total")
                .hasMessageContaining("Add total to its @Timeout (for example @Timeout(total = \"2000ms\"))");
    }

    /**
     * A named config shared by a method with {@code total} and one without: the total reaches both, so the one
     * without fails. Give the total to the instances that declare one, or declare it on every method of the config.
     */
    @Test
    void aSharedNamedConfigWithATotalFailsForTheMethodWithoutOne() {
        ResilienceRegistry registry = ResilienceRegistry.builder()
                .timeout("shared", t -> t.total(Duration.ofSeconds(1))).build();

        assertThatThrownBy(() -> create(registry)).isInstanceOf(IllegalStateException.class)
                .hasMessageStartingWith("[R4C-REG-011] " + UNDECLARED + " gets a timeout total of PT1S from its named"
                        + " config: configs.shared.timeout.total");
    }

    @Test
    void aDefaultTotalFailsForEveryMethodWithoutOne() {
        ResilienceRegistry registry = withSharedConfig()
                .timeoutDefaults(t -> t.total(Duration.ofSeconds(1))).build();

        assertThatThrownBy(() -> create(registry)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("from the timeout defaults: defaults.timeout.total");
    }

    @Test
    void aPipelineAppliesAConfiguredTotal() {
        ResilienceRegistry registry = ResilienceRegistry.builder()
                .timeoutDefaults(t -> t.total(Duration.ofSeconds(1))).build();
        Pipeline<String> pipeline = Pipeline.builder(registry, "configured-total", String.class).timeout().build();

        assertThat(pipeline.execute(() -> "ok")).isEqualTo("ok");
        assertThat(registry.timeout("configured-total").config().total()).isEqualTo(Duration.ofSeconds(1));
    }
}
