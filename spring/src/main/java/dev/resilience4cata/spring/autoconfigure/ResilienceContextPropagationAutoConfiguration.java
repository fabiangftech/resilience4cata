package dev.resilience4cata.spring.autoconfigure;

import dev.resilience4cata.ContextPropagator;
import dev.resilience4cata.micrometer.MicrometerContextPropagator;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

/**
 * Carries the caller's context into the work that policies start later on another thread, through Micrometer's
 * context propagation library: a {@link MicrometerContextPropagator} bean, which the registry picks up with the
 * application's other {@link ContextPropagator} beans. It is there when both {@code resilience4cata-micrometer} and
 * {@code io.micrometer:context-propagation} are on the class path (Micrometer Tracing brings the latter) and the
 * application sets {@code resilience4cata.spring.context-propagation.enabled=true}, unless it declares its own
 * {@code MicrometerContextPropagator}. Off by default: the library's {@code captureAll} allocates on every asynchronous
 * call, also the many that never start work on another thread.
 *
 * @since 1.4.0
 */
@AutoConfiguration
@ConditionalOnClass(name = {"dev.resilience4cata.micrometer.MicrometerContextPropagator",
        "io.micrometer.context.ContextSnapshotFactory"})
@ConditionalOnBooleanProperty(name = ResilienceContextPropagationProperties.PREFIX + ".enabled")
@EnableConfigurationProperties(ResilienceContextPropagationProperties.class)
public final class ResilienceContextPropagationAutoConfiguration {

    /** Created by Spring. */
    public ResilienceContextPropagationAutoConfiguration() {
    }

    /**
     * Carries every value Micrometer's global {@code ContextRegistry} knows: Micrometer's observations, and through
     * them the current span, and the values of the accessors the application registers (the MDC's, for one).
     *
     * @return the propagator
     */
    @Bean
    @ConditionalOnMissingBean
    MicrometerContextPropagator resilienceContextPropagator() {
        return MicrometerContextPropagator.create();
    }
}
