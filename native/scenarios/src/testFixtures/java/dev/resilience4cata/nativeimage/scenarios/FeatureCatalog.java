package dev.resilience4cata.nativeimage.scenarios;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The 1.4.0 features for every application, over HTTP, on the JVM and inside a GraalVM native image, as
 * {@link ScenarioCatalog} does for the older ones. Each application serves {@code /features} through {@link FeatureApi}
 * and its own annotated class {@code FeaturePolicies} (see {@link FeatureCalls}), opens a deadline from the
 * {@value FeatureApi#TIMEOUT_HEADER} header on {@code /features/deadline/*} the way its guide shows (504 when out of
 * time), registers {@link FeatureContext#PROPAGATOR}, and turns on {@code recordAttempts} and {@code recordLatency} for
 * {@value FeatureApi#ATTEMPTS}. Its test extends this class, naming its address and where its framework serves metrics
 * and the event history; a scenario the framework has nothing for is skipped with the reason.
 */
public abstract class FeatureCatalog {

    private static final Duration WAIT = Duration.ofSeconds(20);
    private static final Pattern VALUE = Pattern.compile("\"value\"\\s*:\\s*([0-9.Ee+-]+)");

    private final HttpClient http = HttpClient.newHttpClient();

    /** The application's address, such as {@code http://localhost:8080}. */
    protected abstract URI base();

    /** The metrics path, such as {@code /actuator/metrics}; {@code null} where there are none. */
    protected abstract @Nullable String metrics();

    /** The event history's path, such as {@code /actuator/resilience4cataevents}; {@code null} where there is none. */
    protected abstract @Nullable String events();

    @BeforeEach
    void reset() throws Exception {
        assertThat(post("/features/reset").body()).isEqualTo("reset");
    }

    @AfterEach
    void resetAndClose() throws Exception {
        try {
            post("/features/reset");
        } finally {
            http.close();
        }
    }

    @Test
    void theAnnotatedClassIsItsGeneratedSubclass() throws Exception {
        assertThat(get("/features/beans").body()).endsWith(".FeaturePolicies$Resilient");
    }

    @Test
    void aDeadlineStopsARetryWhoseDelayItWouldCut() throws Exception {
        post("/features/backend/failures/100");
        assertThat(run("deadline-retry")).isEqualTo("failed: IllegalStateException");
        assertThat(calls()).as("no second attempt: the delay of an hour is past the deadline").isEqualTo(1);
    }

    @Test
    void aCallThatStartsAfterItsDeadlineIsRejectedWithoutCallingTheMethod() throws Exception {
        assertThat(run("deadline-expired")).isEqualTo("failed: DeadlineExceededException");
        assertThat(calls()).isZero();
    }

    @Test
    void theCurrentDeadlineIsReadInsideIt() throws Exception {
        assertThat(run("deadline-current")).isEqualTo("time left");
    }

    @Test
    void aTotalTimeoutStopsTheRetryAndFallsBack() throws Exception {
        post("/features/backend/failures/100");
        assertThat(run("total")).isEqualTo("fallback: IllegalStateException");
        assertThat(calls()).as("the total of a minute leaves no time for the delay of an hour").isEqualTo(1);
    }

    @Test
    void aTotalTimeoutAfterTheCallersDeadlineFallsBackWithoutAnAttempt() throws Exception {
        assertThat(run("total-expired")).isEqualTo("fallback: DeadlineExceededException");
        assertThat(calls()).isZero();
    }

    @Test
    void aPipelineTotalStopsItsRetry() throws Exception {
        post("/features/backend/failures/100");
        assertThat(run("pipeline-total")).isEqualTo("failed: IllegalStateException");
        assertThat(calls()).isEqualTo(1);
    }

    @Test
    void aPolicyOrderPutsTheBreakerOutsideTheRetry() throws Exception {
        post("/features/backend/failures/100");
        assertThat(run("ordered")).isEqualTo("failed: IllegalStateException");
        assertThat(calls()).isEqualTo(3);
        // the breaker saw one call, the whole retry; in the default order it would have seen each of the 3 attempts
        assertThat(get("/features/breaker/" + FeatureApi.ORDER).body()).isEqualTo("buffered=1 failed=1");
    }

    @Test
    void aPipelineOrderPutsTheBreakerOutsideTheRetry() throws Exception {
        post("/features/backend/failures/100");
        assertThat(run("pipeline-order")).isEqualTo("failed: IllegalStateException");
        assertThat(calls()).isEqualTo(3);
        assertThat(get("/features/breaker/" + FeatureApi.PIPELINE_ORDER).body()).isEqualTo("buffered=1 failed=1");
    }

    /** The only test that calls {@value FeatureApi#ATTEMPTS}: its counts only grow. */
    @Test
    void aRetryCountsItsAttemptsAndTheMetricsExportThem() throws Exception {
        post("/features/backend/failures/2");
        assertThat(run("attempts")).isEqualTo("attempts");
        assertThat(get("/features/attempts/stats").body())
                .isEqualTo("1:failure=1 2:failure=1 3:success=1 timed=true durations=true");

        String metrics = metrics();
        assumeTrue(metrics != null, "no metrics in this application");
        String tags = "?tag=name:" + FeatureApi.ATTEMPTS + "&tag=attempt:3&tag=outcome:success";
        HttpResponse<String> attempts = get(metrics + "/r4c.retry.attempts" + tags);
        assertThat(attempts.statusCode()).as(attempts.body()).isEqualTo(200);
        assertThat(value(attempts.body())).isEqualTo(1.0);
        HttpResponse<String> failures = get(metrics + "/r4c.retry.attempts?tag=name:" + FeatureApi.ATTEMPTS
                + "&tag=outcome:failure");
        assertThat(value(failures.body())).as(failures.body()).isEqualTo(2.0);
        HttpResponse<String> duration = get(metrics + "/r4c.retry.attempts.duration" + tags);
        assertThat(duration.statusCode()).as(duration.body()).isEqualTo(200);
        assertThat(value(duration.body())).isPositive();
        assertThat(get(metrics + "/r4c.retry.attempts?tag=name:" + FeatureApi.ATTEMPTS).body())
                .contains("attempt").contains("outcome").contains("rejected");
    }

    @Test
    void theHistoryKeepsTheRetryEventsAndItsEndpointServesThem() throws Exception {
        String events = events();
        assumeTrue(events != null, "no event history in this application");
        post("/features/backend/failures/100");
        assertThat(run("deadline-retry")).isEqualTo("failed: IllegalStateException");

        HttpResponse<String> one = get(events + "/" + FeatureApi.DEADLINE_RETRY);
        assertThat(one.statusCode()).as(one.body()).isEqualTo(200);
        assertThat(one.body()).contains(FeatureApi.DEADLINE_RETRY).contains("Retry.GaveUp").contains("DEADLINE")
                .contains(IllegalStateException.class.getName());
        HttpResponse<String> all = get(events);
        assertThat(all.statusCode()).isEqualTo(200);
        assertThat(all.body()).contains(FeatureApi.DEADLINE_RETRY);
        assertThat(get(events + "/no-such-instance").statusCode()).isEqualTo(404);
    }

    @Test
    void theNextAttemptOfAnAsyncRetrySeesTheCallersContext() throws Exception {
        assertThat(context()).contains("thread-local=" + FeatureApi.CONTEXT_VALUE);
    }

    @Test
    void aRequestWithNoTimeLeftGets504WithoutReachingTheMethod() throws Exception {
        HttpResponse<String> response = get("/features/deadline/timeout", FeatureApi.TIMEOUT_HEADER, "0");
        assertThat(response.statusCode()).as(response.body()).isEqualTo(504);
        assertThat(calls()).isZero();
    }

    @Test
    void aRequestWithTimeLeftIsAnswered() throws Exception {
        HttpResponse<String> response = get("/features/deadline/timeout", FeatureApi.TIMEOUT_HEADER, "60000");
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        assertThat(response.body()).isEqualTo("deadline-timeout");
        assertThat(calls()).isEqualTo(1);
    }

    @Test
    void theRequestDeadlineStopsARetry() throws Exception {
        post("/features/backend/failures/100");
        HttpResponse<String> response = get("/features/deadline/retry", FeatureApi.TIMEOUT_HEADER, "60000");
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        assertThat(response.body()).isEqualTo("failed: IllegalStateException");
        assertThat(calls()).isEqualTo(1);
    }

    /** {@code GET /features/context} with {@code headers}: what the retry's second attempt saw. */
    protected String context(String... headers) throws Exception {
        HttpResponse<String> response = get("/features/context", headers);
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        assertThat(response.body()).contains("other-thread=true");
        assertThat(calls()).isEqualTo(2);
        return response.body();
    }

    protected HttpResponse<String> get(String path, String... headers) throws IOException, InterruptedException {
        HttpRequest.Builder request = request(path);
        if (headers.length > 0) {
            request.headers(headers);
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static double value(String json) {
        Matcher matcher = VALUE.matcher(json);
        assertThat(matcher.find()).as(json).isTrue();
        return Double.parseDouble(matcher.group(1));
    }

    private String run(String name) throws Exception {
        HttpResponse<String> response = get("/features/" + name);
        assertThat(response.statusCode()).as(name).isEqualTo(200);
        return response.body();
    }

    private int calls() throws Exception {
        return Integer.parseInt(get("/features/backend/calls").body());
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(base().resolve(path)).timeout(WAIT);
    }

    private HttpResponse<String> post(String path) throws IOException, InterruptedException {
        HttpResponse<String> response = http.send(request(path).POST(HttpRequest.BodyPublishers.noBody()).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as(path).isEqualTo(200);
        return response;
    }
}
