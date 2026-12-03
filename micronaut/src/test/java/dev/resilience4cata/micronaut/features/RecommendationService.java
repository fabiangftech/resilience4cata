package dev.resilience4cata.micronaut.features;

import dev.resilience4cata.annotation.Fallback;
import dev.resilience4cata.annotation.Retry;
import io.micronaut.context.annotation.Requires;
import jakarta.inject.Singleton;
import java.util.List;

@Requires(env = "features")
// tag::micronaut-feature-fallback[]
@Singleton
public class RecommendationService {

    private final RemoteApi recommender;
    private final Bestsellers bestsellers; // another bean: the fallback can use it

    public RecommendationService(RemoteApi recommender, Bestsellers bestsellers) {
        this.recommender = recommender;
        this.bestsellers = bestsellers;
    }

    @Retry(maxAttempts = 2)
    @Fallback(method = "bestsellers", skipOn = IllegalArgumentException.class) // a bad request stays an error
    public List<String> forCustomer(String customer) {
        if (customer.isBlank()) {
            throw new IllegalArgumentException("customer is blank");
        }
        return List.of(recommender.get("/recommendations/" + customer));
    }

    protected List<String> bestsellers(String customer, Exception failure) {
        return bestsellers.top(3);
    }
}
// end::micronaut-feature-fallback[]
