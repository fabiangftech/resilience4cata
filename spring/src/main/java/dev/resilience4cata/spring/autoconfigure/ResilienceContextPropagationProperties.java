package dev.resilience4cata.spring.autoconfigure;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code resilience4cata.spring.context-propagation.*}: the caller's context carried, through Micrometer's context
 * propagation library, into the work that policies start later on another thread.
 *
 * @param enabled Whether to register a MicrometerContextPropagator when resilience4cata-micrometer and
 *     io.micrometer:context-propagation are on the class path: asynchronous retries, hedges and waits then see the
 *     caller's observation, span and the other values the library carries. Off by default, since it captures on
 *     every asynchronous call.
 * @since 1.4.0
 */
@ConfigurationProperties(ResilienceContextPropagationProperties.PREFIX)
public record ResilienceContextPropagationProperties(@DefaultValue("false") boolean enabled) {

    /** The properties' prefix: {@value}. */
    public static final String PREFIX = "resilience4cata.spring.context-propagation";
}
