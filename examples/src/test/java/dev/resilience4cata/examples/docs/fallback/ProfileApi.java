package dev.resilience4cata.examples.docs.fallback;

import dev.resilience4cata.annotation.Fallback;

/** Step 2: only the failures that mean the dependency failed. */
public interface ProfileApi {

    // tag::fallback-step-2[]
    @Fallback(method = "guestProfile", skipOn = IllegalArgumentException.class)
    String profile(String userId);

    default String guestProfile(String userId, RuntimeException failure) {
        return "guest";
    }
    // end::fallback-step-2[]
}
