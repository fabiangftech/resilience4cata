package dev.resilience4cata.micronaut.deadlines;

import io.micronaut.context.annotation.Requires;
import io.micronaut.http.MediaType;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;
import java.util.concurrent.CompletableFuture;

@Requires(env = "deadlines")
// tag::micronaut-request-deadline-controller[]
@Controller(value = "/quotes", produces = MediaType.TEXT_PLAIN)
@ExecuteOn(TaskExecutors.BLOCKING)
@RequestDeadline   // every action runs inside the request's deadline
public class QuoteController {

    private final QuoteService quotes;

    public QuoteController(QuoteService quotes) {
        this.quotes = quotes;
    }

    @Get("/{sku}")
    String quote(String sku) {
        return quotes.quote(sku);
    }

    @Get("/async/{sku}")
    CompletableFuture<String> quoteAsync(String sku) {
        return quotes.quoteAsync(sku);   // later attempts, on other threads, keep the deadline
    }
}
// end::micronaut-request-deadline-controller[]
