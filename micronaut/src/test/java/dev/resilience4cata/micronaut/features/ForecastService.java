package dev.resilience4cata.micronaut.features;

import dev.resilience4cata.annotation.Retry;
import dev.resilience4cata.annotation.TimeBudget;
import dev.resilience4cata.annotation.Timeout;
import io.micronaut.context.annotation.Requires;
import jakarta.inject.Singleton;

@Requires(env = "features")
// tag::micronaut-feature-timeout-combined[]
@Singleton
public class ForecastService {

    private final RemoteApi weather;

    public ForecastService(RemoteApi weather) {
        this.weather = weather;
    }

    @TimeBudget("3s")                         // 2 × 1s + a wait of 500ms = 2.5s: checked when it compiles
    @Retry(maxAttempts = 2, delay = "500ms")
    @Timeout("1s")                            // per attempt
    public String forecast(String city) {
        return weather.get("/forecast/" + city);
    }
}
// end::micronaut-feature-timeout-combined[]
