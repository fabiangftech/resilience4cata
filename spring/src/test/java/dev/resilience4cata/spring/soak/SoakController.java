package dev.resilience4cata.spring.soak;

import dev.resilience4cata.soak.HttpSoak;
import org.jspecify.annotations.Nullable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** {@code GET /soak/{operation}}: puts the request's mark in the context and answers the call's outcome. */
@RestController
public class SoakController {

    private final SoakService service;
    private final ScopedQuotes scoped;

    public SoakController(SoakService service, ScopedQuotes scoped) {
        this.service = service;
        this.scoped = scoped;
    }

    @GetMapping("/soak/{operation}")
    public String call(@PathVariable String operation, @RequestParam int n,
            @RequestParam(required = false) @Nullable String mark) {
        Marks.set(mark);
        try {
            return HttpSoak.outcome(() -> switch (operation) {
                case "stock" -> service.stock(n, mark);
                case "slow" -> service.slow(n, mark);
                case "later" -> service.later(n, mark);
                case "quote" -> service.quote(n, mark);
                case "scoped" -> scoped.quote(n, mark);
                default -> throw new IllegalArgumentException(operation);
            });
        } finally {
            Marks.set(null);
        }
    }
}
