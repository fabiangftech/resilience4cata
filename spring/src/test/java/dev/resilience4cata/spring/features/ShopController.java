package dev.resilience4cata.spring.features;

import java.util.concurrent.CompletableFuture;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/** The guide's beans behind Spring MVC endpoints, so that their rejections reach {@link ResilienceErrors}. */
@RestController
class ShopController {

    private final PartnerCatalog partners;
    private final InventoryService inventory;
    private final ReportService reports;
    private final ExchangeRates rates;

    ShopController(PartnerCatalog partners, InventoryService inventory, ReportService reports, ExchangeRates rates) {
        this.partners = partners;
        this.inventory = inventory;
        this.reports = reports;
        this.rates = rates;
    }

    @GetMapping("/partners/{sku}")
    String partner(@PathVariable String sku) {
        return partners.lookup(sku);
    }

    @GetMapping("/stock/{sku}")
    String stock(@PathVariable String sku) {
        return String.valueOf(inventory.stock(sku));
    }

    @GetMapping("/reports/{id}")
    String report(@PathVariable String id) {
        return reports.render(id);
    }

    @GetMapping("/rates/{currency}")
    CompletableFuture<String> rate(@PathVariable String currency) {
        return rates.rateAsync(currency); // Spring MVC answers when the future completes
    }
}
