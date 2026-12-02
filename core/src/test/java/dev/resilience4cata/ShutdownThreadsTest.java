package dev.resilience4cata;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * {@link Resilient#shutdownThreads}. It stops the library's threads for the whole JVM, so the scenario runs in a JVM of
 * its own ({@link Scenario}), started with this test's class path.
 */
class ShutdownThreadsTest {

    @Test
    void theLibrarysThreadsEndAndNothingElseIsTouched() throws Exception {
        String java = System.getProperty("java.home") + File.separator + "bin" + File.separator + "java";
        Process process = new ProcessBuilder(java, "-cp", System.getProperty("java.class.path"), Scenario.class.getName())
                .redirectErrorStream(true).start();
        assertThat(process.waitFor(60, TimeUnit.SECONDS)).as("the scenario ended").isTrue();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(output).contains("before: [resilience4cata-async-timer, resilience4cata-timeout, "
                + "resilience4cata-timeout-async]", "stopped: true", "after: []", "again: true",
                "waiting retry: ok", "later retry: ok");
        assertThat(process.exitValue()).as(output).isZero();
    }

    /** Starts every library thread, stops them, and prints what is left. */
    static final class Scenario {

        public static void main(String[] args) throws Exception {
            ResilienceRegistry registry = ResilienceRegistry.builder().build();
            Pipeline<String> sync = Pipeline.builder(registry, "sync", String.class)
                    .timeout(t -> t.timeout(Duration.ofSeconds(1))).build();
            sync.execute(() -> "ok"); // the watchdog
            Pipeline<String> async = Pipeline.builder(registry, "async", String.class)
                    .retry(r -> r.maxAttempts(2).delay(Duration.ofMillis(1)))
                    .timeout(t -> t.timeout(Duration.ofSeconds(1))).build();
            int[] attempts = new int[1];
            async.executeAsync(() -> attempts[0]++ == 0
                    ? CompletableFuture.failedFuture(new IllegalStateException("first"))
                    : CompletableFuture.supplyAsync(() -> "ok", CompletableFuture.delayedExecutor(20, TimeUnit.MILLISECONDS)))
                    .join(); // a delay, then an attempt still running when its timeout is scheduled: both timers
            Pipeline<String> slowRetry = Pipeline.builder(registry, "slow", String.class)
                    .retry(r -> r.maxAttempts(2).delay(Duration.ofSeconds(1))).build();
            CompletableFuture<String> waiting = slowRetry.executeAsync(failsOnce());
            System.out.println("before: " + libraryThreads());
            System.out.println("stopped: " + Resilient.shutdownThreads(Duration.ofSeconds(10)));
            System.out.println("after: " + libraryThreads());
            System.out.println("again: " + Resilient.shutdownThreads(Duration.ofSeconds(1)));
            // A delay that was waiting fires at its time (the stop waited for it), and one asked for afterwards at
            // once: no call waits forever.
            System.out.println("waiting retry: " + waiting.get(10, TimeUnit.SECONDS));
            System.out.println("later retry: " + slowRetry.executeAsync(failsOnce())
                    .get(10, TimeUnit.SECONDS));
        }

        private static PipelineCall<CompletableFuture<String>, RuntimeException> failsOnce() {
            int[] attempts = new int[1];
            return () -> attempts[0]++ == 0
                    ? CompletableFuture.failedFuture(new IllegalStateException("first"))
                    : CompletableFuture.completedFuture("ok");
        }

        private static Set<String> libraryThreads() {
            return Thread.getAllStackTraces().keySet().stream()
                    .filter(Thread::isAlive)
                    .map(Thread::getName)
                    .filter(name -> name.startsWith("resilience4cata-") && !name.equals("resilience4cata-async"))
                    .collect(Collectors.toCollection(java.util.TreeSet::new));
        }
    }
}
