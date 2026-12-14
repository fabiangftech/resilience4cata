package dev.resilience4cata.spring.features;

import dev.resilience4cata.AdaptiveLimitFullException;
import dev.resilience4cata.annotation.AdaptiveLimit;
import dev.resilience4cata.annotation.Fallback;
import dev.resilience4cata.annotation.Timeout;
import dev.resilience4cata.spring.features.CombinedBackends.ProductIndex;
import java.util.List;
import org.springframework.stereotype.Service;

@Service
public class ProductSearchService {

    private final ProductIndex index;

    public ProductSearchService(ProductIndex index) {
        this.index = index;
    }

    // tag::spring-feature-adaptive-limit-combined[]
    @AdaptiveLimit(name = "product-search")
    @Timeout("500ms")                    // inside the limit: a timeout is a drop that lowers it
    @Fallback(method = "emptyPage")
    public List<String> search(String query) {
        return index.search(query);
    }

    protected List<String> emptyPage(String query, AdaptiveLimitFullException overloaded) {
        return List.of();                // an empty page instead of a 503
    }
    // end::spring-feature-adaptive-limit-combined[]
}
