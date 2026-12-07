package dev.resilience4cata.processor;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The manifest's format ({@code -Ar4c.manifest=true}), compared with {@code contract/manifest.txt} (see
 * {@link Contract}): every path and its JSON type, and every value of {@code kind}. The attributes are those of the
 * annotations, which the Java API already keeps; only their object is listed.
 */
class ContractTest {

    @TempDir
    Path workDir;

    @Test
    @SuppressWarnings("unchecked")
    void manifestFormat() throws Exception {
        Compilation result = Compilation.compileWithOptions(workDir, Map.of("demo.Api", """
                package demo;
                import dev.resilience4cata.annotation.*;
                import java.util.concurrent.CompletionStage;
                public interface Api {
                    @TimeBudget("5s")
                    @Fallback(method = "fallback")
                    @Retry(maxAttempts = 2)
                    @CircuitBreaker
                    @RateLimiter
                    @AdaptiveLimit
                    @Timeout("1s")
                    @Bulkhead
                    String everyPolicy();

                    default String fallback() {
                        return "fallback";
                    }

                    @Hedge
                    CompletionStage<String> hedged();
                }
                """), "-Ar4c.manifest=true");
        assertThat(result.errors()).isEmpty();

        Map<String, Object> manifest = (Map<String, Object>) Json.parse(result.manifest("demo.Api"));
        Set<String> lines = new TreeSet<>();
        flatten("", manifest, lines);
        for (Map<String, Object> method : (List<Map<String, Object>>) manifest.get("methods")) {
            for (Map<String, Object> policy : (List<Map<String, Object>>) method.get("policies")) {
                lines.add("methods[].policies[].kind=" + policy.get("kind"));
            }
        }
        Contract.check("manifest.txt", lines);
    }

    /** {@code <path> <JSON type>}, with {@code []} for the elements of a list; an attributes object is not entered. */
    private static void flatten(String path, Object value, Set<String> lines) {
        if (value instanceof Map<?, ?> map) {
            lines.add((path.isEmpty() ? "$" : path) + " object");
            if (!path.endsWith(".attributes")) {
                map.forEach((key, child) -> flatten(path.isEmpty() ? key.toString() : path + "." + key, child, lines));
            }
        } else if (value instanceof List<?> list) {
            lines.add(path + " array");
            list.forEach(element -> flatten(path + "[]", element, lines));
        } else {
            lines.add(path + " " + switch (value) {
                case null -> "null";
                case String s -> "string";
                case Boolean b -> "boolean";
                case Number n -> "number";
                default -> throw new AssertionError("not a JSON value at " + path + ": " + value.getClass());
            });
        }
    }
}
