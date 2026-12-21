package dev.resilience4cata.quarkus.deployment.fixtures;

import dev.resilience4cata.annotation.CircuitBreaker;
import jakarta.inject.Singleton;

/**
 * For the automatic half-open tests: two breakers that two failures open for 30 seconds, {@code switchboard} (which
 * the tests' configuration gives {@code auto-half-open}) and {@code hotline} (which it does not).
 */
@Singleton
public class Switchboard {

    @CircuitBreaker(name = "switchboard", minimumCalls = 2, windowSize = 2, waitInOpen = "30s")
    public String connect(String line) {
        return answer(line);
    }

    @CircuitBreaker(name = "hotline", minimumCalls = 2, windowSize = 2, waitInOpen = "30s")
    public String hotline(String line) {
        return answer(line);
    }

    private static String answer(String line) {
        if (line.isEmpty()) {
            throw new IllegalArgumentException("no line");
        }
        return "connected " + line;
    }
}
