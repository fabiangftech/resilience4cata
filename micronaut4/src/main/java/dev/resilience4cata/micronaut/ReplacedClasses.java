package dev.resilience4cata.micronaut;

import io.micronaut.context.BeanContext;
import io.micronaut.context.BeanResolutionContext;
import io.micronaut.inject.BeanConfiguration;
import io.micronaut.inject.BeanDefinitionReference;
import org.jspecify.annotations.Nullable;

/**
 * On Micronaut 4, leaves out of the context the definitions that {@link AnnotatedClassesFilter} does not keep: an
 * annotated class's own definition, its AOP proxy's and its method adapters', so that the generated subclass is the
 * bean. A bean configuration that is never enabled, and within which Micronaut counts exactly those definitions; it
 * is a Micronaut service ({@code META-INF/micronaut/io.micronaut.inject.BeanConfiguration}), read with the
 * application's own bean configurations when the context starts. (Registered through the context builder instead, it
 * would keep Micronaut 4 from reading those.)
 */
@dev.resilience4cata.annotation.Internal // public only for Micronaut's service loader
@SuppressWarnings("rawtypes") // BeanConfiguration's own signatures
public final class ReplacedClasses implements BeanConfiguration {

    /** Not a package name, so that Micronaut never reports a type as disabled because of its package. */
    private static final String NAME = "resilience4cata: annotated classes replaced by their generated subclass";

    private final AnnotatedClassesFilter filter = new AnnotatedClassesFilter();

    /** Instantiated by Micronaut's service loader. */
    public ReplacedClasses() {
    }

    @Override
    public boolean isWithin(BeanDefinitionReference beanDefinitionReference) {
        return !filter.keep(beanDefinitionReference);
    }

    @Override
    public boolean isWithin(String className) {
        return false;
    }

    @Override
    public boolean isWithin(Class cls) {
        return false;
    }

    @Override
    public boolean isEnabled(BeanContext context, @Nullable BeanResolutionContext resolutionContext) {
        return false;
    }

    @Override
    public Package getPackage() {
        return ReplacedClasses.class.getPackage();
    }

    @Override
    public String getName() {
        return NAME;
    }

    @Override
    public String getVersion() {
        return "";
    }
}
