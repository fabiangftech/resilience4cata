package dev.resilience4cata.examples.docs.combining;

import static dev.resilience4cata.annotation.Layer.CIRCUIT_BREAKER;
import static dev.resilience4cata.annotation.Layer.RETRY;

import dev.resilience4cata.CallNotPermittedException;
import dev.resilience4cata.annotation.Fallback;
import dev.resilience4cata.annotation.PolicyOrder;
import dev.resilience4cata.annotation.Retry;

// tag::combining-bundle-usage[]
@PartnerCall
public interface PaymentsApi {

    @Fallback(method = "pending")
    String status(String paymentId);

    @Retry(maxAttempts = 1)                  // never repeat a charge: the bundle's retry, one attempt
    String charge(String orderId);

    @PolicyOrder({CIRCUIT_BREAKER, RETRY})   // the breaker counts each refund once, not each attempt
    String refund(String paymentId);

    default String pending(String paymentId, CallNotPermittedException open) {
        return "pending";                    // only while the breaker is open
    }
}
// end::combining-bundle-usage[]
