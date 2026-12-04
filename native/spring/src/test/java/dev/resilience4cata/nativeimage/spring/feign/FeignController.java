package dev.resilience4cata.nativeimage.spring.feign;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/** Calls {@link FeignPrices}: its answer, or the simple name of what it threw. */
@RestController
public class FeignController {

    private final FeignPrices prices;

    FeignController(FeignPrices prices) {
        this.prices = prices;
    }

    @GetMapping("/feign/bean")
    String bean() {
        return prices.getClass().getName();
    }

    @GetMapping("/feign/prices/{sku}")
    ResponseEntity<String> price(@PathVariable String sku) {
        try {
            return ResponseEntity.ok(prices.price(sku));
        } catch (RuntimeException e) {
            return ResponseEntity.internalServerError().body(e.getClass().getSimpleName());
        }
    }
}
