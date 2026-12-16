package dev.resilience4cata.processor;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code @Timeout(total = ...)}: the deadline is opened inside the fallback and outside every other layer, the
 * fallback is no longer fused into the retry, {@code value} defaults to {@code total}, the worst case is capped by it,
 * and a method without {@code total} is generated exactly as before.
 */
class TimeoutTotalProcessorTest {

    @TempDir
    Path workDir;

    private Compilation compile(String body) {
        return Compilation.compile(workDir, Map.of("demo.Api", """
                package demo;
                import dev.resilience4cata.annotation.*;
                import java.util.concurrent.CompletableFuture;
                public interface Api {
                %s
                    default String cached(Throwable failure) {
                        return "cached";
                    }
                }
                """.formatted(body.indent(4))));
    }

    @Test
    void theTotalOpensInsideTheFallbackAndOutsideTheRetry() {
        Compilation result = compile("""
                @Fallback(method = "cached")
                @Retry
                @Timeout(value = "200ms", total = "1s")
                String call();
                """);

        assertThat(result.errors()).isEmpty();
        String source = result.generatedSource("demo.Api$Resilient");
        assertThat(source)
                .contains("return this.r4c$total0();\n        } catch (java.lang.Throwable r4c$e) {\n"
                        + "            if (!this.fallback0.handles(r4c$e)) {")
                .contains("""
                            private java.lang.String r4c$total0() {
                                final dev.resilience4cata.generated.TimeoutPolicy r4c$timeout = this.timeout0;
                                final java.lang.Object r4c$deadline = r4c$timeout.openTotal();
                                try {
                                    return this.r4c$retry0();
                                } finally {
                                    r4c$timeout.closeTotal(r4c$deadline);
                                }
                            }
                        """.stripTrailing())
                .contains("r4c$b.total(java.time.Duration.ofNanos(1000000000L));")
                .contains("r4c$b.timeout(java.time.Duration.ofNanos(200000000L));");
    }

    @Test
    void anAsynchronousTotalWrapsThePoliciesInsideTheFallback() {
        Compilation result = compile("""
                @Fallback(method = "cached")
                @Retry
                @Timeout(total = "1s")
                CompletableFuture<String> call();
                """);

        assertThat(result.errors()).isEmpty();
        assertThat(result.generatedSource("demo.Api$Resilient")).contains("return this.fallback0.executeAsync(() ->"
                + " this.timeout0.executeTotalAsync(() -> this.retry0.executeAsync(() ->"
                + " this.timeout0.executeAsync(() -> this.delegate.call())))");
    }

    @Test
    void aTotalAloneIsAlsoTheTimeoutOfEachAttempt() {
        Compilation result = compile("""
                @Timeout(total = "3s")
                String call();
                """);

        assertThat(result.errors()).isEmpty();
        assertThat(result.generatedSource("demo.Api$Resilient"))
                .contains("r4c$b.total(java.time.Duration.ofNanos(3000000000L));")
                .contains("r4c$b.timeout(java.time.Duration.ofNanos(3000000000L));");
    }

    @Test
    void aMethodWithoutTotalKeepsItsFallbackFusedIntoTheRetry() {
        Compilation result = compile("""
                @Fallback(method = "cached")
                @Retry
                @Timeout("200ms")
                String call();
                """);

        assertThat(result.errors()).isEmpty();
        assertThat(result.generatedSource("demo.Api$Resilient"))
                .doesNotContain("Total", "r4c$total", "total(")
                .contains("final long r4c$start = r4c$retry.start();");
    }

    @Test
    void theTotalCapsTheWorstCase() {
        Compilation result = compile("""
                @TimeBudget("1s")
                @Retry(maxAttempts = 10, delay = "1s")
                @Timeout(value = "1s", total = "1s")
                String call();
                """);

        assertThat(result.errors()).isEmpty();
    }

    @Test
    void aTotalMustBePositive() {
        Compilation result = compile("""
                @Timeout(total = "0s")
                String call();
                """);

        assertThat(result.errorCodes()).containsExactly("R4C-ATR-002");
    }

    @Test
    void aTotalOnAMonoIsAnError() {
        Compilation result = Compilation.compile(workDir, Map.of("demo.Api", """
                package demo;
                import dev.resilience4cata.annotation.Timeout;
                import reactor.core.publisher.Mono;
                public interface Api {
                    @Timeout(total = "1s")
                    Mono<String> call();
                }
                """));

        assertThat(result.errorCodes()).containsExactly("R4C-ASY-005");
        assertThat(result.errors()).singleElement().asString()
                .contains("call returns reactor.core.publisher.Mono<java.lang.String>, and @Timeout.total cannot reach");
    }
}
