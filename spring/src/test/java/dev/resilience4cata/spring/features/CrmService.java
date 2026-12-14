package dev.resilience4cata.spring.features;

import dev.resilience4cata.annotation.RateLimiter;
import dev.resilience4cata.annotation.Retry;
import dev.resilience4cata.spring.features.CombinedBackends.CrmClient;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpServerErrorException;

@Service
public class CrmService {

    private final CrmClient crm;

    public CrmService(CrmClient crm) {
        this.crm = crm;
    }

    // tag::spring-feature-rate-limiter-combined[]
    @Retry(name = "crm", maxAttempts = 2, delay = "100ms", retryOn = HttpServerErrorException.class)
    @RateLimiter(name = "crm")   // inside the retry: every attempt takes a permit
    public String contact(String id) {
        return crm.contact(id);
    }
    // end::spring-feature-rate-limiter-combined[]
}
