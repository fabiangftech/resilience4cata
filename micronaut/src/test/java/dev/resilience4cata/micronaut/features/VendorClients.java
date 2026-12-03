package dev.resilience4cata.micronaut.features;

import io.micronaut.context.annotation.Factory;
import io.micronaut.context.annotation.Requires;
import jakarta.inject.Singleton;

/** Makes the vendor's client a bean, as an application would. */
@Factory
@Requires(env = "features")
public class VendorClients {

    @Singleton
    LegacyRatesClient legacyRatesClient(RemoteApi api) {
        return new LegacyRatesClient(api);
    }
}
