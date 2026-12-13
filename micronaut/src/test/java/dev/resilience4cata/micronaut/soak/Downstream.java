package dev.resilience4cata.micronaut.soak;

import dev.resilience4cata.soak.Backend;
import io.micronaut.context.annotation.Requires;
import jakarta.inject.Singleton;

/** The soak's backend, as a bean. */
@Singleton
@Requires(env = "soak")
public class Downstream extends Backend {
}
