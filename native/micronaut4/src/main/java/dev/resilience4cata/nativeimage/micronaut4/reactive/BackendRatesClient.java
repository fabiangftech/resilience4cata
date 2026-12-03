package dev.resilience4cata.nativeimage.micronaut4.reactive;

import dev.resilience4cata.micronaut.ResilientBean;
import io.micronaut.context.annotation.Bean;
import jakarta.inject.Singleton;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/** The implementation that is wrapped with {@code RatesClient$Resilient}. */
@Singleton
@ResilientBean(RatesClient.class)
@Bean(typed = RatesClient.class) // Micronaut 4: next to @ResilientBean (see the Micronaut guide)
public class BackendRatesClient implements RatesClient {

    private final QuoteBackend backend;

    public BackendRatesClient(QuoteBackend backend) {
        this.backend = backend;
    }

    @Override
    public Mono<String> rate(String currency) {
        return backend.quote(currency);
    }

    @Override
    public Flux<String> rateTicks(String currency) {
        return backend.ticks(currency);
    }
}
