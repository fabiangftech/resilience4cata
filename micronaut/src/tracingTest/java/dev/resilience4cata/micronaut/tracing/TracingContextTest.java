package dev.resilience4cata.micronaut.tracing;

import static org.assertj.core.api.Assertions.assertThat;

import dev.resilience4cata.ContextPropagator;
import dev.resilience4cata.Pipeline;
import dev.resilience4cata.ResilienceRegistry;
import io.micronaut.context.ApplicationContext;
import io.micronaut.context.annotation.Requires;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.client.HttpClient;
import io.micronaut.runtime.server.EmbeddedServer;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * Micronaut's OpenTelemetry tracing ({@code micronaut-tracing-opentelemetry-http}) and an asynchronous retry: the
 * server span of a request reaches the retry's next attempt, which runs on another thread, through the propagator the
 * integration registers for {@code PropagatedContext} (where Micronaut's tracing keeps the OpenTelemetry context). No
 * {@code OpenTelemetryContextPropagator} is registered: this is what the guides mean by "Micronaut is covered".
 * Turned off, the attempt sees no span: the test can tell.
 */
class TracingContextTest {

    @Controller("/track")
    @Requires(property = "spec.name", value = "TracingContextTest")
    static class TrackingController {

        private final Pipeline<String> pipeline;

        TrackingController(ResilienceRegistry registry) {
            // The first attempt fails at once, on the request's thread; the second starts 1 ms later, on another.
            this.pipeline = Pipeline.builder(registry, "tracking", String.class)
                    .retry(r -> r.maxAttempts(2).delay(Duration.ofMillis(1))).build();
        }

        @Get
        CompletableFuture<String> track() {
            SpanContext request = Span.current().getSpanContext();
            String requestThread = Thread.currentThread().getName();
            AtomicInteger attempts = new AtomicInteger();
            return pipeline.executeAsync(() -> {
                if (attempts.incrementAndGet() == 1) {
                    return CompletableFuture.failedFuture(new IllegalStateException("first attempt"));
                }
                SpanContext attempt = Span.current().getSpanContext();
                return CompletableFuture.completedFuture(request.getTraceId() + " " + request.getSpanId() + " "
                        + attempt.getTraceId() + " " + attempt.getSpanId() + " " + requestThread + " "
                        + Thread.currentThread().getName());
            });
        }
    }

    @Test
    void theSecondAttemptRunsInTheRequestsSpan() {
        String[] seen = track(Map.of());
        assertThat(seen[0]).as("the request has a server span").isNotEqualTo(SpanContext.getInvalid().getTraceId());
        assertThat(seen[2]).as("the attempt's trace").isEqualTo(seen[0]);
        assertThat(seen[3]).as("the attempt's span").isEqualTo(seen[1]);
        assertThat(seen[5]).as("the attempt's thread").isNotEqualTo(seen[4]);
    }

    @Test
    void withoutThePropagatorTheSecondAttemptSeesNoSpan() {
        String[] seen = track(Map.of("resilience4cata.micronaut.context-propagation.enabled", "false"));
        assertThat(seen[0]).as("the request has a server span").isNotEqualTo(SpanContext.getInvalid().getTraceId());
        assertThat(seen[2]).as("another thread, nothing carried").isEqualTo(SpanContext.getInvalid().getTraceId());
    }

    /** Starts the application with {@code properties}, sends one request and returns what the controller saw. */
    private static String[] track(Map<String, Object> properties) {
        Map<String, Object> all = new HashMap<>(properties);
        all.put("spec.name", "TracingContextTest");
        // Spans stay in the process: no exporter to reach.
        all.put("otel.traces.exporter", "none");
        all.put("otel.metrics.exporter", "none");
        all.put("otel.logs.exporter", "none");
        try (EmbeddedServer server = ApplicationContext.run(EmbeddedServer.class, all);
             HttpClient client = server.getApplicationContext().createBean(HttpClient.class, server.getURL())) {
            assertThat(server.getApplicationContext().getBeansOfType(ContextPropagator.class))
                    .as("only the PropagatedContext one, when on")
                    .allSatisfy(p -> assertThat(p.getClass().getName()).doesNotContain("OpenTelemetry"));
            String body = client.toBlocking().retrieve("/track");
            String[] seen = body.split(" ");
            assertThat(seen).as(body).hasSize(6);
            return seen;
        }
    }
}
