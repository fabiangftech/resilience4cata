package dev.resilience4cata.micronaut;

import dev.resilience4cata.Resilient;
import io.micronaut.context.ApplicationContextBuilder;
import io.micronaut.context.ApplicationContextConfigurer;
import io.micronaut.inject.BeanDefinitionReference;
import io.micronaut.inject.QualifiedBeanType;
import org.jspecify.annotations.Nullable;

/**
 * Makes the generated subclass {@code C$Resilient} of an annotated class {@code C} the bean in place of {@code C}
 * (with {@code -Ar4c.inject=micronaut} it carries {@code C}'s scope and qualifiers). Installed on every context through
 * {@code ServiceLoader}; it works when the context starts and on bean lookups, never per call.
 *
 * <ul>
 *   <li>A beans predicate leaves out {@code C}'s own definition, recognized by its name ({@code p.$C$Definition}, and
 *       {@code p.$C$Definition$…} for its AOP proxy), and the adapters Micronaut generates for {@code C}'s methods
 *       ({@code p.$C$ApplicationEventListener$on1$Intercepted$Definition} for an {@code @EventListener} method): the
 *       subclass's override carries the method's annotations, so it has its own adapter, and both would call the
 *       subclass bean, delivering every event twice. Beans of type {@code C} from {@code @Factory} methods (a test's
 *       {@code @MockBean} among them) and subclasses of {@code C} stay: a {@code @Replaces(C.class)} on the generated
 *       class would have removed them too.
 *   <li>When an unqualified lookup of {@code C} finds several beans, Micronaut prefers the one whose type is exactly
 *       {@code C}; a resolution customizer ({@link ContextHooks}) applies that rule to {@code C$Resilient}, so
 *       a subclass bean of {@code C} does not make {@code C} ambiguous.
 * </ul>
 *
 * <p>A beans predicate set before this one is kept; one the application sets afterwards replaces it, and an
 * annotated class is then reported at its creation (R4C-MN-004) instead of being silently doubled.
 */
@dev.resilience4cata.annotation.Internal // public only for ServiceLoader
public final class AnnotatedClassesFilter implements ApplicationContextConfigurer {

    private static final String DEFINITION = "$Definition";
    private static final String ADAPTER = "io.micronaut.aop.Adapter";
    private static final String INTERCEPTED = "$Intercepted";

    private final GeneratedClasses generated = new GeneratedClasses();

    /** Instantiated by {@code ServiceLoader}. */
    public AnnotatedClassesFilter() {
    }

    @Override
    public void configure(ApplicationContextBuilder builder) {
        ContextHooks.install(builder, this::keep, generated);
    }

    /** Whether the context keeps {@code bean}: false for an annotated class's own definition and its adapters. */
    boolean keep(QualifiedBeanType<?> bean) {
        if (!(bean instanceof BeanDefinitionReference<?> reference)) {
            return true;
        }
        String className = definedClass(reference.getBeanDefinitionName());
        if (className != null && reference.hasStereotype(ADAPTER)) { // a stereotype on Micronaut 4, declared on 5
            className = adaptedClass(className);
        }
        return className == null || !replaced(className, reference.getClass().getClassLoader());
    }

    /**
     * The bean class an adapter class adapts: {@code p.C} for {@code p.C$ApplicationEventListener$on1$Intercepted}
     * (Micronaut names it bean class, adapted interface, method and index, {@code $Intercepted}). Exactly those
     * segments are removed, so that the adapter of a nested class {@code C$Inner} is never taken for one of {@code C}.
     */
    static @Nullable String adaptedClass(String adapterClass) {
        if (!adapterClass.endsWith(INTERCEPTED)) {
            return null;
        }
        String name = adapterClass.substring(0, adapterClass.length() - INTERCEPTED.length());
        for (int segment = 0; segment < 2; segment++) {
            int dollar = name.lastIndexOf('$');
            if (dollar <= name.lastIndexOf('.') + 1) {
                return null;
            }
            name = name.substring(0, dollar);
        }
        return name;
    }

    /**
     * Whether {@code className} has a generated subclass that is a Micronaut bean itself (compiled with
     * {@code -Ar4c.inject=micronaut}, so it has a definition). Without one the class stays, and if it is a bean,
     * R4C-MN-004 reports it at its creation.
     */
    private boolean replaced(String className, ClassLoader loader) {
        if (!generated.hasGeneratedSubclass(className, loader)) {
            return false;
        }
        String definition = ownDefinitionName(className + Resilient.GENERATED_SUFFIX);
        if (!GeneratedClasses.NATIVE_IMAGE) {
            return loader.getResource(definition.replace('.', '/') + ".class") != null;
        }
        try {
            Class.forName(definition, false, loader);
            return true;
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
    }

    /** The name of the definition Micronaut compiles for the class {@code className}: {@code p.$Outer$Inner$Definition}. */
    static String ownDefinitionName(String className) {
        int dot = className.lastIndexOf('.');
        return className.substring(0, dot + 1) + "$" + className.substring(dot + 1) + DEFINITION;
    }

    /**
     * The class whose own definition Micronaut named {@code definitionName}: {@code p.Outer$Inner} for
     * {@code p.$Outer$Inner$Definition} or {@code p.$Outer$Inner$Definition$Intercepted…}. For a factory method's
     * definition it is a name with no class, which has no generated subclass either.
     */
    static @Nullable String definedClass(String definitionName) {
        int end = definitionName.indexOf(DEFINITION);
        if (end < 0) {
            return null;
        }
        int dot = definitionName.lastIndexOf('.', end);
        if (definitionName.charAt(dot + 1) != '$') {
            return null;
        }
        return definitionName.substring(0, dot + 1) + definitionName.substring(dot + 2, end);
    }
}
