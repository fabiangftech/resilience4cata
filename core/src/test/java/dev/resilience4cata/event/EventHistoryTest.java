package dev.resilience4cata.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.resilience4cata.CircuitBreakerState;
import dev.resilience4cata.Pipeline;
import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.Ticker;
import java.io.IOException;
import java.lang.reflect.RecordComponent;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class EventHistoryTest {

    private static RetryEvent.Retrying retrying(String id, long nanoTime) {
        return new RetryEvent.Retrying(id, nanoTime, 1, Duration.ofMillis(200), new IOException("down"));
    }

    @Test
    void aCapacityBelowOneIsRejected() {
        assertThatThrownBy(() -> EventHistory.create(0)).isInstanceOf(IllegalArgumentException.class)
                .hasMessage("[R4C-REG-001] Invalid event history config: capacity must be at least 1, was 0");
    }

    @Test
    void keepsTheLastEventsOfEachInstanceOldestFirst() {
        EventHistory history = EventHistory.create(3);
        for (int i = 1; i <= 5; i++) {
            history.onEvent(retrying("a", i));
        }
        history.onEvent(retrying("b", 10));

        assertThat(history.events("a")).extracting(ResilienceEvent::nanoTime).containsExactly(3L, 4L, 5L);
        assertThat(history.events("b")).extracting(ResilienceEvent::nanoTime).containsExactly(10L);
        assertThat(history.events("unknown")).isEmpty();
        assertThat(history.ids()).containsExactly("a", "b");
        assertThat(history.capacity()).isEqualTo(3);
    }

    @Test
    void eventsWrittenOutOfTimeOrderAreReadInTimeOrder() {
        // Two threads: the one that stamped its event first can write it second.
        EventHistory history = EventHistory.create(3);
        history.onEvent(retrying("a", 20));
        history.onEvent(retrying("a", 10));
        history.onEvent(retrying("a", 30));

        assertThat(history.events("a")).extracting(ResilienceEvent::nanoTime).containsExactly(10L, 20L, 30L);
        assertThat(history).hasToString("EventHistory[capacity=3, instances=1]");
    }

    @Test
    void eventsAtTheSameTimeKeepTheirOrder() {
        EventHistory history = EventHistory.create(3);
        List<ResilienceEvent> published = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            ResilienceEvent event = new RetryEvent.Retrying("a", 7, i, Duration.ZERO, null);
            published.add(event);
            history.onEvent(event);
        }

        assertThat(history.events("a")).containsExactlyElementsOf(published.subList(2, 5));
    }

    @Test
    void everyInstanceTogetherInTimeOrder() {
        EventHistory history = EventHistory.create(2);
        history.onEvent(retrying("b", 2));
        history.onEvent(retrying("a", 1));
        history.onEvent(retrying("a", 3));

        assertThat(history.events()).extracting(e -> e.id() + e.nanoTime()).containsExactly("a1", "b2", "a3");
    }

    @Test
    void mapsDateEventsByTheirDistanceFromNow() {
        AtomicLong now = new AtomicLong(5_000_000_000L);
        EventHistory history = EventHistory.create(5, ticker(now),
                InstantSource.fixed(Instant.parse("2026-12-06T12:00:00Z")));
        history.onEvent(new CircuitBreakerEvent.StateTransition("payments", 3_500_000_000L,
                CircuitBreakerState.CLOSED, CircuitBreakerState.OPEN));
        history.onEvent(retrying("other", 4_000_000_000L));

        assertThat(history.toMap("payments")).isEqualTo(Map.of("events", List.of(Map.of(
                "id", "payments", "type", "CircuitBreaker.StateTransition", "time", "2026-12-06T11:59:58.500Z",
                "from", "CLOSED", "to", "OPEN"))));
        Map<String, Object> retry = new LinkedHashMap<>();
        retry.put("id", "other");
        retry.put("type", "Retry.Retrying");
        retry.put("time", "2026-12-06T11:59:59Z");
        retry.put("attempt", 1);
        retry.put("delay", "PT0.2S");
        retry.put("failure", Map.of("type", "java.io.IOException", "message", "down"));
        assertThat(((List<?>) history.toMap().get("events"))).hasSize(2).last().isEqualTo(retry);
        assertThat(new ArrayList<>(retry.keySet())).isEqualTo(new ArrayList<>(
                ((Map<?, ?>) ((List<?>) history.toMap().get("events")).get(1)).keySet()));
        assertThat(history.toMap("nobody")).isEqualTo(Map.of("events", List.of()));
    }

    @Test
    void aMissingFailureIsNull() {
        Map<String, Object> map = EventHistory.toMap(new RetryEvent.Retrying("a", 0, 1, Duration.ZERO, null), Instant.EPOCH);

        assertThat(map).containsEntry("failure", null);
    }

    /** Every component of every event record is in its map, in declaration order, after id, type and time. */
    @Test
    void everyEventTypeAndComponentIsMapped() throws Exception {
        List<Class<?>> records = records();
        assertThat(records).hasSizeGreaterThanOrEqualTo(14);
        for (Class<?> type : records) {
            ResilienceEvent event = sample(type);
            Map<String, Object> map = EventHistory.toMap(event, Instant.EPOCH);
            List<String> expected = new ArrayList<>(List.of("id", "type", "time"));
            for (RecordComponent component : type.getRecordComponents()) {
                if (!component.getName().equals("id") && !component.getName().equals("nanoTime")) {
                    expected.add(component.getName());
                }
            }
            assertThat(new ArrayList<>(map.keySet())).as(type.getName()).isEqualTo(expected);
            assertThat((String) map.get("type")).as(type.getName())
                    .isEqualTo(type.getEnclosingClass().getSimpleName().replace("Event", "") + "." + type.getSimpleName());
        }
    }

    @Test
    void recordsWhatARegistryPublishes() {
        EventHistory history = EventHistory.create(10);
        ResilienceRegistry registry = ResilienceRegistry.builder()
                .retry("fast", r -> r.maxAttempts(2).delay(Duration.ZERO))
                .listen(ResilienceEvent.class, history)
                .build();
        Pipeline<String> pipeline = Pipeline.builder(registry, "lookup", String.class).retry("fast").build();

        assertThatThrownBy(() -> pipeline.execute(() -> {
            throw new IllegalStateException("boom");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(history.events("lookup")).extracting(e -> e.getClass().getSimpleName())
                .containsExactly("Retrying", "GaveUp");
    }

    /** The event records, through the sealed hierarchy. */
    static List<Class<?>> records() {
        List<Class<?>> records = new ArrayList<>();
        for (Class<?> policy : ResilienceEvent.class.getPermittedSubclasses()) {
            for (Class<?> type : policy.getPermittedSubclasses()) {
                records.add(type);
            }
        }
        return records;
    }

    /** An instance of an event record with a value of each component's type. */
    static ResilienceEvent sample(Class<?> type) throws Exception {
        RecordComponent[] components = type.getRecordComponents();
        Class<?>[] types = new Class<?>[components.length];
        Object[] values = new Object[components.length];
        for (int i = 0; i < components.length; i++) {
            Class<?> t = components[i].getType();
            types[i] = t;
            if (t == String.class) {
                values[i] = "sample";
            } else if (t == long.class) {
                values[i] = 0L;
            } else if (t == int.class) {
                values[i] = 1;
            } else if (t == Duration.class) {
                values[i] = Duration.ofMillis(5);
            } else if (t.isEnum()) {
                values[i] = t.getEnumConstants()[0];
            } else if (t == Throwable.class) {
                values[i] = new IOException("sample");
            } else {
                throw new AssertionError("no sample value for " + t + " in " + type);
            }
        }
        return (ResilienceEvent) type.getDeclaredConstructor(types).newInstance(values);
    }

    @Test
    void aRegistryTellsWhetherItCallsTheHistory() {
        EventHistory history = EventHistory.create(1);
        assertThat(ResilienceRegistry.builder().listen(ResilienceEvent.class, history).build().hasListener(history)).isTrue();
        assertThat(ResilienceRegistry.builder().listen("one", RetryEvent.class, history).build().hasListener(history))
                .isTrue();
        assertThat(ResilienceRegistry.builder().build().hasListener(history)).isFalse();
        assertThat(ResilienceRegistry.builder().listen(ResilienceEvent.class, e -> { }).build().hasListener(history))
                .isFalse();
    }

    private static Ticker ticker(AtomicLong now) {
        return new Ticker() {
            @Override
            public long read() {
                return now.get();
            }

            @Override
            public void sleep(long nanos) {
                now.addAndGet(nanos);
            }

            @Override
            public Future<?> schedule(long delayNanos, Runnable task) {
                throw new UnsupportedOperationException();
            }

            @Override
            public void onAdvance(java.util.function.LongConsumer listener) {
                // never advances by itself
            }
        };
    }
}
