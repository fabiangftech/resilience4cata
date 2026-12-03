package dev.resilience4cata.spring.features;

import dev.resilience4cata.annotation.AdaptiveLimit;
import dev.resilience4cata.spring.features.Backends.SearchBackend;
import java.util.List;
import org.springframework.stereotype.Service;

// tag::spring-feature-adaptive-limit[]
@Service
public class SearchService {

    private final SearchBackend backend;

    public SearchService(SearchBackend backend) {
        this.backend = backend;
    }

    @AdaptiveLimit(name = "search")   // a shared cluster: its capacity changes with everyone's load
    public List<String> search(String query) {
        return backend.search(query);
    }
}
// end::spring-feature-adaptive-limit[]
