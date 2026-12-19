package dev.resilience4cata.loadtest.r4j;

import dev.resilience4cata.loadtest.common.Settings;
import java.util.Map;
import java.util.TreeMap;

/**
 * The properties that configure Resilience4j's {@code downstream} instances in its Spring Boot and Micronaut
 * integrations (both read the same keys), derived from {@link Settings}. The properties files of those services
 * repeat them as text; their tests check the files against this map, so the settings cannot drift apart.
 */
public final class R4jProperties {

    private R4jProperties() {
    }

    /**
     * The expected properties.
     *
     * @return key to value, sorted by key
     */
    public static Map<String, String> expected() {
        Map<String, String> p = new TreeMap<>();
        String retry = "resilience4j.retry.instances.downstream.";
        p.put(retry + "max-attempts", String.valueOf(Settings.MAX_ATTEMPTS));
        p.put(retry + "wait-duration", Settings.RETRY_DELAY);
        p.put(retry + "retry-exceptions", "dev.resilience4cata.loadtest.common.DownstreamException,java.util.concurrent.TimeoutException");
        String breaker = "resilience4j.circuitbreaker.instances.downstream.";
        p.put(breaker + "sliding-window-type", "COUNT_BASED");
        p.put(breaker + "sliding-window-size", String.valueOf(Settings.WINDOW_SIZE));
        p.put(breaker + "minimum-number-of-calls", String.valueOf(Settings.MINIMUM_CALLS));
        p.put(breaker + "failure-rate-threshold", String.valueOf(Settings.FAILURE_RATE));
        p.put(breaker + "wait-duration-in-open-state", Settings.WAIT_IN_OPEN);
        p.put(breaker + "permitted-number-of-calls-in-half-open-state", String.valueOf(Settings.HALF_OPEN_CALLS));
        p.put(breaker + "ignore-exceptions", "io.github.resilience4j.bulkhead.BulkheadFullException");
        p.put(breaker + "writable-stack-trace-enabled", "false");
        String timeLimiter = "resilience4j.timelimiter.instances.downstream.";
        p.put(timeLimiter + "timeout-duration", Settings.TIMEOUT);
        p.put(timeLimiter + "cancel-running-future", "true");
        String bulkhead = "resilience4j.bulkhead.instances.downstream.";
        p.put(bulkhead + "max-concurrent-calls", String.valueOf(Settings.MAX_CONCURRENT));
        p.put(bulkhead + "max-wait-duration", "0ms");
        p.put(bulkhead + "writable-stack-trace-enabled", "false");
        return p;
    }
}
