package dev.resilience4cata.spring.autoconfigure;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.resilience4cata.spring.unprocessed.WithoutGeneratedClasses;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.springframework.aop.scope.ScopedProxyUtils;
import org.springframework.aot.test.generate.TestGenerationContext;
import org.springframework.beans.factory.aot.AotProcessingException;
import org.springframework.beans.factory.config.BeanDefinitionHolder;
import org.springframework.beans.factory.support.GenericBeanDefinition;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.aot.ApplicationContextAotGenerator;
import org.springframework.core.env.MapPropertySource;

/**
 * The missing-processor check during Spring AOT processing, which builds a native image: a bean with resilience4cata
 * annotations and no generated class fails it with R4C-SPR-006, as the startup does on the JVM. In the image itself
 * the check cannot run (it reads class files), so without this one the image would run those beans unprotected.
 */
class AotMissingProcessorTest {

    private static final String UNPROCESSED = "dev.resilience4cata.spring.unprocessed.";

    @Configuration(proxyBeanMethods = false)
    @ImportAutoConfiguration(ResilienceAutoConfiguration.class)
    static class App {
    }

    private static void processAheadOfTime(String beanName, String className, Map<String, Object> properties) {
        processAheadOfTime(beanName, className, null, properties);
    }

    /** With a {@code scope}, the bean is behind a scoped proxy, as {@code @RequestScope} puts it. */
    private static void processAheadOfTime(String beanName, String className, @Nullable String scope,
            Map<String, Object> properties) {
        try (AnnotationConfigApplicationContext source = new AnnotationConfigApplicationContext()) {
            source.setClassLoader(new WithoutGeneratedClasses());
            source.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test", properties));
            source.register(App.class);
            GenericBeanDefinition definition = new GenericBeanDefinition();
            definition.setBeanClassName(UNPROCESSED + className);
            if (scope == null) {
                source.registerBeanDefinition(beanName, definition);
            } else {
                definition.setScope(scope);
                BeanDefinitionHolder proxy = ScopedProxyUtils.createScopedProxy(
                        new BeanDefinitionHolder(definition, beanName), source, true); // registers the target
                source.registerBeanDefinition(proxy.getBeanName(), proxy.getBeanDefinition());
            }
            new ApplicationContextAotGenerator().processAheadOfTime(source, new TestGenerationContext());
        }
    }

    @Test
    void anAnnotatedClassWithoutItsGeneratedSubclassFailsTheAotProcessing() {
        assertThatThrownBy(() -> processAheadOfTime("prices", "PriceService", Map.of()))
                .isInstanceOf(AotProcessingException.class) // Spring's, naming the processor; ours is the cause
                .cause().isInstanceOf(ResilienceBeanException.class)
                .hasMessageStartingWith("[R4C-SPR-006] Bean 'prices' is an instance of " + UNPROCESSED + "PriceService,"
                        + " which has resilience4cata annotations, but there is no generated " + UNPROCESSED
                        + "PriceService$Resilient")
                .hasMessageContaining("resilience4cata.spring.allow-missing-processor=true");
    }

    @Test
    void aBeanOfAnAnnotatedInterfaceWithoutItsWrapperFailsTheAotProcessing() {
        assertThatThrownBy(() -> processAheadOfTime("stock", "StockApiImpl", Map.of()))
                .isInstanceOf(AotProcessingException.class)
                .cause().isInstanceOf(ResilienceBeanException.class)
                .hasMessageStartingWith("[R4C-SPR-006] Bean 'stock' implements " + UNPROCESSED + "StockApi");
    }

    @Test
    void theCheckCanBeTurnedOffOrABeanExcluded() {
        assertThatCode(() -> processAheadOfTime("prices", "PriceService",
                Map.of("resilience4cata.spring.allow-missing-processor", "true"))).doesNotThrowAnyException();
        assertThatCode(() -> processAheadOfTime("prices", "PriceService",
                Map.of("resilience4cata.spring.exclude", "prices"))).doesNotThrowAnyException();
    }

    @Test
    void aScopedBeanIsCheckedAndExcludedUnderItsProxysNameAsAtStartup() {
        assertThatThrownBy(() -> processAheadOfTime("prices", "PriceService", "prototype", Map.of()))
                .isInstanceOf(AotProcessingException.class)
                .cause().hasMessageStartingWith("[R4C-SPR-006] Bean 'prices' ");
        assertThatCode(() -> processAheadOfTime("prices", "PriceService", "prototype",
                Map.of("resilience4cata.spring.exclude", "prices"))).doesNotThrowAnyException();
    }
}
