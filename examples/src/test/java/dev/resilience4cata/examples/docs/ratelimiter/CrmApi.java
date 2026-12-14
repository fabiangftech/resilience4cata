package dev.resilience4cata.examples.docs.ratelimiter;

import dev.resilience4cata.annotation.RateLimiter;

/** Step 2: a partner's per-minute quota, shared by two methods. */
public interface CrmApi {

    // tag::rate-limiter-step-2[]
    @RateLimiter(name = "crm", permits = 120, period = "60s", maxWait = "2s")
    String findContact(String email);

    @RateLimiter(name = "crm", permits = 120, period = "60s", maxWait = "2s")
    String updateContact(String email, String phone);
    // end::rate-limiter-step-2[]
}
