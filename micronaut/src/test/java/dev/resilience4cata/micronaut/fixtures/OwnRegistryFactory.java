package dev.resilience4cata.micronaut.fixtures;

import dev.resilience4cata.ResilienceRegistry;
import io.micronaut.context.annotation.Factory;
import io.micronaut.context.annotation.Replaces;
import io.micronaut.context.annotation.Requires;
import jakarta.inject.Singleton;

/** An application's own registry, built without the integration's builder, so without its listeners. */
@Factory
@Requires(property = "test.own-registry", value = "true")
public class OwnRegistryFactory {

    @Singleton
    @Replaces(ResilienceRegistry.class)
    ResilienceRegistry ownRegistry() {
        return ResilienceRegistry.builder().build();
    }
}
