package dev.resilience4cata.quarkus.deployment.soak;

import dev.resilience4cata.soak.HttpSoak;
import io.opentelemetry.context.Scope;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import org.jspecify.annotations.Nullable;

/** {@code GET /soak/{operation}}, on a worker thread: puts the request's mark in the context and answers the outcome. */
@Path("/soak")
public class SoakResource {

    @Inject
    SoakService service;

    @Inject
    ScopedQuotes scoped;

    @GET
    @Path("{operation}")
    @Produces(MediaType.TEXT_PLAIN)
    @SuppressWarnings("try") // the scope is only closed
    public String call(@PathParam("operation") String operation, @QueryParam("n") int n,
            @QueryParam("mark") @Nullable String mark) {
        try (Scope ignored = Marks.with(mark)) {
            return HttpSoak.outcome(() -> switch (operation) {
                case "stock" -> service.stock(n, mark);
                case "slow" -> service.slow(n, mark);
                case "later" -> service.later(n, mark);
                case "quote" -> service.quote(n, mark);
                case "scoped" -> scoped.quote(n, mark);
                default -> throw new IllegalArgumentException(operation);
            });
        }
    }
}
