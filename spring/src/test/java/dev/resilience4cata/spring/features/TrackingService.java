package dev.resilience4cata.spring.features;

import dev.resilience4cata.CallTimeoutException;
import dev.resilience4cata.annotation.Retry;
import dev.resilience4cata.annotation.Timeout;
import dev.resilience4cata.spring.features.CombinedBackends.TrackingClient;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;

@Service
public class TrackingService {

    private final TrackingClient carrier;

    public TrackingService(TrackingClient carrier) {
        this.carrier = carrier;
    }

    // tag::spring-feature-retry-combined[]
    @Retry(name = "tracking", maxAttempts = 3, delay = "200ms",
            retryOn = {ResourceAccessException.class, HttpServerErrorException.class, CallTimeoutException.class})
    @Timeout("1s")   // per attempt: a hung attempt is cut and the next one starts
    public String track(String parcelId) {
        return carrier.track(parcelId);
    }
    // end::spring-feature-retry-combined[]
}
