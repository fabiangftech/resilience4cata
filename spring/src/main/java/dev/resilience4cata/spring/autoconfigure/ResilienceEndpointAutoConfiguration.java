package dev.resilience4cata.spring.autoconfigure;

import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.event.EventHistory;
import dev.resilience4cata.spring.ResilienceEndpoint;
import dev.resilience4cata.spring.ResilienceEventsEndpoint;
import org.springframework.boot.actuate.autoconfigure.endpoint.condition.ConditionalOnAvailableEndpoint;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;

/**
 * The read-only {@code resilience4cata} actuator endpoint, when Spring Boot Actuator is on the class path
 * and the endpoint is available (exposed, for example with
 * {@code management.endpoints.web.exposure.include=resilience4cata}); and the {@code resilience4cataevents} endpoint,
 * when it is available too and {@code resilience4cata.spring.events.buffer-size} keeps events.
 */
@AutoConfiguration(after = ResilienceAutoConfiguration.class)
@ConditionalOnClass(name = {"org.springframework.boot.actuate.endpoint.annotation.Endpoint",
        "org.springframework.boot.actuate.autoconfigure.endpoint.condition.ConditionalOnAvailableEndpoint"})
public final class ResilienceEndpointAutoConfiguration {

    /** Created by Spring. */
    public ResilienceEndpointAutoConfiguration() {
    }

    /**
     * The endpoint.
     *
     * @param registry the registry
     * @return the endpoint
     */
    @Bean
    @ConditionalOnAvailableEndpoint(ResilienceEndpoint.class)
    @ConditionalOnBean(ResilienceRegistry.class)
    @ConditionalOnMissingBean
    ResilienceEndpoint resilienceEndpoint(ResilienceRegistry registry) {
        return new ResilienceEndpoint(registry);
    }

    /**
     * The events endpoint.
     *
     * @param history the history that {@code resilience4cata.spring.events.buffer-size} turned on
     * @param registry the registry
     * @return the endpoint
     */
    @Bean
    @ConditionalOnAvailableEndpoint(ResilienceEventsEndpoint.class)
    @ConditionalOnBean({EventHistory.class, ResilienceRegistry.class})
    @ConditionalOnMissingBean
    ResilienceEventsEndpoint resilienceEventsEndpoint(EventHistory history, ResilienceRegistry registry) {
        return new ResilienceEventsEndpoint(history, registry);
    }
}
