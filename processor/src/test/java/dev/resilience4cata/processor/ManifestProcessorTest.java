package dev.resilience4cata.processor;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code -Ar4c.manifest=true}: a JSON manifest of each protected type, with its protected methods, their policies
 * outermost first and the attributes written in the annotations once merged. Off by default.
 */
class ManifestProcessorTest {

    @TempDir
    Path workDir;

    private static final String API = """
            package demo;
            import dev.resilience4cata.annotation.*;
            public interface Api {
                @Fallback(method = "cached", applyOn = java.io.IOException.class)
                @Retry(maxAttempts = 5, delay = "200ms", backoff = Backoff.EXPONENTIAL, multiplier = 1.5,
                        retryOn = {java.io.IOException.class, java.util.concurrent.TimeoutException.class})
                @CircuitBreaker(name = "payments")
                @Timeout("2s")
                String charge(String account, long cents) throws java.io.IOException;

                default String cached(String account, long cents) {
                    return "cached";
                }

                String unprotected();
            }
            """;

    private static String manifest(Compilation result, String binaryName) {
        assertThat(result.diagnostics()).map(d -> d.getMessage(Locale.ROOT)).isEmpty();
        String manifest = result.manifest(binaryName);
        assertThat(manifest).as("manifest of " + binaryName).isNotNull();
        Json.parse(manifest);
        return manifest;
    }

    @Test
    void everyPolicyOutermostFirstWithTheWrittenAttributes() {
        Compilation result = Compilation.compileWithOptions(workDir, Map.of("demo.Api", API), "-Ar4c.manifest=true");

        assertThat(manifest(result, "demo.Api")).isEqualTo("""
                {
                  "format": 1,
                  "type": "demo.Api",
                  "generated": "demo.Api$Resilient",
                  "methods": [
                    {
                      "method": "charge(java.lang.String,long)",
                      "worstCase": "11.625s",
                      "policies": [
                        {
                          "kind": "Fallback",
                          "attributes": {
                            "method": "cached",
                            "applyOn": ["java.io.IOException"]
                          }
                        },
                        {
                          "kind": "Retry",
                          "attributes": {
                            "maxAttempts": 5,
                            "delay": "200ms",
                            "backoff": "EXPONENTIAL",
                            "multiplier": 1.5,
                            "retryOn": ["java.io.IOException", "java.util.concurrent.TimeoutException"]
                          }
                        },
                        {
                          "kind": "CircuitBreaker",
                          "attributes": {
                            "name": "payments"
                          }
                        },
                        {
                          "kind": "Timeout",
                          "attributes": {
                            "value": "2s"
                          }
                        }
                      ]
                    }
                  ]
                }
                """);
    }

    @Test
    void offByDefaultAndWithFalse() throws Exception {
        Compilation without = Compilation.compile(workDir.resolve("without"), Map.of("demo.Api", API));
        Compilation off = Compilation.compileWithOptions(workDir.resolve("off"), Map.of("demo.Api", API), "-Ar4c.manifest=false");
        Compilation on = Compilation.compileWithOptions(workDir.resolve("on"), Map.of("demo.Api", API), "-Ar4c.manifest=true");

        assertThat(without.success()).isTrue();
        assertThat(off.success()).isTrue();
        assertThat(Files.exists(without.classes().resolve("META-INF/resilience4cata"))).isFalse();
        assertThat(Files.exists(off.classes().resolve("META-INF/resilience4cata"))).isFalse();
        assertThat(on.generatedSource("demo.Api$Resilient")).as("the generated code does not change")
                .isEqualTo(without.generatedSource("demo.Api$Resilient"));
    }

    @Test
    void anUnknownValueIsAnError() {
        Compilation result = Compilation.compileWithOptions(workDir, Map.of("demo.Api", API), "-Ar4c.manifest=yes");

        assertThat(result.success()).isFalse();
        assertThat(result.errorCodes()).containsExactly("R4C-APT-008");
        assertThat(result.errors().get(0)).contains("'yes'", "-Ar4c.manifest", "true", "false");
    }

    @Test
    void policyOrderIsTheOrderOfTheList() {
        Compilation result = Compilation.compileWithOptions(workDir, Map.of("demo.Api", """
                package demo;
                import dev.resilience4cata.annotation.*;
                public interface Api {
                    @PolicyOrder({Layer.CIRCUIT_BREAKER, Layer.RETRY})
                    @Retry
                    @CircuitBreaker
                    String call();
                }
                """), "-Ar4c.manifest=true");

        assertThat(manifest(result, "demo.Api")).contains("""
                      "policies": [
                        {
                          "kind": "CircuitBreaker",
                          "attributes": {}
                        },
                        {
                          "kind": "Retry",
                          "attributes": {}
                        }
                      ]
                """);
    }

    @Test
    void aClassMergesTypeAndMethodAttributesAndBundles() {
        Compilation result = Compilation.compileWithOptions(workDir, Map.of(
                "demo.Standard", """
                        package demo;
                        import dev.resilience4cata.annotation.*;
                        import java.lang.annotation.*;
                        @ResiliencePolicy
                        @Retry(maxAttempts = 4, delay = "1s")
                        @Retention(RetentionPolicy.CLASS)
                        @Target({ElementType.TYPE, ElementType.METHOD})
                        public @interface Standard {
                        }
                        """,
                "demo.Service", """
                        package demo;
                        import dev.resilience4cata.annotation.*;
                        @Standard
                        @Bulkhead(maxConcurrent = 10)
                        public class Service {
                            @Retry(delay = "50ms", locked = true, config = "fast")
                            public <T extends CharSequence> String load(T key, java.util.List<T> more) {
                                return "x";
                            }

                            public final String notOverridable() {
                                return "y";
                            }
                        }
                        """), "-Ar4c.manifest=true");

        assertThat(manifest(result, "demo.Service")).isEqualTo("""
                {
                  "format": 1,
                  "type": "demo.Service",
                  "generated": "demo.Service$Resilient",
                  "methods": [
                    {
                      "method": "load(java.lang.CharSequence,java.util.List)",
                      "worstCase": null,
                      "policies": [
                        {
                          "kind": "Retry",
                          "attributes": {
                            "config": "fast",
                            "locked": true,
                            "maxAttempts": 4,
                            "delay": "50ms"
                          }
                        },
                        {
                          "kind": "Bulkhead",
                          "attributes": {
                            "maxConcurrent": 10
                          }
                        }
                      ]
                    }
                  ]
                }
                """);
    }

    @Test
    void aNestedTypeIsNamedByItsBinaryName() {
        Compilation result = Compilation.compileWithOptions(workDir, Map.of("demo.Outer", """
                package demo;
                import dev.resilience4cata.annotation.*;
                public class Outer {
                    public interface Api {
                        @Retry(classifier = Classifier.class)
                        String call();
                    }

                    public static final class Classifier implements dev.resilience4cata.Classifier<String> {
                        @Override
                        public dev.resilience4cata.Classifier.Outcome classify(String result, Throwable failure) {
                            return failure == null ? Outcome.SUCCESS : Outcome.FAILURE;
                        }
                    }
                }
                """), "-Ar4c.manifest=true");

        String manifest = manifest(result, "demo.Outer$Api");
        assertThat(manifest).contains("\"type\": \"demo.Outer.Api\"", "\"generated\": \"demo.Outer$Api$Resilient\"",
                "\"classifier\": \"demo.Outer.Classifier\"");
    }

    @Test
    void aTypeWithoutPoliciesHasNoManifest() {
        Compilation result = Compilation.compileWithOptions(workDir, Map.of("demo.Plain", """
                package demo;
                public interface Plain {
                    String call();
                }
                """), "-Ar4c.manifest=true");

        assertThat(result.success()).isTrue();
        assertThat(result.manifest("demo.Plain")).isNull();
    }

    @Test
    void stringsAreEscaped() {
        assertThat(ManifestWriter.string("a\"b\\c\nd\u0001")).isEqualTo("\"a\\\"b\\\\c\\nd\\u0001\"");
        assertThat(Json.parse(ManifestWriter.string("a\"b\\c\nd\u0001"))).isEqualTo("a\"b\\c\nd\u0001");
        assertThat(ManifestWriter.string("m(int, String)")).as("a space is printable").isEqualTo("\"m(int, String)\"");
    }

    @Test
    void emptyListsAreStillJson() {
        // The processor never writes them (a manifest lists only methods with policies), but the format allows them.
        ManifestWriter writer = new ManifestWriter(null);

        String none = writer.json("a.A", "a.A$Resilient", List.of());
        String method = writer.json("a.A", "a.A$Resilient", List.of(new ManifestWriter.Method("m()", List.of(), null, null)));

        assertThat(none).contains("  \"methods\": []\n");
        assertThat(Json.parse(none)).isInstanceOf(Map.class);
        assertThat(method).contains("      \"policies\": []\n");
        assertThat(Json.parse(method)).isInstanceOf(Map.class);
    }

    @Test
    void aTypeWithManyMethodsListsThemInDeclarationOrder() {
        Compilation result = Compilation.compileWithOptions(workDir, Map.of("demo.Api", """
                package demo;
                import dev.resilience4cata.annotation.*;
                @Timeout("1s")
                public interface Api {
                    String second();
                    String first(int a);
                    String first(String a);
                }
                """), "-Ar4c.manifest=true");

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> methods = (List<Map<String, Object>>) ((Map<String, Object>) Json.parse(
                manifest(result, "demo.Api"))).get("methods");
        assertThat(methods).extracting(m -> m.get("method")).containsExactly("second()", "first(int)", "first(java.lang.String)");
    }

    @Test
    void aTimeBudgetAndTheWorstCaseWithTheAnnotationsValues() {
        Compilation result = Compilation.compileWithOptions(workDir, Map.of("demo.Api", """
                package demo;
                import dev.resilience4cata.annotation.*;
                public interface Api {
                    @TimeBudget("1500ms")
                    @Retry(maxAttempts = 2, delay = "100ms")
                    @Timeout("500ms")
                    String call();
                }
                """), "-Ar4c.manifest=true");

        assertThat(manifest(result, "demo.Api")).contains("""
                      "method": "call()",
                      "timeBudget": "1.5s",
                      "worstCase": "1.1s",
                """);
    }
}
