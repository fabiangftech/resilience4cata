package dev.resilience4cata.micronaut.deadlines;

import dev.resilience4cata.DeadlineExceededException;
import io.micronaut.context.annotation.Factory;
import io.micronaut.context.annotation.Requires;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.server.exceptions.ExceptionHandler;
import jakarta.inject.Singleton;

/** The status of a request that ran out of time. */
@Requires(env = "deadlines")
@Factory
public class DeadlineHandlers {

    // tag::micronaut-request-deadline-status[]
    @Singleton // a subclass of CallRejectedException: closer than its 503 handler
    ExceptionHandler<DeadlineExceededException, HttpResponse<?>> outOfTime() {
        return (request, e) -> HttpResponse.status(HttpStatus.GATEWAY_TIMEOUT).body(e.getMessage());
    }
    // end::micronaut-request-deadline-status[]
}
