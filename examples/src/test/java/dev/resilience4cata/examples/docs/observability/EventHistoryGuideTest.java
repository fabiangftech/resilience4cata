package dev.resilience4cata.examples.docs.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.Resilient;
import dev.resilience4cata.event.EventHistory;
import dev.resilience4cata.event.ResilienceEvent;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * The event history of {@code docs/en/guides/observability.md}. Apart from {@link ObservabilityGuideTest}, which also
 * compiles against the baseline release: this API is from 1.4.0.
 */
class EventHistoryGuideTest {

    private final PaymentGateway delegate = order -> {
        throw new IllegalStateException("payment provider down");
    };

    @Test
    void keepsTheLastEventsOfEachInstance() {
        // tag::observability-history[]
        EventHistory history = EventHistory.create(50); // the last 50 events of each instance id
        ResilienceRegistry registry = ResilienceRegistry.builder()
                .listen(ResilienceEvent.class, history)
                .build();
        // end::observability-history[]
        PaymentGateway payments = Resilient.of(PaymentGateway.class, delegate, registry);
        assertThatThrownBy(() -> payments.charge("o-1")).isInstanceOf(IllegalStateException.class);

        // tag::observability-history-read[]
        List<ResilienceEvent> recent = history.events("payments"); // oldest first
        Map<String, Object> json = history.toMap("payments"); // {"events": [{"id": ..., "type": ..., "time": ...}]}
        // end::observability-history-read[]
        assertThat(recent).extracting(event -> event.getClass().getSimpleName()).contains("Retrying", "GaveUp");
        assertThat(json.get("events").toString()).contains("type=Retry.Retrying", "type=Retry.GaveUp");
    }
}
