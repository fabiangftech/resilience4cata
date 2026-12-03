package dev.resilience4cata.spring.features;

import dev.resilience4cata.annotation.Hedge;
import dev.resilience4cata.spring.features.Backends.PriceReplicas;
import java.util.concurrent.CompletableFuture;
import org.springframework.stereotype.Service;

// tag::spring-feature-hedge[]
@Service
public class PriceService {

    private final PriceReplicas replicas;

    public PriceService(PriceReplicas replicas) {
        this.replicas = replicas;
    }

    @Hedge(name = "prices", delay = "50ms")   // a read: safe to send twice
    public CompletableFuture<String> price(String sku) {
        return replicas.price(sku);
    }
}
// end::spring-feature-hedge[]
