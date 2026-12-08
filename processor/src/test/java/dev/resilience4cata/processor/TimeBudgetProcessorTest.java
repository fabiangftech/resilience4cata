package dev.resilience4cata.processor;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code @TimeBudget}: the worst case of a method's policies, with the annotations' values and the built-in defaults
 * for the rest, is checked at compile time; the generated constructor checks it again with the configured values.
 */
class TimeBudgetProcessorTest {

    @TempDir
    Path workDir;

    private Compilation compile(String body) {
        return Compilation.compile(workDir, Map.of("demo.Api", """
                package demo;
                import dev.resilience4cata.annotation.*;
                public interface Api {
                %s
                }
                """.formatted(body.indent(4))));
    }

    @Test
    void aWorstCaseWithinTheBudgetCompilesAndIsCheckedAgainWhenCreated() {
        // 3 attempts × 1s + waits 200ms + 400ms (the defaults: exponential ×2 from 200ms) = 3.6s
        Compilation result = compile("""
                @TimeBudget("3600ms")
                @Retry
                @Timeout("1s")
                String call();
                """);

        assertThat(result.errors()).isEmpty();
        assertThat(result.generatedSource("demo.Api$Resilient")).contains(
                "dev.resilience4cata.generated.WorstCase.check(\"demo.Api#call()\", 3600000000L, this.retry0, this.timeout0);");
    }

    @Test
    void aWorstCaseAboveTheBudgetIsAnErrorThatShowsTheSum() {
        Compilation result = compile("""
                @TimeBudget("3s")
                @Retry
                @Timeout("1s")
                String call();
                """);

        assertThat(result.errorCodes()).containsExactly("R4C-BUD-001");
        // javac indents the lines after the first by two spaces
        assertThat(result.errors().get(0)).isEqualTo("""
                [R4C-BUD-001] call has @TimeBudget("3s"), but with the annotations' values (and the built-in defaults \
                for those left unset) a call can take 3.6s:
                    the method: no bound of its own
                    Timeout: at most 1s = 1s
                    Retry: 3 attempts × 1s + waits 200ms + 400ms = 3.6s
                  Lower the attempts, delays, timeouts or waits in the annotations, or raise the budget. The check runs \
                again with the configured values when the instance is created.""");
    }

    @Test
    void aTimeoutAroundTheRetryBoundsTheWholeLoop() {
        Compilation result = compile("""
                @TimeBudget("2s")
                @PolicyOrder({Layer.TIMEOUT, Layer.RETRY})
                @Retry(maxAttempts = 10)
                @Timeout("2s")
                String call();
                """);

        assertThat(result.errors()).isEmpty();
        assertThat(result.generatedSource("demo.Api$Resilient")).contains(
                "WorstCase.check(\"demo.Api#call()\", 2000000000L, this.timeout0, this.retry0);");
    }

    @Test
    void waitsForAPermitOrASlotAddUp() {
        Compilation result = compile("""
                @TimeBudget("750ms")
                @RateLimiter(permits = 10, period = "1s", maxWait = "300ms")
                @Timeout("500ms")
                @Bulkhead(maxConcurrent = 4, maxWait = "250ms")
                String call();
                """);

        assertThat(result.errorCodes()).containsExactly("R4C-BUD-001");
        assertThat(result.errors().get(0)).contains("""
                    the method: no bound of its own
                    Bulkhead: waits up to 250ms for a slot + no bound = no bound
                    Timeout: at most 500ms = 500ms
                    RateLimiter: waits up to 300ms for a permit + 500ms = 800ms
                """.stripTrailing()).contains("a call can take 800ms");
    }

    @Test
    void aFixedBackoffWaitsTheSameDelayEachTime() {
        // 3 attempts × 1s + waits 200ms + 200ms = 3.4s (exponential would be 3.6s)
        Compilation result = compile("""
                @TimeBudget("3400ms")
                @Retry(backoff = Backoff.FIXED)
                @Timeout("1s")
                String call();
                """);

        assertThat(result.errors()).isEmpty();
    }

    @Test
    void aHedgeIsSummedWithItsAttributes() {
        Compilation result = compile("""
                @TimeBudget("1500ms")
                @Hedge(maxAttempts = 3, delay = "300ms")
                @Timeout("1s")
                java.util.concurrent.CompletableFuture<String> call();
                """);

        assertThat(result.errorCodes()).containsExactly("R4C-BUD-001");
        assertThat(result.errors().get(0)).contains("Hedge: the last of 3 attempts starts after 2 × 300ms + 1s = 1.6s");
    }

    @Test
    void maxDurationCapsTheRetry() {
        // 5 × 1s + waits 200ms + 400ms + 800ms + 1.6s = 8s, capped at maxDuration 2s + one attempt = 3s
        Compilation result = compile("""
                @TimeBudget("3s")
                @Retry(maxAttempts = 5, maxDuration = "2s")
                @Timeout("1s")
                String call();
                """);

        assertThat(result.errors()).isEmpty();
    }

    @Test
    void aMethodThatNoTimeoutBoundsIsAnError() {
        Compilation result = compile("""
                @TimeBudget("3s")
                @Retry
                String call();
                """);

        assertThat(result.errorCodes()).containsExactly("R4C-BUD-002");
        assertThat(result.errors().get(0)).startsWith("[R4C-BUD-002] call has @TimeBudget(\"3s\"), but nothing bounds a call:")
                .contains("Retry: 3 attempts × no bound + waits 200ms + 400ms = no bound")
                .endsWith("Add @Timeout to it: per attempt (the default order), or around the retry with"
                        + " @PolicyOrder({TIMEOUT, RETRY}). Or remove @TimeBudget(\"3s\").");
    }

    @Test
    void aDisabledTimeoutBoundsNothing() {
        Compilation result = compile("""
                @TimeBudget("3s")
                @Timeout(value = "1s", enabled = false)
                String call();
                """);

        assertThat(result.errorCodes()).containsExactly("R4C-BUD-002");
        assertThat(result.errors().get(0)).contains("Timeout: disabled, adds nothing");
    }

    @Test
    void aBudgetOnAMethodWithoutPoliciesIsAnError() {
        Compilation result = compile("""
                @TimeBudget("3s")
                String call();
                """);

        assertThat(result.errorCodes()).containsExactly("R4C-BUD-002");
        assertThat(result.errors().get(0)).isEqualTo("[R4C-BUD-002] call has @TimeBudget(\"3s\") but no policy, so"
                + " nothing bounds a call. Add @Timeout to it, or remove @TimeBudget(\"3s\").");
    }

    @Test
    void aBudgetOnTheTypeAppliesToItsProtectedMethodsAndTheMethodsOwnWins() {
        Compilation result = Compilation.compile(workDir, Map.of("demo.Api", """
                package demo;
                import dev.resilience4cata.annotation.*;
                @TimeBudget("1s")
                public interface Api {
                    @Timeout("1s")
                    String fits();

                    @TimeBudget("5s")
                    @Retry
                    @Timeout("1s")
                    String own();

                    String unprotected();
                }
                """));

        assertThat(result.errors()).isEmpty();
        assertThat(result.generatedSource("demo.Api$Resilient"))
                .contains("WorstCase.check(\"demo.Api#fits()\", 1000000000L, this.timeout0);")
                .contains("WorstCase.check(\"demo.Api#own()\", 5000000000L, this.retry1, this.timeout1);")
                .doesNotContain("demo.Api#unprotected()");
    }

    @Test
    void aBundleCarriesTheBudget() {
        Compilation result = Compilation.compile(workDir, Map.of("demo.Api", """
                package demo;
                import dev.resilience4cata.annotation.*;
                import java.lang.annotation.*;
                public interface Api {
                    @Retention(RetentionPolicy.CLASS)
                    @Target({ElementType.METHOD, ElementType.TYPE})
                    @ResiliencePolicy
                    @TimeBudget("1s")
                    @Retry
                    @Timeout("1s")
                    @interface Fast {
                    }

                    @Fast
                    String call();
                }
                """));

        assertThat(result.errorCodes()).containsExactly("R4C-BUD-001");
    }

    @Test
    void aBudgetMustBeAValidPositiveDuration() {
        assertThat(compile("""
                @TimeBudget("soon")
                @Timeout("1s")
                String call();
                """).errorCodes()).containsExactly("R4C-ATR-001");
        assertThat(compile("""
                @TimeBudget("0s")
                @Timeout("1s")
                String call();
                """).errorCodes()).containsExactly("R4C-ATR-002");
    }

    @Test
    void aMonoIsBoundedLikeAnyAsynchronousMethod() {
        Compilation result = compile("""
                @TimeBudget("1s")
                @Timeout("1s")
                reactor.core.publisher.Mono<String> call();
                """);

        assertThat(result.errors()).isEmpty();
    }

    @Test
    void aFluxCannotHaveABudget() {
        Compilation result = compile("""
                @TimeBudget("1s")
                @Timeout("1s")
                reactor.core.publisher.Flux<String> call();
                """);

        assertThat(result.errorCodes()).containsExactly("R4C-BUD-003");
    }

    @Test
    void anAnnotatedClassIsCheckedToo() {
        Compilation result = Compilation.compile(workDir, Map.of("demo.Service", """
                package demo;
                import dev.resilience4cata.annotation.*;
                public class Service {
                    @TimeBudget("2s")
                    @Retry(maxAttempts = 2, delay = "100ms")
                    @Timeout("1s")
                    public String call() {
                        return "ok";
                    }
                }
                """));

        assertThat(result.errorCodes()).containsExactly("R4C-BUD-001");
        assertThat(result.errors().get(0)).contains("Retry: 2 attempts × 1s + waits 100ms = 2.1s");
    }

    @Test
    void anAnnotatedClassWithinItsBudgetChecksItAgainWhenCreated() {
        Compilation result = Compilation.compile(workDir, Map.of("demo.Service", """
                package demo;
                import dev.resilience4cata.annotation.*;
                public class Service {
                    @TimeBudget("2100ms")
                    @Retry(maxAttempts = 2, delay = "100ms")
                    @Timeout("1s")
                    public String call() {
                        return "ok";
                    }
                }
                """));

        assertThat(result.errors()).isEmpty();
        assertThat(result.generatedSource("demo.Service$Resilient")).contains(
                "dev.resilience4cata.generated.WorstCase.check(\"demo.Service#call()\", 2100000000L, this.retry0, this.timeout0);");
    }
}
