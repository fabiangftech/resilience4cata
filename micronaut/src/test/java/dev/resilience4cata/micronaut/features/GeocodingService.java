package dev.resilience4cata.micronaut.features;

import dev.resilience4cata.annotation.RateLimiter;
import io.micronaut.context.annotation.Requires;
import jakarta.inject.Singleton;

@Requires(env = "features")
// tag::micronaut-feature-rate-limiter[]
@Singleton
public class GeocodingService {

    private final RemoteApi geocoder;

    public GeocodingService(RemoteApi geocoder) {
        this.geocoder = geocoder;
    }

    @RateLimiter(name = "geocoding", permits = 5, period = "1s") // the provider's quota, for every caller of the bean
    public String coordinates(String address) {
        return geocoder.get("/geocode/" + address);
    }
}
// end::micronaut-feature-rate-limiter[]
