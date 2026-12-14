package dev.resilience4cata.examples.docs.retry;

import dev.resilience4cata.annotation.Retry;
import java.io.IOException;
import java.net.UnknownHostException;

/** Step 2: values tuned for a flaky network. */
public interface LabelApi {

    // tag::retry-step-2[]
    @Retry(name = "labels", maxAttempts = 6, delay = "250ms", maxDuration = "2s",
            retryOn = IOException.class, abortOn = UnknownHostException.class)
    byte[] label(String parcelId) throws IOException;
    // end::retry-step-2[]
}
