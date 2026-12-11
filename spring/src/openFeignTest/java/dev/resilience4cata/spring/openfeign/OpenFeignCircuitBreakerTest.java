package dev.resilience4cata.spring.openfeign;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import dev.resilience4cata.spring.autoconfigure.ResilienceAutoConfiguration;
import dev.resilience4cata.spring.httpservice.PriceBackend;
import dev.resilience4cata.spring.httpservice.PriceBackend.Answer;
import feign.FeignException;
import feign.RetryableException;
import io.github.resilience4j.springboot.circuitbreaker.autoconfigure.CircuitBreakerAutoConfiguration;
import io.github.resilience4j.springboot.timelimiter.autoconfigure.TimeLimiterAutoConfiguration;
import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.http.converter.autoconfigure.HttpMessageConvertersAutoConfiguration;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.cloud.circuitbreaker.resilience4j.Resilience4JAutoConfiguration;
import org.springframework.cloud.client.circuitbreaker.NoFallbackAvailableException;
import org.springframework.cloud.openfeign.FeignAutoConfiguration;

/**
 * Why docs/en/guides/spring-beans.md#openfeign says to leave {@code spring.cloud.openfeign.circuitbreaker.enabled} off: with
 * it on (here with Spring Cloud CircuitBreaker's Resilience4j implementation), the client is still wrapped, but every
 * failure reaches the policies as Spring Cloud's {@code NoFallbackAvailableException}, so the policies that choose by
 * exception type ({@code abortOn}, {@code ignoreOn}, the fallback's exception parameter) no longer see Feign's.
 */
class OpenFeignCircuitBreakerTest {

    private final PriceBackend backend;

    OpenFeignCircuitBreakerTest() throws IOException {
        backend = new PriceBackend();
    }

    @AfterEach
    void stopBackend() {
        backend.close();
    }

    private void run(Consumer<AssertableApplicationContext> test) {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(ResilienceAutoConfiguration.class, FeignAutoConfiguration.class,
                        HttpMessageConvertersAutoConfiguration.class, Resilience4JAutoConfiguration.class,
                        CircuitBreakerAutoConfiguration.class, TimeLimiterAutoConfiguration.class))
                .withUserConfiguration(OpenFeignClientTest.Clients.class)
                .withPropertyValues("prices.url=" + backend.baseUrl(),
                        "spring.cloud.openfeign.circuitbreaker.enabled=true",
                        "spring.cloud.openfeign.client.config.prices.read-timeout=1000")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    test.accept(context);
                });
    }

    @Test
    void theClientIsStillWrappedAndAnswers() {
        backend.answer(Answer.of(503, "busy"), Answer.of(200, "42"));

        run(context -> {
            PriceClient prices = context.getBean(PriceClient.class);

            assertThat(prices.getClass().getName()).isEqualTo(PriceClient.class.getName() + "$Resilient");
            assertThat(prices.price("abc")).isEqualTo("42");
            assertThat(backend.requests()).isEqualTo(2);
        });
    }

    @Test
    void aClientErrorArrivesWrappedSoAbortOnMissesItAndItIsRetried() {
        backend.answer(Answer.of(404, "no such sku"));

        run(context -> {
            Throwable thrown = catchThrowable(() -> context.getBean(PriceClient.class).price("nope"));

            assertThat(thrown).isInstanceOf(NoFallbackAvailableException.class)
                    .hasCauseInstanceOf(FeignException.NotFound.class);
            assertThat(backend.requests()).as("abortOn = FeignClientException does not match").isEqualTo(3);
        });
    }

    @Test
    void aSlowAnswerArrivesWrappedSoTheFallbackForRetryableExceptionDoesNotApply() {
        backend.answer(new Answer(200, "late", Duration.ofSeconds(30)));

        run(context -> {
            Throwable thrown = catchThrowable(() -> context.getBean(PriceClient.class).price("abc"));

            // Feign's 1 s read timeout races Spring Cloud CircuitBreaker's own time limiter (1 s by default): either
            // may end the attempt, and the failure is wrapped both ways.
            assertThat(thrown).isInstanceOf(NoFallbackAvailableException.class);
            assertThat(thrown.getCause()).isInstanceOfAny(RetryableException.class, TimeoutException.class);
            assertThat(backend.requests()).isEqualTo(3);
        });
    }
}
