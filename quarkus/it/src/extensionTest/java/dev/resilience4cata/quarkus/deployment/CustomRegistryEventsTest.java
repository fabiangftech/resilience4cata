package dev.resilience4cata.quarkus.deployment;

import static org.assertj.core.api.Assertions.assertThat;

import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.quarkus.runtime.ResilienceEvents;
import io.quarkus.test.QuarkusExtensionTest;
import jakarta.enterprise.inject.Produces;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import java.util.logging.Level;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

/**
 * An application that produces its own registry without the event history: the history would stay empty, so the
 * startup warns.
 */
class CustomRegistryEventsTest {

    @RegisterExtension
    static final QuarkusExtensionTest TEST = new QuarkusExtensionTest()
            .withApplicationRoot(jar -> jar.addClasses(OwnRegistry.class))
            .overrideConfigKey("quarkus.resilience4cata.events.buffer-size", "5")
            .setLogRecordPredicate(record -> record.getLevel().intValue() >= Level.WARNING.intValue()
                    && String.valueOf(record.getMessage()).contains("EventHistory"))
            .assertLogRecords(records -> assertThat(records).singleElement().satisfies(r -> assertThat(r.getMessage())
                    .startsWith("quarkus.resilience4cata.events.buffer-size keeps an EventHistory that the"
                            + " ResilienceRegistry bean does not call")
                    .contains("builder.listen(ResilienceEvent.class, history)")));

    @Inject
    ResilienceRegistry registry;

    @Inject
    ResilienceEvents events;

    @Test
    void theHistoryIsNotCalled() {
        assertThat(events.history()).isNotNull();
        assertThat(registry.hasListener(events.history())).isFalse();
    }

    @Singleton
    public static class OwnRegistry {

        @Produces
        @Singleton
        ResilienceRegistry registry() {
            return ResilienceRegistry.builder().build();
        }
    }
}
