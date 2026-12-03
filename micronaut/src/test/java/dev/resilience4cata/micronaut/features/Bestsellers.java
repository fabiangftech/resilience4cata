package dev.resilience4cata.micronaut.features;

import io.micronaut.context.annotation.Requires;
import jakarta.inject.Singleton;
import java.util.List;

/** What the recommendations fall back to: a local list in a real application too. */
@Singleton
@Requires(env = "features")
public class Bestsellers {

    public List<String> top(int count) {
        return List.of("sku-1", "sku-2", "sku-3", "sku-4").subList(0, count);
    }
}
