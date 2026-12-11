package dev.resilience4cata.quarkus.deployment;

import static org.assertj.core.api.Assertions.assertThat;

import dev.resilience4cata.quarkus.deployment.fixtures.ShutdownService;
import dev.resilience4cata.quarkus.deployment.fixtures.ShutdownService$Resilient;
import io.quarkus.test.QuarkusExtensionTest;
import jakarta.inject.Inject;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

/**
 * An application that stops while an async call waits for its retry, as dev mode's reload and the end of a test class
 * stop it: the call still finishes, its second attempt running on the stopped application's bean (after its
 * {@code ShutdownEvent}), and finishes well. The check runs once the application is undeployed; the call is handed over
 * in the system properties, the one place both this class's copies (JUnit's and the application's) see.
 */
class ShutdownTest {

    private static final String PENDING = ShutdownTest.class.getName() + ".pending";

    @RegisterExtension
    static final QuarkusExtensionTest TEST = new QuarkusExtensionTest()
            .withApplicationRoot(jar -> jar.addClasses(ShutdownService.class, ShutdownService$Resilient.class))
            .setAfterUndeployListener(ShutdownTest::theCallFinishesAfterTheApplicationStopped);

    @Inject
    ShutdownService service;

    @Test
    void aCallWaitsForItsRetryWhenTheApplicationStops() {
        CompletableFuture<String> pending = service.post("late").toCompletableFuture();
        assertThat(pending).as("waiting for the second attempt").isNotDone();
        System.getProperties().put(PENDING, pending);
    }

    private static void theCallFinishesAfterTheApplicationStopped() {
        Object pending = System.getProperties().remove(PENDING);
        assertThat(pending).as("handed over by the test").isInstanceOf(CompletableFuture.class);
        try {
            assertThat(((CompletableFuture<?>) pending).get(10, TimeUnit.SECONDS)).as("its second attempt")
                    .isEqualTo("posted late after the stop");
        } catch (Exception e) {
            throw new AssertionError("the call did not finish well after the application stopped", e);
        }
    }
}
