package dev.resilience4cata.nativeimage.micronaut4;

import dev.resilience4cata.micronaut.ResilientBean;
import io.micronaut.context.annotation.Bean;
import jakarta.inject.Singleton;

/** The implementation, exposed as {@code Prices} and replaced by {@code Prices$Resilient}. */
@Singleton
@ResilientBean(Prices.class)
@Bean(typed = Prices.class) // Micronaut 4: next to @ResilientBean (see the Micronaut guide)
public class RemotePrices implements Prices {

    private final Warehouse warehouse;

    public RemotePrices(Warehouse warehouse) {
        this.warehouse = warehouse;
    }

    @Override
    public String price(String sku) {
        return sku + ": " + warehouse.stock(sku) * 10;
    }
}
