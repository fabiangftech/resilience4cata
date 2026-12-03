package dev.resilience4cata.micronaut;

import io.micronaut.context.ApplicationContextBuilder;
import io.micronaut.context.BeanContextConfiguration;
import io.micronaut.context.BeanResolutionCustomizer;
import io.micronaut.context.Qualifier;
import io.micronaut.context.annotation.Secondary;
import io.micronaut.core.type.Argument;
import io.micronaut.inject.AdvisedBeanType;
import io.micronaut.inject.BeanDefinition;
import io.micronaut.inject.QualifiedBeanType;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;

/**
 * How {@link AnnotatedClassesFilter} acts on a context, through Micronaut 5's builder: a beans predicate that leaves
 * out what it does not {@linkplain AnnotatedClassesFilter#keep keep}, and Micronaut's last tie-break, exact type match,
 * with {@code C$Resilient} counted as {@code C}, unless the application set its own resolution customizer.
 * resilience4cata-micronaut4 compiles its own class in place of this one: Micronaut 4's builder has neither.
 */
final class ContextHooks implements BeanResolutionCustomizer {

    private final GeneratedClasses generated;

    private ContextHooks(GeneratedClasses generated) {
        this.generated = generated;
    }

    static void install(ApplicationContextBuilder builder, Predicate<QualifiedBeanType<?>> keep,
            GeneratedClasses generated) {
        @Nullable Predicate<QualifiedBeanType<?>> existing = null;
        BeanResolutionCustomizer customizer = BeanResolutionCustomizer.DEFAULT;
        if (builder instanceof BeanContextConfiguration configuration) {
            existing = configuration.beansPredicate();
            customizer = configuration.beanResolutionCustomizer();
        }
        builder.beansPredicate(existing == null ? keep : existing.and(keep));
        if (customizer == BeanResolutionCustomizer.DEFAULT) {
            builder.beanResolutionCustomizer(new ContextHooks(generated));
        }
    }

    @Override
    public <T> Optional<BeanDefinition<T>> resolveNonUniqueBean(Argument<T> beanType, @Nullable Qualifier<T> qualifier,
            Collection<BeanDefinition<T>> candidates) {
        List<BeanDefinition<T>> list = List.copyOf(candidates);
        // only where Micronaut itself would come to exact matching: no @Secondary, one order, no default
        if (list.size() < 2 || list.stream().anyMatch(c -> c.hasDeclaredStereotype(Secondary.class))
                || list.stream().mapToInt(BeanDefinition::getOrder).distinct().count() > 1
                || list.getFirst().getDefaultImplementation() != null
                || list.stream().anyMatch(c -> c.getBeanType() == beanType.getType())) {
            return Optional.empty();
        }
        List<BeanDefinition<T>> exact = list.stream().filter(c -> effectiveType(c) == beanType.getType()).toList();
        return exact.size() == 1 ? Optional.of(exact.getFirst()) : Optional.empty();
    }

    private Class<?> effectiveType(BeanDefinition<?> candidate) {
        Class<?> type = candidate instanceof AdvisedBeanType<?> advised ? advised.getInterceptedType()
                : candidate.getBeanType();
        return generated.isGeneratedSubclass(type) ? type.getSuperclass() : type;
    }
}
