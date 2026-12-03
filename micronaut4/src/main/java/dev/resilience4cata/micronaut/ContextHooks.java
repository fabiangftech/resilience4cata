package dev.resilience4cata.micronaut;

import io.micronaut.context.ApplicationContextBuilder;
import io.micronaut.inject.QualifiedBeanType;
import java.util.function.Predicate;

/**
 * Micronaut 4's builder has no beans predicate and no resolution customizer, so nothing is installed here: an
 * annotated class's own definition is left out by {@link ReplacedClasses}, a disabled bean configuration that
 * Micronaut loads with the others. Without the resolution customizer, a subclass bean of an annotated class
 * {@code C} makes an unqualified lookup of {@code C} ambiguous.
 */
final class ContextHooks {

    private ContextHooks() {
    }

    static void install(ApplicationContextBuilder builder, Predicate<QualifiedBeanType<?>> keep,
            GeneratedClasses generated) {
        // ReplacedClasses does the filtering on Micronaut 4.
    }
}
