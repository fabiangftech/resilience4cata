package dev.resilience4cata.micronaut.attempts;

import dev.resilience4cata.annotation.CircuitBreaker;
import io.micronaut.context.annotation.Requires;
import jakarta.inject.Singleton;

/** An annotated class with a breaker that two failures open for 30 seconds. */
@Singleton
@Requires(env = "autohalfopen")
public class Switchboard {

    @CircuitBreaker(name = "switchboard", minimumCalls = 2, windowSize = 2, waitInOpen = "30s")
    public String connect(String line) {
        if (line.isEmpty()) {
            throw new IllegalArgumentException("no line");
        }
        return "connected " + line;
    }
}
