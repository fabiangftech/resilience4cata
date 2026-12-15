package dev.resilience4cata.examples.docs.pipeline;

import static org.assertj.core.api.Assertions.assertThat;

import dev.resilience4cata.Pipeline;
import dev.resilience4cata.ResilienceRegistry;
import java.io.IOException;
import java.time.Duration;
import org.junit.jupiter.api.Test;

/** The "Changing the order" section of docs/{en,es,pt,zh}/guides/pipeline.md. */
class PipelineOrderGuideTest {

    @Test
    void orderMovesTheBreakerOutsideTheRetry() throws IOException {
        ResilienceRegistry registry = ResilienceRegistry.builder().build();
        LegacyGeocoder legacyGeocoder = new LegacyGeocoder();
        // tag::pipeline-order[]
        Pipeline<String> geocode = Pipeline.builder(registry, "geocoder", String.class)
                .retry(r -> r.maxAttempts(3).delay(Duration.ofMillis(50)))
                .circuitBreaker()
                .order(Pipeline.Layer.CIRCUIT_BREAKER, Pipeline.Layer.RETRY)   // like @PolicyOrder({CIRCUIT_BREAKER, RETRY})
                .build();
        // end::pipeline-order[]

        assertThat(geocode.execute(() -> legacyGeocoder.city("10115"))).isEqualTo("Berlin");
        assertThat(registry.circuitBreaker("geocoder").snapshot().bufferedCalls())
                .as("the breaker, outside the retry, recorded the operation once").isEqualTo(1);
    }
}
