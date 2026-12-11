package dev.resilience4cata.opentelemetry;

import static org.assertj.core.api.Assertions.assertThat;

import dev.resilience4cata.ContextPropagator;
import dev.resilience4cata.Pipeline;
import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.testkit.ManualClock;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.ContextKey;
import io.opentelemetry.context.Scope;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * The caller's OpenTelemetry {@link Context} reaches a retry's next attempt, which runs, after the first attempt failed
 * on a thread of another request, on the thread that advances the {@link ManualClock} and has a context of its own;
 * a span started there is the caller's child. The thread gets its own context back afterwards.
 */
@SuppressWarnings("try") // scopes held only to be closed
class OpenTelemetryContextPropagatorTest {

    private static final ContextKey<String> REQUEST = ContextKey.named("request");

    private final InMemorySpanExporter spans = InMemorySpanExporter.create();
    private final SdkTracerProvider tracerProvider =
            SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(spans)).build();
    private final Tracer tracer = tracerProvider.get("test");
    private final ManualClock clock = new ManualClock();

    @AfterEach
    void close() {
        tracerProvider.close();
    }

    private ResilienceRegistry registry(boolean propagate) {
        ResilienceRegistry.Builder builder = ResilienceRegistry.builder().ticker(clock);
        return (propagate ? builder.contextPropagator(OpenTelemetryContextPropagator.create()) : builder).build();
    }

    @Test
    void aSpanStartedInTheNextAttemptIsTheCallersChild() throws Exception {
        Span parent = tracer.spanBuilder("request").startSpan();
        String seen;
        try (Scope ignored = Context.current().with(parent).with(REQUEST, "request-1").makeCurrent()) {
            seen = secondAttemptSees(registry(true));
        } finally {
            parent.end();
        }

        assertThat(seen).isEqualTo("request-1");
        SpanData attempt = spans.getFinishedSpanItems().stream().filter(s -> s.getName().equals("attempt"))
                .findFirst().orElseThrow();
        assertThat(attempt.getParentSpanId()).isEqualTo(parent.getSpanContext().getSpanId());
        assertThat(attempt.getTraceId()).isEqualTo(parent.getSpanContext().getTraceId());
    }

    @Test
    void withoutThePropagatorTheAttemptSeesTheClockThreadsContext() throws Exception {
        try (Scope ignored = Context.current().with(REQUEST, "request-1").makeCurrent()) {
            assertThat(secondAttemptSees(registry(false))).isEqualTo("clock");
        }
    }

    @Test
    void aCallerWithoutAContextCapturesTheSharedEmptySnapshot() {
        ContextPropagator propagator = OpenTelemetryContextPropagator.create();
        assertThat(Context.current()).isSameAs(Context.root());
        assertThat(propagator.capture()).isSameAs(propagator.capture());

        try (Scope ignored = Context.current().with(REQUEST, "r").makeCurrent()) {
            assertThat(propagator.capture()).isNotSameAs(propagator.capture());
        }
    }

    @Test
    void closeGivesTheThreadItsOwnContextBack() {
        ContextPropagator.Snapshot snapshot;
        try (Scope ignored = Context.current().with(REQUEST, "caller").makeCurrent()) {
            snapshot = OpenTelemetryContextPropagator.create().capture();
        }
        try (Scope ignored = Context.current().with(REQUEST, "own").makeCurrent()) {
            ContextPropagator.Scope scope = snapshot.restore();
            assertThat(Context.current().get(REQUEST)).isEqualTo("caller");
            scope.close();
            assertThat(Context.current().get(REQUEST)).isEqualTo("own");
        }
        assertThat(Context.current()).isSameAs(Context.root());
    }

    /**
     * Calls a retry from the current context, fails the first attempt from a thread whose context has
     * {@code request-2}, starts the second by advancing the clock in a context that has {@code clock}, and returns
     * the request the second attempt sees. The second attempt also starts and ends a span named {@code attempt}.
     */
    private String secondAttemptSees(ResilienceRegistry registry) throws Exception {
        Pipeline<String> pipeline = Pipeline.builder(registry, "p", String.class)
                .retry(r -> r.maxAttempts(2).delay(Duration.ofSeconds(1))).build();
        CompletableFuture<String> first = new CompletableFuture<>();
        AtomicInteger attempts = new AtomicInteger();
        CompletableFuture<String> result = pipeline.executeAsync(() -> {
            if (attempts.incrementAndGet() == 1) {
                return first;
            }
            tracer.spanBuilder("attempt").startSpan().end();
            return CompletableFuture.completedFuture(String.valueOf(Context.current().get(REQUEST)));
        });
        Thread client = Thread.ofPlatform().start(() -> {
            try (Scope ignored = Context.root().with(REQUEST, "request-2").makeCurrent()) {
                first.completeExceptionally(new IllegalStateException("boom"));
            }
        });
        client.join();
        Context own = Context.root().with(REQUEST, "clock");
        Thread advancer = Thread.ofPlatform().start(() -> {
            try (Scope ignored = own.makeCurrent()) {
                clock.advance(Duration.ofSeconds(1));
                assertThat(Context.current()).as("put back after the attempt").isSameAs(own);
            }
        });
        advancer.join();
        return result.get(5, TimeUnit.SECONDS);
    }
}
