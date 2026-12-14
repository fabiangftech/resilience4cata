package dev.resilience4cata.spring.features;

import dev.resilience4cata.annotation.Fallback;
import dev.resilience4cata.annotation.Hedge;
import dev.resilience4cata.annotation.Timeout;
import dev.resilience4cata.spring.features.CombinedBackends.StockReplicas;
import java.util.concurrent.CompletableFuture;
import org.springframework.stereotype.Service;

@Service
public class StockLevelService {

    private final StockReplicas replicas;

    public StockLevelService(StockReplicas replicas) {
        this.replicas = replicas;
    }

    // tag::spring-feature-hedge-combined[]
    @Hedge(name = "stock-levels", delay = "50ms")
    @Timeout("300ms")                    // per attempt: the hedge's second attempt gets its own 300 ms
    @Fallback(method = "unknownLevel")
    public CompletableFuture<Integer> level(String sku) {
        return replicas.level(sku);
    }

    protected Integer unknownLevel(String sku, Exception failure) {
        return -1;                       // both attempts failed or timed out
    }
    // end::spring-feature-hedge-combined[]
}
