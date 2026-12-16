package dev.resilience4cata.quarkus.deadlines;

import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import java.util.concurrent.CompletionStage;

// tag::quarkus-request-deadline-resource[]
@Path("/deadline-quotes")
@Produces(MediaType.TEXT_PLAIN)
@RequestDeadline   // every method runs inside the request's deadline
public class QuoteResource {

    @Inject
    QuoteService quotes;

    @GET
    @Path("/{sku}")
    public String quote(@PathParam("sku") String sku) {                   // blocking: a worker thread
        return quotes.quote(sku);
    }

    @GET
    @Path("/{sku}/async")
    public CompletionStage<String> quoteAsync(@PathParam("sku") String sku) { // later attempts keep the deadline
        return quotes.quoteAsync(sku);
    }
}
// end::quarkus-request-deadline-resource[]
