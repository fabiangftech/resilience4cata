package dev.resilience4cata.micronaut.soak;

import dev.resilience4cata.soak.HttpSoak;
import io.micronaut.context.annotation.Requires;
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.http.MediaType;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.Produces;
import io.micronaut.http.annotation.QueryValue;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;
import org.jspecify.annotations.Nullable;

/** {@code GET /soak/{operation}}: puts the request's mark in the context and answers the call's outcome. */
@Controller("/soak")
@Requires(env = "soak")
@ExecuteOn(TaskExecutors.BLOCKING)
public class SoakController {

    private final SoakService service;
    private final ScopedQuotes scoped;

    public SoakController(SoakService service, ScopedQuotes scoped) {
        this.service = service;
        this.scoped = scoped;
    }

    @Get("/{operation}")
    @Produces(MediaType.TEXT_PLAIN)
    @SuppressWarnings({"deprecation", "try"}) // propagate(): the thread-local mode; the scope is only closed
    public String call(String operation, @QueryValue int n, @QueryValue @Nullable String mark) {
        try (PropagatedContext.Scope ignored = Marks.with(mark).propagate()) {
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
