package dev.resilience4cata.nativeimage.scenarios;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The same scenarios for every application, over HTTP: Spring Boot, Micronaut, Quarkus and plain Java, on the JVM and
 * inside a GraalVM native image. Each application serves {@code /scenarios} through {@link ScenarioApi} and its own
 * annotated class {@code ScenarioPolicies} (see {@link ScenarioCalls}), and its test extends this class, naming its
 * address and what its framework has for {@linkplain Management management}. A scenario the framework has nothing for
 * (an endpoint in Quarkus, metrics in plain Java) is skipped with the reason, not left out.
 */
public abstract class ScenarioCatalog {

    /**
     * Where a framework reports on the registry; {@code null} where it has nothing.
     *
     * @param health the health path, whose JSON names {@code resilience4cata} with its status
     * @param metrics the metrics path, whose answer contains {@code metric} once a breaker has recorded a call
     * @param metric the text to find there: a meter name
     * @param endpoint the resilience4cata endpoint's path, which reads an instance and forces its breaker open
     */
    public record Management(@Nullable String health, @Nullable String metrics, @Nullable String metric,
            @Nullable String endpoint) {

        public static final Management NONE = new Management(null, null, null, null);
    }

    private static final Duration WAIT = Duration.ofSeconds(20);

    private final HttpClient http = HttpClient.newHttpClient();

    /** The application's address, such as {@code http://localhost:8080}. */
    protected abstract URI base();

    protected abstract Management management();

    @BeforeEach
    void reset() throws Exception {
        assertThat(post("/scenarios/reset").body()).isEqualTo("reset");
    }

    /** Also after: other tests of the application (its health check among them) find the breaker closed. */
    @AfterEach
    void resetAndClose() throws Exception {
        try {
            post("/scenarios/reset");
        } finally {
            http.close();
        }
    }

    @Test
    void theAnnotatedClassIsItsGeneratedSubclass() throws Exception {
        assertThat(get("/scenarios/beans").body()).endsWith(".ScenarioPolicies$Resilient");
    }

    @Test
    void aRetryTakesItsAttemptsFromTheConfiguration() throws Exception {
        post("/scenarios/backend/failures/2"); // the annotation's 2 attempts would give up; the configuration allows 3
        assertThat(run("configured")).isEqualTo("configured");
        assertThat(calls()).isEqualTo(3);
    }

    @Test
    void aCircuitBreakerOpensAndItsListenerHearsIt() throws Exception {
        post("/scenarios/backend/failures/2");
        assertThat(run("breaker")).isEqualTo("failed: IllegalStateException");
        assertThat(run("breaker")).isEqualTo("failed: IllegalStateException");
        assertThat(run("breaker")).isEqualTo("failed: CallNotPermittedException");
        assertThat(calls()).isEqualTo(2);
        assertThat(get("/scenarios/breaker/transitions").body()).isEqualTo("1");
    }

    @Test
    void aFullBulkheadRejects() throws Exception {
        assertSecondCallRejected("bulkhead", "BulkheadFullException");
    }

    @Test
    void aFullAdaptiveLimitRejects() throws Exception {
        assertSecondCallRejected("adaptive", "AdaptiveLimitFullException");
    }

    @Test
    void aRateLimiterRejectsPastItsPermits() throws Exception {
        // No reset for a rate limiter: what another run of these tests left of the hour's permits.
        int permits = Integer.parseInt(get("/scenarios/rate/permits").body());
        for (int i = 0; i < permits; i++) {
            assertThat(run("rate")).isEqualTo("rate");
        }
        assertThat(run("rate")).isEqualTo("failed: RateLimitExceededException");
    }

    @Test
    void aSyncTimeoutInterruptsTheCallAndFallsBack() throws Exception {
        assertThat(run("timeout")).isEqualTo("fallback: CallTimeoutException");
        awaitHeld(0);
    }

    @Test
    void anAsyncTimeoutFailsTheStage() throws Exception {
        assertThat(run("async-timeout")).isEqualTo("failed: CallTimeoutException");
    }

    @Test
    void aHedgeAnswersWhenTheFirstAttemptDoesNot() throws Exception {
        assertThat(run("hedge")).isEqualTo("hedge");
        assertThat(calls()).isEqualTo(2);
    }

    @Test
    void aPipelineProtectsALambda() throws Exception {
        post("/scenarios/backend/failures/1");
        assertThat(run("pipeline")).isEqualTo("pipeline");
        assertThat(calls()).isEqualTo(2);
    }

    @Test
    void theHealthTurnsDownWhileTheListedBreakerIsOpen() throws Exception {
        String health = management().health();
        assumeTrue(health != null, "no health check in this application");
        assertThat(get(health).body()).contains("resilience4cata").doesNotContain("DOWN");

        post("/scenarios/breaker/force-open");
        HttpResponse<String> down = get(health);
        assertThat(down.statusCode()).isEqualTo(503);
        assertThat(down.body()).contains("resilience4cata").contains("DOWN");

        post("/scenarios/reset");
        assertThat(get(health).statusCode()).isEqualTo(200);
    }

    @Test
    void theMetricsReportTheBreaker() throws Exception {
        String metrics = management().metrics();
        assumeTrue(metrics != null, "no metrics in this application");
        run("breaker");
        HttpResponse<String> response = get(metrics);
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains(management().metric());
    }

    @Test
    void theEndpointReadsAnInstanceAndForcesItsBreakerOpenThenResetsIt() throws Exception {
        String endpoint = management().endpoint();
        assumeTrue(endpoint != null, "no resilience4cata endpoint in this application");
        HttpResponse<String> read = get(endpoint + "/" + ScenarioApi.BREAKER);
        assertThat(read.statusCode()).isEqualTo(200);
        assertThat(read.body()).contains(ScenarioApi.BREAKER).contains("CLOSED");

        HttpResponse<String> forced = postJson(endpoint + "/" + ScenarioApi.BREAKER, "{\"circuitBreaker\": \"force-open\"}");
        assertThat(forced.statusCode()).isEqualTo(200);
        assertThat(forced.body()).contains("FORCED_OPEN");
        assertThat(run("breaker")).isEqualTo("failed: CallNotPermittedException");

        HttpResponse<String> reset = postJson(endpoint + "/" + ScenarioApi.BREAKER, "{\"circuitBreaker\": \"reset\"}");
        assertThat(reset.statusCode()).isEqualTo(200);
        assertThat(reset.body()).contains("CLOSED");
        assertThat(run("breaker")).isEqualTo("breaker");

        assertThat(postJson(endpoint + "/" + ScenarioApi.BREAKER, "{\"circuitBreaker\": \"open\"}").statusCode())
                .isEqualTo(400);
        assertThat(postJson(endpoint + "/no-such-breaker", "{\"circuitBreaker\": \"reset\"}").statusCode())
                .isEqualTo(404);
    }

    /** The first call waits in the backend, so a second one finds the policy full. */
    private void assertSecondCallRejected(String name, String exception) throws Exception {
        CompletableFuture<HttpResponse<String>> first = holdOne(name);
        assertThat(run(name)).isEqualTo("failed: " + exception);
        post("/scenarios/backend/release");
        assertThat(first.get().body()).isEqualTo(name);

        // once the first call is done, the next one is let in
        CompletableFuture<HttpResponse<String>> next = holdOne(name);
        post("/scenarios/backend/release");
        assertThat(next.get().body()).isEqualTo(name);
    }

    /** Sends a call that waits in the backend, and returns once it waits there. */
    private CompletableFuture<HttpResponse<String>> holdOne(String name) throws Exception {
        CompletableFuture<HttpResponse<String>> call = http.sendAsync(request("/scenarios/" + name).build(),
                HttpResponse.BodyHandlers.ofString());
        awaitHeld(1);
        return call;
    }

    /** Waits until {@code count} calls wait in the backend: the time a request takes to arrive, never a sleep to assert on. */
    private void awaitHeld(int count) throws Exception {
        long deadline = System.nanoTime() + WAIT.toNanos();
        while (Integer.parseInt(get("/scenarios/backend/held").body()) != count) {
            assertThat(System.nanoTime()).as("%d held calls", count).isLessThan(deadline);
            Thread.sleep(5);
        }
    }

    private String run(String name) throws Exception {
        HttpResponse<String> response = get("/scenarios/" + name);
        assertThat(response.statusCode()).as(name).isEqualTo(200);
        return response.body();
    }

    private int calls() throws Exception {
        return Integer.parseInt(get("/scenarios/backend/calls").body());
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(base().resolve(path)).timeout(WAIT);
    }

    private HttpResponse<String> get(String path) throws IOException, InterruptedException {
        return http.send(request(path).build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path) throws IOException, InterruptedException {
        HttpResponse<String> response = http.send(request(path).POST(HttpRequest.BodyPublishers.noBody()).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as(path).isEqualTo(200);
        return response;
    }

    private HttpResponse<String> postJson(String path, String json) throws IOException, InterruptedException {
        return http.send(request(path).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json)).build(), HttpResponse.BodyHandlers.ofString());
    }
}
