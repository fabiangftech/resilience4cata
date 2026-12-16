package dev.resilience4cata.spring.deadlines;

import java.util.concurrent.CompletableFuture;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@RestController
class QuoteController {

    private final QuoteService quotes;

    QuoteController(QuoteService quotes) {
        this.quotes = quotes;
    }

    @GetMapping("/quotes/{sku}")
    String quote(@PathVariable String sku) {
        return quotes.quote(sku);
    }

    @GetMapping("/async-quotes/{sku}")
    CompletableFuture<String> quoteAsync(@PathVariable String sku) {
        return quotes.quoteAsync(sku); // Spring MVC answers when the future completes
    }
}
