package dev.resilience4cata.event;

import dev.resilience4cata.Ticker;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.function.LongSupplier;
import org.jspecify.annotations.Nullable;

/**
 * The last events of each policy instance, for the Spring Boot, Micronaut and Quarkus event endpoints or your own.
 * A listener: register it for every event, and read it at any time.
 *
 * <pre>{@code
 * EventHistory history = EventHistory.create(100);
 * ResilienceRegistry registry = ResilienceRegistry.builder()
 *         .listen(ResilienceEvent.class, history)
 *         .build();
 * ...
 * List<ResilienceEvent> last = history.events("payments");
 * }</pre>
 *
 * <p><b>Cost.</b> Policies create events only when a listener is registered, so registering this one is what makes
 * them allocate. Recording one then takes a counter increment and an array write, with no lock and no further
 * allocation (the first event of an instance creates its buffer). The events are kept as they are, including the
 * exceptions some of them carry ({@link RetryEvent.Retrying#failure()} and others) with their stack traces, until
 * newer events of the same instance replace them: at most {@code capacity} events per instance.
 *
 * <p><b>Reading</b> never blocks the calls that publish. It is a best-effort view: an event published while it is
 * being read may be missing from that read, and the events are ordered by {@link ResilienceEvent#nanoTime()}.
 *
 * @since 1.4.0
 */
public final class EventHistory implements EventListener<ResilienceEvent> {

    private final int capacity;
    private final LongSupplier nanoTime;
    private final InstantSource clock;
    private final ConcurrentHashMap<String, Ring> rings = new ConcurrentHashMap<>();

    private EventHistory(int capacity, LongSupplier nanoTime, InstantSource clock) {
        if (capacity < 1) {
            // R4C-REG-001, as ErrorCode.invalidValue writes it: that class is in another package
            throw new IllegalArgumentException("[R4C-REG-001] Invalid event history config: capacity must be at least 1,"
                    + " was " + capacity);
        }
        this.capacity = capacity;
        this.nanoTime = nanoTime;
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * A history of the last {@code capacity} events of each instance, for a registry on the system clock.
     *
     * @param capacity the events kept per instance; at least 1
     * @return the history, to register with {@code ResilienceRegistry.Builder.listen(ResilienceEvent.class, ...)}
     * @throws IllegalArgumentException {@code R4C-REG-001} if {@code capacity} is below 1
     */
    public static EventHistory create(int capacity) {
        return new EventHistory(capacity, System::nanoTime, InstantSource.system());
    }

    /**
     * A history for a registry with its own ticker, such as a test's manual clock: {@link #toMap()} dates each event
     * by its distance from {@code ticker}'s present on {@code clock}.
     *
     * @param capacity the events kept per instance; at least 1
     * @param ticker the registry's ticker, which the events' {@link ResilienceEvent#nanoTime()} come from
     * @param clock the wall clock the dates are on
     * @return the history
     * @throws IllegalArgumentException {@code R4C-REG-001} if {@code capacity} is below 1
     */
    public static EventHistory create(int capacity, Ticker ticker, InstantSource clock) {
        Objects.requireNonNull(ticker, "ticker");
        return new EventHistory(capacity, ticker::read, clock);
    }

    /**
     * The events kept per instance.
     *
     * @return the capacity
     */
    public int capacity() {
        return capacity;
    }

    @Override
    public void onEvent(ResilienceEvent event) {
        Ring ring = rings.get(event.id());
        if (ring == null) {
            ring = newRing(event.id());
        }
        ring.add(event);
    }

    private Ring newRing(String id) {
        return rings.computeIfAbsent(id, k -> new Ring(capacity));
    }

    /**
     * The ids of the instances that have published an event, sorted.
     *
     * @return the ids
     */
    public Set<String> ids() {
        return new TreeSet<>(rings.keySet());
    }

    /**
     * The last events of one instance, oldest first; empty if it has published none.
     *
     * @param id the instance id: its {@code name}, or the derived {@code <type>#<method>(<parameter types>)}
     * @return at most {@link #capacity()} events
     */
    public List<ResilienceEvent> events(String id) {
        Ring ring = rings.get(Objects.requireNonNull(id, "id"));
        return ring == null ? List.of() : ring.read();
    }

    /**
     * The last events of every instance, oldest first.
     *
     * @return at most {@link #capacity()} events per instance
     */
    public List<ResilienceEvent> events() {
        List<ResilienceEvent> all = new ArrayList<>();
        for (Ring ring : rings.values()) {
            all.addAll(ring.read());
        }
        all.sort(Comparator.comparingLong(ResilienceEvent::nanoTime));
        return List.copyOf(all);
    }

    /**
     * Every instance's last events as maps, the shape the event endpoints serve: {@code {"events": [...]}}, oldest
     * first, each as {@link #toMap(ResilienceEvent, Instant)}.
     *
     * @return a new, mutable map
     */
    public Map<String, @Nullable Object> toMap() {
        return maps(events());
    }

    /**
     * One instance's last events as maps, as {@link #toMap()}.
     *
     * @param id the instance id
     * @return a new, mutable map; its list is empty if the instance has published no event
     */
    public Map<String, @Nullable Object> toMap(String id) {
        return maps(events(id));
    }

    private Map<String, @Nullable Object> maps(List<ResilienceEvent> events) {
        long nowNanos = nanoTime.getAsLong();
        Instant now = clock.instant();
        List<Map<String, @Nullable Object>> list = new ArrayList<>(events.size());
        for (ResilienceEvent event : events) {
            list.add(toMap(event, now.minusNanos(nowNanos - event.nanoTime())));
        }
        Map<String, @Nullable Object> map = new LinkedHashMap<>();
        map.put("events", list);
        return map;
    }

    /**
     * One event as a map of strings, numbers and nulls, ready for any JSON encoder: {@code id}, {@code type} (the
     * policy and the record, {@code "Retry.Retrying"}), {@code time} (ISO-8601) and the event's other components in
     * declaration order. Durations are ISO-8601 strings, enums their names, an exception a map of its class name
     * ({@code type}) and {@code message}, without its stack trace. Keys may be added in minor versions, never removed
     * or renamed; an event type this version does not know has the first three only.
     *
     * @param event the event
     * @param time when it happened
     * @return a new, mutable map
     */
    public static Map<String, @Nullable Object> toMap(ResilienceEvent event, Instant time) {
        Map<String, @Nullable Object> map = new LinkedHashMap<>();
        map.put("id", event.id());
        map.put("type", type(event));
        map.put("time", time.toString());
        switch (event) {
            case CircuitBreakerEvent.StateTransition e -> {
                map.put("from", e.from().name());
                map.put("to", e.to().name());
            }
            case CircuitBreakerEvent.Rejected e -> map.put("state", e.state().name());
            case RetryEvent.Retrying e -> {
                map.put("attempt", e.attempt());
                map.put("delay", duration(e.delay()));
                map.put("failure", failure(e.failure()));
            }
            case RetryEvent.GaveUp e -> {
                map.put("attempts", e.attempts());
                map.put("reason", e.reason().name());
                map.put("failure", failure(e.failure()));
            }
            case HedgeEvent.Hedged e -> {
                map.put("attempt", e.attempt());
                map.put("reason", e.reason().name());
            }
            case HedgeEvent.Won e -> map.put("attempt", e.attempt());
            case HedgeEvent.Skipped e -> {
                map.put("attempt", e.attempt());
                map.put("reason", e.reason().name());
            }
            case HedgeEvent.Failed e -> {
                map.put("attempts", e.attempts());
                map.put("failure", failure(e.failure()));
            }
            case TimeoutEvent.TimedOut e -> map.put("timeout", duration(e.timeout()));
            case BulkheadEvent.Rejected e -> map.put("maxConcurrent", e.maxConcurrent());
            case RateLimiterEvent.Rejected e -> {
                // no other component
            }
            case AdaptiveLimitEvent.Rejected e -> map.put("limit", e.limit());
            case AdaptiveLimitEvent.LimitChanged e -> {
                map.put("from", e.from());
                map.put("to", e.to());
                map.put("windowLatency", duration(e.windowLatency()));
            }
            case FallbackEvent.Applied e -> map.put("failure", failure(e.failure()));
            default -> {
                // a newer event type: id, type and time only
            }
        }
        return map;
    }

    /** {@code "Retry.Retrying"}: the policy's event interface without {@code Event}, then the record. */
    private static String type(ResilienceEvent event) {
        Class<?> type = event.getClass();
        Class<?> policy = type.getEnclosingClass();
        if (policy == null) {
            return type.getSimpleName();
        }
        String name = policy.getSimpleName();
        return (name.endsWith("Event") ? name.substring(0, name.length() - "Event".length()) : name) + "."
                + type.getSimpleName();
    }

    private static String duration(Duration duration) {
        return duration.toString();
    }

    private static @Nullable Map<String, @Nullable Object> failure(@Nullable Throwable failure) {
        if (failure == null) {
            return null;
        }
        Map<String, @Nullable Object> map = new LinkedHashMap<>();
        map.put("type", failure.getClass().getName());
        map.put("message", failure.getMessage());
        return map;
    }

    @Override
    public String toString() {
        return "EventHistory[capacity=" + capacity + ", instances=" + rings.size() + "]";
    }

    /**
     * One instance's last events: a counter and an array written round-robin. A writer takes the next index and
     * writes its slot; a reader takes the events the slots hold, so an index taken but not yet written shows the
     * event it replaces, or nothing yet.
     */
    static final class Ring {
        private final AtomicReferenceArray<@Nullable ResilienceEvent> slots;
        private final AtomicLong next = new AtomicLong();

        Ring(int capacity) {
            slots = new AtomicReferenceArray<>(capacity);
        }

        void add(ResilienceEvent event) {
            long index = next.getAndIncrement();
            slots.setRelease((int) (index % slots.length()), event);
        }

        /** The events in the slots, distinct, in {@code nanoTime} order, then in the order they were written. */
        List<ResilienceEvent> read() {
            int length = slots.length();
            int oldest = (int) (next.get() % length); // from the oldest slot: events with equal times keep their order
            List<ResilienceEvent> events = new ArrayList<>(length);
            Map<ResilienceEvent, Boolean> seen = new IdentityHashMap<>(length);
            for (int i = 0; i < length; i++) {
                ResilienceEvent event = slots.getAcquire((oldest + i) % length);
                if (event != null && seen.put(event, Boolean.TRUE) == null) {
                    events.add(event);
                }
            }
            events.sort(Comparator.comparingLong(ResilienceEvent::nanoTime));
            return List.copyOf(events);
        }
    }
}
