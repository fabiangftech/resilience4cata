package dev.resilience4cata.examples;

import dev.resilience4cata.event.EventHistory;
import dev.resilience4cata.event.ResilienceEvent;
import java.io.IOException;
import java.lang.reflect.RecordComponent;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

/**
 * The JSON of each event in the {@code resilience4cataevents} endpoints and the Quarkus Dev UI,
 * {@link EventHistory#toMap(ResilienceEvent, Instant)}: {@code <type> <path> <JSON type>} for a sample of every event
 * record. Apart from {@link ContractTest}, which also compiles against the baseline release: this API is from 1.4.0.
 */
class EventJsonContractTest {

    @Test
    void eventJson() throws Exception {
        Set<String> lines = new TreeSet<>();
        for (Class<?> policy : ResilienceEvent.class.getPermittedSubclasses()) {
            for (Class<?> type : policy.getPermittedSubclasses()) {
                Set<String> paths = new TreeSet<>();
                ContractTest.flatten("", EventHistory.toMap(sample(type), Instant.EPOCH), paths);
                String name = policy.getSimpleName().replaceFirst("Event$", "") + "." + type.getSimpleName();
                paths.forEach(path -> lines.add(name + " " + path));
            }
        }
        Contract.check("event-json.txt", lines);
    }

    /** An event with a value of each component's type, and a failure where it may have one. */
    private static ResilienceEvent sample(Class<?> type) throws Exception {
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
}
