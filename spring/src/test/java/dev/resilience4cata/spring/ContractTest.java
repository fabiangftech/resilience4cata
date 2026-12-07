package dev.resilience4cata.spring;

import dev.resilience4cata.spring.autoconfigure.ResilienceSpringProperties;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Locale;
import java.util.Set;
import java.util.StringJoiner;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.springframework.boot.actuate.endpoint.annotation.DeleteOperation;
import org.springframework.boot.actuate.endpoint.annotation.ReadOperation;
import org.springframework.boot.actuate.endpoint.annotation.Selector;
import org.springframework.boot.actuate.endpoint.annotation.WriteOperation;
import org.springframework.context.annotation.Bean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * What {@code docs/en/reference/compatibility.md} keeps of the Spring Boot integration within a major version,
 * compared with {@code contract/spring.txt} (see {@link Contract}): the {@code resilience4cata.spring.*} property names
 * (from the metadata Spring Boot's configuration processor writes), the auto-configuration class names (for
 * {@code exclude}), the bean names they define, and the actuator endpoint's operations and the values they accept.
 */
class ContractTest {

    private static final String IMPORTS =
            "/META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports";

    @Test
    void propertiesAutoConfigurationsAndBeans() throws Exception {
        Set<String> lines = new TreeSet<>();
        try (InputStream in = getClass().getResourceAsStream("/META-INF/spring-configuration-metadata.json")) {
            JsonNode metadata = JsonMapper.builder().build().readTree(in);
            for (JsonNode property : metadata.get("properties")) {
                String name = property.get("name").asString();
                if (name.startsWith("resilience4cata.spring.")) {
                    lines.add("property " + name);
                }
            }
        }
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                getClass().getResourceAsStream(IMPORTS), StandardCharsets.UTF_8))) {
            for (String line = reader.readLine(); line != null; line = reader.readLine()) {
                String name = line.strip();
                if (name.isEmpty() || name.startsWith("#")) {
                    continue;
                }
                lines.add("auto-configuration " + name);
                Deque<Class<?>> classes = new ArrayDeque<>(Set.of(Class.forName(name)));
                while (!classes.isEmpty()) {
                    Class<?> type = classes.pop();
                    for (Method method : type.getDeclaredMethods()) {
                        Bean bean = method.getAnnotation(Bean.class);
                        if (bean != null) {
                            String[] names = bean.name().length > 0 ? bean.name() : bean.value();
                            lines.add("bean " + (names.length > 0 ? names[0] : method.getName()));
                        }
                    }
                    classes.addAll(Set.of(type.getDeclaredClasses()));
                }
            }
        }
        for (ResilienceSpringProperties.VerifyInstances value : ResilienceSpringProperties.VerifyInstances.values()) {
            lines.add("property resilience4cata.spring.verify-instances value=" + value.name().toLowerCase(Locale.ROOT));
        }
        endpointOperations(lines, ResilienceEndpoint.class, "endpoint ");
        endpointOperations(lines, ResilienceEventsEndpoint.class, "endpoint resilience4cataevents ");
        Contract.check("spring.txt", lines);
    }

    /**
     * The actuator endpoint's operations: kind, method (the operation's name), parameters (the {@code @Selector} is
     * the path, the others the JSON body's keys) and the values an enum parameter accepts, as written in a request.
     * The lines of the {@code resilience4cata} endpoint have no endpoint id, as before the second endpoint.
     */
    private static void endpointOperations(Set<String> lines, Class<?> endpoint, String prefix) {
        for (Method method : endpoint.getDeclaredMethods()) {
            String kind = method.isAnnotationPresent(ReadOperation.class) ? "read"
                    : method.isAnnotationPresent(WriteOperation.class) ? "write"
                    : method.isAnnotationPresent(DeleteOperation.class) ? "delete" : null;
            if (kind == null) {
                continue;
            }
            StringJoiner parameters = new StringJoiner(",", "(", ")");
            for (Parameter parameter : method.getParameters()) {
                parameters.add((parameter.isAnnotationPresent(Selector.class) ? "{" + parameter.getName() + "}"
                        : parameter.getName()));
                if (parameter.getType().isEnum()) {
                    for (Object value : parameter.getType().getEnumConstants()) {
                        lines.add(prefix + kind + " " + method.getName() + " " + parameter.getName() + " value="
                                + ((Enum<?>) value).name().toLowerCase(Locale.ROOT).replace('_', '-'));
                    }
                }
            }
            lines.add(prefix + kind + " " + method.getName() + parameters);
        }
    }
}
