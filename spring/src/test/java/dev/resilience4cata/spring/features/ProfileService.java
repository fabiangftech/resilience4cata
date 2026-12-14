package dev.resilience4cata.spring.features;

import dev.resilience4cata.annotation.Fallback;
import dev.resilience4cata.annotation.Retry;
import dev.resilience4cata.spring.features.CombinedBackends.ProfileClient;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.ResourceAccessException;

@Service
public class ProfileService {

    private final ProfileClient profiles;

    public ProfileService(ProfileClient profiles) {
        this.profiles = profiles;
    }

    // tag::spring-feature-fallback-combined[]
    @Fallback(method = "guestProfile", skipOn = HttpClientErrorException.class)
    @Retry(name = "profiles", maxAttempts = 3, delay = "100ms", retryOn = ResourceAccessException.class)
    public String profile(String userId) {
        return profiles.profile(userId);
    }

    protected String guestProfile(String userId, Exception lastFailure) {
        return "guest profile";          // after the last attempt, with its failure
    }
    // end::spring-feature-fallback-combined[]
}
