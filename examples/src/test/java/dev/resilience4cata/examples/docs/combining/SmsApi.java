package dev.resilience4cata.examples.docs.combining;

import dev.resilience4cata.RateLimitExceededException;
import dev.resilience4cata.annotation.Fallback;
import dev.resilience4cata.annotation.RateLimiter;

/** A partner's quota: a rate limiter that waits a little, then a fallback. */
public interface SmsApi {

    // tag::combining-rate-limiter[]
    @RateLimiter(name = "sms", permits = 10, period = "1s", maxWait = "500ms")
    @Fallback(method = "sendLater")
    String send(String phone, String text);

    default String sendLater(String phone, String text, RateLimitExceededException limited) {
        return "queued for " + phone;
    }
    // end::combining-rate-limiter[]
}
