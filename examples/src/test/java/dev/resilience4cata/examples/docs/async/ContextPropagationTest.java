package dev.resilience4cata.examples.docs.async;

import static org.assertj.core.api.Assertions.assertThat;

import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.Resilient;
import dev.resilience4cata.micrometer.MicrometerContextPropagator;
import io.micrometer.context.ContextRegistry;
import io.micrometer.context.integration.Slf4jThreadLocalAccessor;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

/** The claims of docs/{en,es,pt,zh}/guides/async.md#context. */
class ContextPropagationTest {

    /** Records each attempt's MDC; the first two attempts fail, the second one from a thread of another request. */
    static final class RecordingClient implements TrackingClient {
        final AtomicInteger calls = new AtomicInteger();
        final List<String> requestIds = new CopyOnWriteArrayList<>();

        @Override
        public CompletableFuture<String> track(String parcel) {
            requestIds.add(String.valueOf(MDC.get("requestId")));
            int call = calls.incrementAndGet();
            if (call == 1) {
                return CompletableFuture.failedFuture(new IOException("busy"));
            }
            if (call == 2) {
                CompletableFuture<String> failing = new CompletableFuture<>();
                Thread.ofPlatform().start(() -> {
                    MDC.put("requestId", "another request");
                    failing.completeExceptionally(new IOException("busy"));
                });
                return failing;
            }
            return CompletableFuture.completedFuture("in transit");
        }

        @Override
        public CompletionStage<String> eta(String parcel) {
            return new CompletableFuture<>();
        }
    }

    @AfterEach
    void clear() {
        MDC.clear();
    }

    @Test
    void withoutAPropagatorTheRetriesSeeNoMdc() throws Exception {
        RecordingClient http = new RecordingClient();
        TrackingClient tracking = Resilient.of(TrackingClient.class, http, ResilienceRegistry.builder().build());
        MDC.put("requestId", "r-42");

        assertThat(tracking.track("p-1").get(5, TimeUnit.SECONDS)).isEqualTo("in transit");
        assertThat(http.requestIds).containsExactly("r-42", "null", "null");
    }

    @Test
    void theMdcPropagatorCarriesTheCallersMdcToEveryAttempt() throws Exception {
        RecordingClient http = new RecordingClient();
        // tag::context-register[]
        ResilienceRegistry registry = ResilienceRegistry.builder()
                .contextPropagator(new MdcPropagator())
                .build();
        TrackingClient tracking = Resilient.of(TrackingClient.class, http, registry);

        MDC.put("requestId", "r-42");
        CompletableFuture<String> status = tracking.track("p-1");
        // every attempt, the retries on new virtual threads included, logs with requestId=r-42
        // end::context-register[]

        assertThat(status.get(5, TimeUnit.SECONDS)).isEqualTo("in transit");
        assertThat(http.requestIds).as("not the value of the thread that failed the second attempt")
                .containsExactly("r-42", "r-42", "r-42");
    }

    @Test
    void micrometersPropagatorCarriesTheMdcThroughItsAccessor() throws Exception {
        RecordingClient http = new RecordingClient();
        // tag::context-micrometer[]
        ContextRegistry.getInstance().registerThreadLocalAccessor(new Slf4jThreadLocalAccessor()); // the MDC

        ResilienceRegistry registry = ResilienceRegistry.builder()
                .contextPropagator(MicrometerContextPropagator.create())
                .build();
        // end::context-micrometer[]
        TrackingClient tracking = Resilient.of(TrackingClient.class, http, registry);

        MDC.put("requestId", "r-42");
        assertThat(tracking.track("p-1").get(5, TimeUnit.SECONDS)).isEqualTo("in transit");
        assertThat(http.requestIds).containsExactly("r-42", "r-42", "r-42");
    }
}
