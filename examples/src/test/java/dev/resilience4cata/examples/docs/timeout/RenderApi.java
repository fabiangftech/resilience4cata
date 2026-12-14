package dev.resilience4cata.examples.docs.timeout;

import dev.resilience4cata.CallTimeoutException;
import dev.resilience4cata.annotation.Fallback;
import dev.resilience4cata.annotation.Retry;
import dev.resilience4cata.annotation.Timeout;
import java.io.IOException;

/** Step 3: a timeout with a retry that does not repeat it, and a fallback that answers it. */
public interface RenderApi {

    // tag::timeout-step-3[]
    @Fallback(method = "renderLater")
    @Retry(maxAttempts = 3, delay = "200ms", abortOn = CallTimeoutException.class)
    @Timeout("2s")
    String render(String reportId) throws IOException;

    default String renderLater(String reportId, CallTimeoutException slow) {
        return "report " + reportId + " will be emailed when ready";
    }
    // end::timeout-step-3[]
}
