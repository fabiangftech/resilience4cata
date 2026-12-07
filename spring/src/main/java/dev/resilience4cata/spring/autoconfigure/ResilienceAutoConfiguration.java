package dev.resilience4cata.spring.autoconfigure;

import dev.resilience4cata.ContextPropagator;
import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.Ticker;
import dev.resilience4cata.config.ResilienceConfig;
import dev.resilience4cata.event.EventHistory;
import dev.resilience4cata.event.EventListener;
import dev.resilience4cata.event.ResilienceEvent;
import dev.resilience4cata.spring.ResilienceRegistryCustomizer;
import dev.resilience4cata.spring.autoconfigure.ResilienceSpringProperties.VerifyInstances;
import java.time.InstantSource;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.ResolvableType;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.Environment;
import org.springframework.core.io.ResourceLoader;

/**
 * The registry and the bean wiring: a {@link ResilienceConfig} read from the {@code resilience4cata.*}
 * properties, a {@link ResilienceRegistry} built from it with the application's
 * {@link ResilienceRegistryCustomizer}s, {@link EventListener}s and {@link Ticker}, the generated subclasses
 * of annotated classes instantiated in their place, and beans of annotated interfaces wrapped.
 */
@AutoConfiguration
@EnableConfigurationProperties({ResilienceSpringProperties.class, ResilienceEventsProperties.class})
public final class ResilienceAutoConfiguration {

    /** Created by Spring. */
    public ResilienceAutoConfiguration() {
    }

    @Bean
    static ResilientClassesPostProcessor resilientClassesPostProcessor(Environment environment) {
        ResilienceSpringProperties settings = settings(environment);
        return new ResilientClassesPostProcessor(Set.copyOf(settings.exclude()), settings.allowMissingProcessor());
    }

    @Bean
    static ResilientBeansPostProcessor resilientBeansPostProcessor(Environment environment,
            ObjectProvider<ResilienceRegistry> registry) {
        ResilienceSpringProperties settings = settings(environment);
        return new ResilientBeansPostProcessor(registry::getObject, settings.wrap(), Set.copyOf(settings.exclude()),
                settings.allowMissingProcessor());
    }

    /** Fails the startup when a transaction proxy goes around a retried method of an annotated class (R4C-SPR-004). */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "org.springframework.transaction.interceptor.TransactionInterceptor")
    static class TransactionCheckConfiguration {

        @Bean
        static RetryInsideTransactionCheck resilienceRetryInsideTransactionCheck(Environment environment) {
            ResilienceSpringProperties settings = settings(environment);
            return new RetryInsideTransactionCheck(settings.allowRetryInsideTransaction(), Set.copyOf(settings.exclude()));
        }
    }

    /** Post-processors exist before configuration properties beans do, so they bind the switches themselves. */
    private static ResilienceSpringProperties settings(Environment environment) {
        return Binder.get(environment).bindOrCreate(ResilienceSpringProperties.PREFIX, ResilienceSpringProperties.class);
    }

    /**
     * The policy configuration from the application's property sources, in Spring's precedence.
     *
     * @param environment the environment
     * @param resourceLoader for the class loader of exception classes
     * @return the configuration
     */
    @Bean
    @ConditionalOnMissingBean
    ResilienceConfig resilienceConfig(ConfigurableEnvironment environment, ResourceLoader resourceLoader) {
        return SpringEnvironmentConfig.read(environment, resourceLoader.getClassLoader());
    }

    /**
     * The history of the last events of each instance, with {@code resilience4cata.spring.events.buffer-size} above
     * 0: a listener, registered on the registry like any {@link EventListener} bean, which the
     * {@code resilience4cataevents} endpoint serves.
     *
     * @param events the properties
     * @param ticker the registry's clock, when a test sets one
     * @return the history
     */
    @Bean
    @ConditionalOnExpression("${resilience4cata.spring.events.buffer-size:0} != 0")
    @ConditionalOnMissingBean
    EventHistory resilienceEventHistory(ResilienceEventsProperties events, ObjectProvider<Ticker> ticker) {
        if (events.bufferSize() < 0) {
            throw new IllegalStateException(ErrorCode.INVALID_SETTING.message("Invalid value " + events.bufferSize()
                    + " for " + ResilienceEventsProperties.PREFIX + ".buffer-size. Use 0 (no history, the default) or the"
                    + " number of events to keep per instance."));
        }
        Ticker clock = ticker.getIfUnique();
        return clock == null ? EventHistory.create(events.bufferSize())
                : EventHistory.create(events.bufferSize(), clock, InstantSource.system());
    }

    /**
     * The registry: ticker, listeners, context propagators and customizers first, then the configuration, which wins.
     *
     * @param config the configuration
     * @param customizers applied in order
     * @param ticker a clock for tests, such as the testkit's {@code ManualClock}
     * @param propagators registered in {@code @Order}
     * @param beanFactory to find the listener beans and their event types
     * @return the registry
     */
    @Bean
    @ConditionalOnMissingBean
    ResilienceRegistry resilienceRegistry(ResilienceConfig config,
            ObjectProvider<ResilienceRegistryCustomizer> customizers, ObjectProvider<Ticker> ticker,
            ObjectProvider<ContextPropagator> propagators, ConfigurableListableBeanFactory beanFactory) {
        ResilienceRegistry.Builder builder = ResilienceRegistry.builder();
        ticker.ifUnique(builder::ticker);
        registerListeners(builder, beanFactory);
        propagators.orderedStream().forEach(builder::contextPropagator);
        customizers.orderedStream().forEach(customizer -> customizer.customize(builder));
        config.applyTo(builder);
        return builder.build();
    }

    @Bean
    static InstanceVerifier resilienceInstanceVerifier(ObjectProvider<ResilienceConfig> config,
            ObjectProvider<ResilienceRegistry> registry, Environment environment) {
        VerifyInstances mode = settings(environment).verifyInstances();
        if (mode == null) {
            boolean lazy = environment.getProperty("spring.main.lazy-initialization", Boolean.class, false);
            mode = lazy ? VerifyInstances.WARN : VerifyInstances.FAIL;
        }
        return new InstanceVerifier(config, registry, mode);
    }

    /** Every {@link EventListener} bean, in {@code @Order}, for the event type in its generic signature. */
    private static void registerListeners(ResilienceRegistry.Builder builder, ConfigurableListableBeanFactory beanFactory) {
        Map<Object, String> names = new IdentityHashMap<>();
        for (String name : beanFactory.getBeanNamesForType(EventListener.class)) {
            names.put(beanFactory.getBean(name), name);
        }
        beanFactory.getBeanProvider(EventListener.class).orderedStream().forEach(listener ->
                listen(builder, eventType(listener, names.get(listener), beanFactory), listener));
    }

    /**
     * The most specific of the types declared by the listener's class and by its bean definition (the
     * return type of a {@code @Bean} method, which is all a lambda has), or {@link ResilienceEvent}.
     */
    private static Class<?> eventType(EventListener<?> listener, @Nullable String name,
            ConfigurableListableBeanFactory beanFactory) {
        Class<?> type = ResilienceEvent.class;
        Class<?> fromClass = ResolvableType.forClass(EventListener.class, listener.getClass()).getGeneric(0).resolve();
        if (fromClass != null && type.isAssignableFrom(fromClass)) {
            type = fromClass;
        }
        if (name != null && beanFactory.containsBeanDefinition(name)) {
            Class<?> fromDefinition = beanFactory.getMergedBeanDefinition(name).getResolvableType()
                    .as(EventListener.class).getGeneric(0).resolve();
            if (fromDefinition != null && type.isAssignableFrom(fromDefinition)) {
                type = fromDefinition;
            }
        }
        return type;
    }

    @SuppressWarnings({"unchecked", "rawtypes"}) // the type comes from the listener's own generic signature
    private static void listen(ResilienceRegistry.Builder builder, Class<?> type, EventListener<?> listener) {
        builder.listen((Class) type, (EventListener) listener);
    }
}
