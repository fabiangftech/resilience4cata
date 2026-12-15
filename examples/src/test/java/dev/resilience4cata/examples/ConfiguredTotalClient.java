package dev.resilience4cata.examples;

import dev.resilience4cata.annotation.Timeout;

/** Two methods sharing a named config, one declaring a total, for {@link ConfiguredTotalTest}. */
public interface ConfiguredTotalClient {

    @Timeout(value = "200ms", total = "500ms", config = "shared")
    String declared();

    @Timeout(value = "200ms", config = "shared")
    String undeclared();
}
