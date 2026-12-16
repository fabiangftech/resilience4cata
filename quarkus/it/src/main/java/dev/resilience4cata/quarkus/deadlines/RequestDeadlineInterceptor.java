package dev.resilience4cata.quarkus.deadlines;

import dev.resilience4cata.Deadline;
import jakarta.annotation.Priority;
import jakarta.inject.Inject;
import jakarta.interceptor.AroundInvoke;
import jakarta.interceptor.Interceptor;
import jakarta.interceptor.InvocationContext;
import jakarta.ws.rs.core.HttpHeaders;
import java.time.Duration;

// tag::quarkus-request-deadline-interceptor[]
@RequestDeadline
@Interceptor
@Priority(Interceptor.Priority.APPLICATION)
public class RequestDeadlineInterceptor {

    @Inject
    HttpHeaders headers;   // the current request's

    @AroundInvoke
    Object withinDeadline(InvocationContext context) throws Exception {
        String header = headers.getHeaderString("X-Request-Timeout");   // milliseconds, sent by the caller
        Duration allowed = header != null ? Duration.ofMillis(Long.parseLong(header)) : Duration.ofSeconds(2);
        return Deadline.after(allowed).call(context::proceed);   // on the thread that runs the resource method
    }
}
// end::quarkus-request-deadline-interceptor[]
