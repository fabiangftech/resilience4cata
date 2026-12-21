package dev.resilience4cata.spring.attempts;

import dev.resilience4cata.annotation.CircuitBreaker;

/** An annotated class with a breaker that two failures open for 30 seconds. */
public class Switchboard {

    @CircuitBreaker(name = "switchboard", minimumCalls = 2, windowSize = 2, waitInOpen = "30s")
    public String connect(String line) {
        if (line.isEmpty()) {
            throw new IllegalArgumentException("no line");
        }
        return "connected " + line;
    }
}
