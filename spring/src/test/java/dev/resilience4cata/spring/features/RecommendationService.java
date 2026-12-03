package dev.resilience4cata.spring.features;

import dev.resilience4cata.annotation.CircuitBreaker;
import dev.resilience4cata.annotation.Fallback;
import dev.resilience4cata.spring.features.Backends.PopularItems;
import dev.resilience4cata.spring.features.Backends.RecommendationClient;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpClientErrorException;

// tag::spring-feature-fallback[]
@Service
public class RecommendationService {

    private final RecommendationClient recommendations;
    private final PopularItems popular;

    public RecommendationService(RecommendationClient recommendations, PopularItems popular) {
        this.recommendations = recommendations;
        this.popular = popular;
    }

    @Fallback(method = "popularItems", skipOn = HttpClientErrorException.class)   // a 4xx is a bug: let it through
    @CircuitBreaker(name = "recommendations")
    public List<String> forUser(String userId) {
        return recommendations.forUser(userId);
    }

    protected List<String> popularItems(String userId, Exception failure) {
        return popular.top(3);   // runs on the bean, with its injected fields
    }
}
// end::spring-feature-fallback[]
