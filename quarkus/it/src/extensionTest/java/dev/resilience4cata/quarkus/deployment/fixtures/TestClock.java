package dev.resilience4cata.quarkus.deployment.fixtures;

import dev.resilience4cata.testkit.ManualClock;
import jakarta.enterprise.inject.Produces;
import jakarta.inject.Singleton;

/** The registry's clock, as the Quarkus testing guide produces it: waits and timers follow the test. */
@Singleton
public class TestClock {

    @Produces
    @Singleton
    ManualClock clock() {
        return new ManualClock();
    }
}
