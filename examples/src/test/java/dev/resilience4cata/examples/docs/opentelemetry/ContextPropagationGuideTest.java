package dev.resilience4cata.examples.docs.opentelemetry;

import static org.assertj.core.api.Assertions.assertThat;

import dev.resilience4cata.Pipeline;
import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.opentelemetry.OpenTelemetryContextPropagator;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Scope;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** The claims of {@code docs/en/guides/opentelemetry.md#context}: a retry's attempts are spans of the caller's trace. */
class ContextPropagationGuideTest {

    @Test
    @SuppressWarnings("try") // the request's scope is held only to be closed
    void everyAttemptIsAChildOfTheCallersSpan() throws Exception {
        InMemorySpanExporter spans = InMemorySpanExporter.create();
        try (SdkTracerProvider provider =
                SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(spans)).build()) {
            Tracer tracer = provider.get("shipping");
            // tag::opentelemetry-context[]
            ResilienceRegistry registry = ResilienceRegistry.builder()
                    .contextPropagator(OpenTelemetryContextPropagator.create()) // the current span reaches every attempt
                    .build();
            // end::opentelemetry-context[]
            Pipeline<String> pipeline = Pipeline.builder(registry, "tracking", String.class)
                    .retry(r -> r.maxAttempts(3).delay(Duration.ofMillis(1))).build();
            AtomicInteger attempts = new AtomicInteger();

            Span request = tracer.spanBuilder("GET /parcels/p-1").startSpan();
            CompletableFuture<String> status;
            try (Scope ignored = request.makeCurrent()) {
                status = pipeline.executeAsync(() -> {
                    Span attempt = tracer.spanBuilder("track").startSpan();
                    attempt.end();
                    return attempts.incrementAndGet() < 3 ? CompletableFuture.failedFuture(new IOException("busy"))
                            : CompletableFuture.completedFuture("in transit");
                });
            }
            assertThat(status.get(5, TimeUnit.SECONDS)).isEqualTo("in transit");
            request.end();

            assertThat(spans.getFinishedSpanItems()).filteredOn(s -> s.getName().equals("track"))
                    .hasSize(3).extracting(SpanData::getParentSpanId)
                    .as("the retries run on new virtual threads, yet stay under the request")
                    .containsOnly(request.getSpanContext().getSpanId());
        }
    }
}
