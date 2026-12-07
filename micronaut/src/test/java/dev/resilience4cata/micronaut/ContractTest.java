package dev.resilience4cata.micronaut;

import io.micronaut.context.ApplicationContext;
import io.micronaut.core.type.Argument;
import io.micronaut.inject.BeanDefinition;
import io.micronaut.inject.ExecutableMethod;
import io.micronaut.management.endpoint.annotation.Delete;
import io.micronaut.management.endpoint.annotation.Read;
import io.micronaut.management.endpoint.annotation.Selector;
import io.micronaut.management.endpoint.annotation.Sensitive;
import io.micronaut.management.endpoint.annotation.Write;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * The {@code resilience4cata.micronaut.*} property names and the management endpoint's operations, which
 * {@code docs/en/reference/compatibility.md} keeps within a major version, compared with {@code contract/micronaut.txt}
 * (see {@link Contract}). The integration reads them in
 * several classes, always as {@code MicronautSettings.PREFIX + ".<name>"} (in {@code @Property}, {@code @Requires} or
 * {@code getProperty}), so they are collected from the module's sources.
 */
class ContractTest {

    private static final Pattern KEY = Pattern.compile("PREFIX\\s*\\+\\s*\"((?:\\.[a-z0-9-]+)+)\"");

    @Test
    void propertyNames() throws Exception {
        Set<String> lines = new TreeSet<>();
        List<Path> sources;
        try (Stream<Path> files = Files.walk(Path.of("src", "main", "java"))) {
            sources = files.filter(p -> p.toString().endsWith(".java")).toList();
        }
        for (Path source : sources) {
            Matcher matcher = KEY.matcher(Files.readString(source));
            while (matcher.find()) {
                lines.add("property " + MicronautSettings.PREFIX + matcher.group(1));
            }
        }
        for (MicronautSettings.VerifyInstances value : MicronautSettings.VerifyInstances.values()) {
            lines.add("property " + MicronautSettings.PREFIX + ".verify-instances value="
                    + value.name().toLowerCase(Locale.ROOT));
        }
        endpointOperations(lines);
        Contract.check("micronaut.txt", lines);
    }

    /**
     * The management endpoint's operations: kind, method (the operation's name), parameters (the {@code @Selector} is
     * the path, the others the JSON body's keys), the operations a write accepts, as written in a request, and the
     * {@code endpoints.resilience4cata.*} keys of {@code @Sensitive} methods.
     */
    private static void endpointOperations(Set<String> lines) {
        // The parameter names Micronaut binds come from its compile-time metadata (the module is not compiled with
        // -parameters), so they are read from the endpoint's bean definition.
        try (ApplicationContext context = ApplicationContext.run()) {
            BeanDefinition<ResilienceEndpoint> definition = context.getBeanDefinition(ResilienceEndpoint.class);
            for (ExecutableMethod<ResilienceEndpoint, ?> method : definition.getExecutableMethods()) {
                String kind = method.hasAnnotation(Read.class) ? "read"
                        : method.hasAnnotation(Write.class) ? "write"
                        : method.hasAnnotation(Delete.class) ? "delete" : null;
                if (kind == null) {
                    continue;
                }
                StringJoiner parameters = new StringJoiner(",", "(", ")");
                for (Argument<?> argument : method.getArguments()) {
                    parameters.add(argument.getAnnotationMetadata().hasAnnotation(Selector.class)
                            ? "{" + argument.getName() + "}" : argument.getName());
                }
                lines.add("endpoint " + kind + " " + method.getMethodName() + parameters);
                method.stringValue(Sensitive.class, "property")
                        .ifPresent(property -> lines.add("property endpoints.resilience4cata." + property));
            }
        }
        // The events endpoint exists only with a history: the lines of the first endpoint have no endpoint id.
        try (ApplicationContext context = ApplicationContext.run(Map.of(MicronautSettings.PREFIX + ".events.buffer-size", "1"))) {
            BeanDefinition<ResilienceEventsEndpoint> definition = context.getBeanDefinition(ResilienceEventsEndpoint.class);
            for (ExecutableMethod<ResilienceEventsEndpoint, ?> method : definition.getExecutableMethods()) {
                if (!method.hasAnnotation(Read.class)) {
                    continue;
                }
                StringJoiner parameters = new StringJoiner(",", "(", ")");
                for (Argument<?> argument : method.getArguments()) {
                    parameters.add(argument.getAnnotationMetadata().hasAnnotation(Selector.class)
                            ? "{" + argument.getName() + "}" : argument.getName());
                }
                lines.add("endpoint resilience4cataevents read " + method.getMethodName() + parameters);
            }
        }
        for (ResilienceEndpoint.CircuitBreakerOperation value : ResilienceEndpoint.CircuitBreakerOperation.values()) {
            lines.add("endpoint write circuitBreaker circuitBreaker value="
                    + value.name().toLowerCase(Locale.ROOT).replace('_', '-'));
        }
    }
}
