package dev.resilience4cata.micronaut;

import dev.resilience4cata.ContextPropagator;
import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.Ticker;
import dev.resilience4cata.config.ResilienceConfig;
import dev.resilience4cata.event.EventHistory;
import dev.resilience4cata.event.EventListener;
import dev.resilience4cata.event.ResilienceEvent;
import io.micronaut.context.BeanContext;
import io.micronaut.context.BeanProvider;
import io.micronaut.context.BeanRegistration;
import io.micronaut.context.annotation.Context;
import io.micronaut.context.annotation.Factory;
import io.micronaut.context.annotation.Prototype;
import io.micronaut.context.annotation.Requires;
import io.micronaut.context.env.Environment;
import io.micronaut.core.order.OrderUtil;
import io.micronaut.core.type.Argument;
import jakarta.inject.Singleton;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.List;

/**
 * The registry: a {@link ResilienceConfig} read from the application's configuration, a
 * {@link ResilienceRegistry.Builder} with the application's {@link Ticker}, {@link EventListener} and
 * {@link ContextPropagator} beans (in {@code @Order}), and the
 * registry built from it once every {@code BeanCreatedEventListener<ResilienceRegistry.Builder>} has customized
 * the builder. The configuration is applied last, so it wins over code. Both the configuration and the registry
 * are {@link Context} beans: an invalid key stops the startup. An application replaces either with
 * {@code @Replaces(ResilienceRegistry.class)} (or {@code ResilienceConfig.class}) on its own bean.
 */
@Factory
final class ResilienceFactory {

    @Context
    ResilienceConfig resilienceConfig(Environment environment) {
        return MicronautEnvironmentConfig.read(environment);
    }

    /**
     * A new builder each time it is injected, so that {@code BeanCreatedEventListener}s can customize it (the
     * Micronaut way to customize a bean such as Jackson's {@code ObjectMapper}).
     */
    @Prototype
    ResilienceRegistry.Builder resilienceRegistryBuilder(BeanProvider<Ticker> ticker, BeanContext context) {
        ResilienceRegistry.Builder builder = ResilienceRegistry.builder();
        if (ticker.isUnique()) {
            builder.ticker(ticker.get());
        }
        registerListeners(builder, context);
        registerPropagators(builder, context);
        return builder;
    }

    /**
     * The history of the last events of each instance, with {@code resilience4cata.micronaut.events.buffer-size}
     * above 0: an {@link EventListener} bean, registered on the registry like the others, which the
     * {@code resilience4cataevents} endpoint serves.
     */
    @Singleton
    @Requires(property = MicronautSettings.PREFIX + ".events.buffer-size") // set: not equal to 0 also holds unset
    @Requires(property = MicronautSettings.PREFIX + ".events.buffer-size", notEquals = "0")
    EventHistory resilienceEventHistory(Environment environment, BeanProvider<Ticker> ticker) {
        String key = MicronautSettings.PREFIX + ".events.buffer-size";
        String value = environment.getProperty(key, String.class).orElse("0").strip();
        int size;
        try {
            size = Integer.parseInt(value);
        } catch (NumberFormatException e) {
            size = -1;
        }
        if (size < 1) {
            throw ErrorCode.INVALID_SETTING.exception("Invalid value '" + value + "' for " + key + ".",
                    "Use 0 (no history, the default) or the number of events to keep per instance.");
        }
        return ticker.isUnique() ? EventHistory.create(size, ticker.get(), InstantSource.system())
                : EventHistory.create(size);
    }

    @Context
    ResilienceRegistry resilienceRegistry(ResilienceRegistry.Builder builder, ResilienceConfig config) {
        return config.applyTo(builder).build();
    }

    /** Every {@link ContextPropagator} bean, in {@code @Order}. */
    private static void registerPropagators(ResilienceRegistry.Builder builder, BeanContext context) {
        List<BeanRegistration<ContextPropagator>> registrations =
                new ArrayList<>(context.getBeanRegistrations(ContextPropagator.class));
        registrations.sort(OrderUtil.COMPARATOR);
        registrations.forEach(registration -> builder.contextPropagator(registration.getBean()));
    }

    /** Every {@link EventListener} bean, in {@code @Order}, for the event type of its bean definition. */
    @SuppressWarnings({"rawtypes", "unchecked"}) // the type comes from the listener's own generic signature
    private static void registerListeners(ResilienceRegistry.Builder builder, BeanContext context) {
        List<BeanRegistration<EventListener>> registrations =
                new ArrayList<>(context.getBeanRegistrations(EventListener.class));
        registrations.sort(OrderUtil.COMPARATOR);
        for (BeanRegistration<EventListener> registration : registrations) {
            List<Argument<?>> arguments = registration.getBeanDefinition().getTypeArguments(EventListener.class);
            Class<?> type = arguments.isEmpty() ? ResilienceEvent.class : arguments.get(0).getType();
            if (!ResilienceEvent.class.isAssignableFrom(type)) {
                type = ResilienceEvent.class;
            }
            builder.listen((Class) type, registration.getBean());
        }
    }
}
