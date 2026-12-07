package dev.resilience4cata.spring.autoconfigure;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code resilience4cata.spring.events.*}: the history of the last events of each policy instance, which the
 * {@code resilience4cataevents} actuator endpoint serves.
 *
 * @param bufferSize The events kept per policy instance, for the resilience4cataevents endpoint. 0 (the default)
 *     keeps none and leaves the endpoint out: policies then create no event unless another listener is registered.
 * @since 1.4.0
 */
@ConfigurationProperties(ResilienceEventsProperties.PREFIX)
public record ResilienceEventsProperties(@DefaultValue("0") int bufferSize) {

    /** The properties' prefix: {@value}. */
    public static final String PREFIX = "resilience4cata.spring.events";
}
