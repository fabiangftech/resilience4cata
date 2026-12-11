package dev.resilience4cata.quarkus.deployment;

import static org.assertj.core.api.Assertions.assertThat;

import dev.resilience4cata.quarkus.deployment.fixtures.ReloadResource;
import dev.resilience4cata.quarkus.deployment.fixtures.ReloadService;
import dev.resilience4cata.quarkus.deployment.fixtures.ReloadService$Resilient;
import io.quarkus.test.QuarkusDevModeTest;
import io.restassured.RestAssured;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

/**
 * Dev mode's live reloads, one after another, each followed by an async retry (whose second attempt the library's
 * timer starts): the library's threads are the JVM's, not the application's, so reloads add none.
 */
class ReloadThreadsTest {

    private static final int RELOADS = 5;

    @RegisterExtension
    static final QuarkusDevModeTest TEST = new QuarkusDevModeTest()
            .withApplicationRoot(jar -> jar.addClasses(ReloadService.class, ReloadService$Resilient.class,
                    ReloadResource.class));

    @Test
    void reloadsAddNoLibraryThreads() {
        assertThat(get("/reload/loader")).isEqualTo("the application's");
        long before = libraryThreads();
        for (int i = 1; i <= RELOADS; i++) {
            String delay = (10 + i - 1) + "ms";
            String edited = (10 + i) + "ms";
            TEST.modifySourceFile(ReloadService.class, source -> source.replace("delay = \"" + delay + "\"",
                    "delay = \"" + edited + "\""));
            assertThat(get("/reload/loader")).as("after reload %d", i).isEqualTo("the application's");
        }
        assertThat(libraryThreads()).as("platform threads named resilience4cata-*").isEqualTo(before);
    }

    private static long libraryThreads() {
        return Thread.getAllStackTraces().keySet().stream()
                .filter(thread -> !thread.isVirtual() && thread.getName().startsWith("resilience4cata"))
                .count();
    }

    private static String get(String path) {
        return RestAssured.get(path).then().statusCode(200).extract().asString();
    }
}
