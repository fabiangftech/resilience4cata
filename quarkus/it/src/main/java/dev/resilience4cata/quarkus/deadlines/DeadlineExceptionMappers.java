package dev.resilience4cata.quarkus.deadlines;

import dev.resilience4cata.DeadlineExceededException;
import jakarta.ws.rs.core.Response;
import org.jboss.resteasy.reactive.server.ServerExceptionMapper;

/** The status of a request that ran out of time. */
public class DeadlineExceptionMappers {

    // tag::quarkus-request-deadline-status[]
    @ServerExceptionMapper // a subclass of CallRejectedException: closer than its 503 mapper
    public Response outOfTime(DeadlineExceededException e) {
        return Response.status(504).entity("out of time").build();
    }
    // end::quarkus-request-deadline-status[]
}
