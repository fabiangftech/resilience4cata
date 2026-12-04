package dev.resilience4cata.spring.openfeign;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import dev.resilience4cata.CircuitBreakerState;
import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.spring.autoconfigure.ResilienceAutoConfiguration;
import dev.resilience4cata.spring.httpservice.PriceBackend;
import dev.resilience4cata.spring.httpservice.PriceBackend.Answer;
import feign.FeignException;
import java.io.IOException;
import java.time.Duration;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.http.converter.autoconfigure.HttpMessageConvertersAutoConfiguration;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.cloud.openfeign.FeignAutoConfiguration;
import org.springframework.context.annotation.Configuration;

/**
 * Spring Cloud OpenFeign clients ({@code @FeignClient} interfaces registered with {@code @EnableFeignClients}) are
 * built by a factory bean, as a Feign proxy: the integration must wrap the factory bean's product in the generated
 * class. Here against a real HTTP server (the JDK's), on the real clock, through Spring Cloud's own auto-configuration.
 */
class OpenFeignClientTest {

    private static final String ID = "dev.resilience4cata.spring.openfeign.PriceClient#price(java.lang.String)";

    private final PriceBackend backend;

    OpenFeignClientTest() throws IOException {
        backend = new PriceBackend();
    }

    @AfterEach
    void stopBackend() {
        backend.close();
    }

    // tag::spring-openfeign-enable[]
    @Configuration(proxyBeanMethods = false)
    @EnableFeignClients(clients = PriceClient.class)
    static class Clients {
    }
    // end::spring-openfeign-enable[]

    private void run(String baseUrl, Consumer<AssertableApplicationContext> test) {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(ResilienceAutoConfiguration.class, FeignAutoConfiguration.class,
                        HttpMessageConvertersAutoConfiguration.class)) // Spring Cloud OpenFeign 4 (Boot 3) needs its bean
                .withUserConfiguration(Clients.class)
                .withPropertyValues("prices.url=" + baseUrl,
                        "spring.cloud.openfeign.client.config.prices.connect-timeout=1000",
                        "spring.cloud.openfeign.client.config.prices.read-timeout=1000")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    test.accept(context);
                });
    }

    @Test
    void theFeignProxyIsWrappedInTheGeneratedClass() {
        run(backend.baseUrl(), context -> {
            PriceClient prices = context.getBean(PriceClient.class);

            assertThat(prices.getClass().getName()).isEqualTo(PriceClient.class.getName() + "$Resilient");
            assertThat(prices.price("abc")).isEqualTo("42");
            assertThat(backend.requests()).isOne();
        });
    }

    @Test
    void serverErrorsAreRetried() {
        backend.answer(Answer.of(503, "busy"), Answer.of(503, "busy"), Answer.of(200, "42"));

        run(backend.baseUrl(), context -> {
            assertThat(context.getBean(PriceClient.class).price("abc")).isEqualTo("42");
            assertThat(backend.requests()).isEqualTo(3);
        });
    }

    @Test
    void clientErrorsAreNeitherRetriedNorRecorded() {
        backend.answer(Answer.of(404, "no such sku"));

        run(backend.baseUrl(), context -> {
            PriceClient prices = context.getBean(PriceClient.class);
            for (int i = 0; i < 5; i++) {
                assertThat(catchThrowable(() -> prices.price("nope"))).isInstanceOf(FeignException.NotFound.class);
            }
            assertThat(backend.requests()).isEqualTo(5);
            ResilienceRegistry registry = context.getBean(ResilienceRegistry.class);
            assertThat(registry.circuitBreaker(ID).snapshot().bufferedCalls()).isZero();
            assertThat(registry.circuitBreaker(ID).state()).isEqualTo(CircuitBreakerState.CLOSED);
        });
    }

    @Test
    void anUnreachableBackendIsRetriedThenTheDefaultMethodFallbackAnswers() {
        String baseUrl = backend.baseUrl();
        backend.close(); // nothing listens on that port any more: connection refused

        run(baseUrl, context -> assertThat(context.getBean(PriceClient.class).price("abc")).isEqualTo("unknown"));
    }

    @Test
    void aSlowAnswerEndsOnTheReadTimeoutAndIsRetried() {
        backend.answer(new Answer(200, "late", Duration.ofSeconds(30)));

        run(backend.baseUrl(), context -> {
            assertThat(context.getBean(PriceClient.class).price("abc")).isEqualTo("unknown");
            assertThat(backend.requests()).as("three attempts, each ended by the 1 s read timeout").isEqualTo(3);
        });
    }

    @Test
    void theBreakerOpensOnServerErrorsAndStopsTheRequests() {
        backend.answer(Answer.of(503, "down"));

        run(backend.baseUrl(), context -> {
            PriceClient prices = context.getBean(PriceClient.class);

            // Three attempts, three recorded failures, below minimumCalls: the 503 reaches the caller.
            assertThat(catchThrowable(() -> prices.price("abc"))).isInstanceOf(FeignException.ServiceUnavailable.class);
            assertThat(backend.requests()).isEqualTo(3);
            // The fourth failure opens the breaker; the retry does not retry into it and the fallback answers.
            assertThat(prices.price("abc")).isEqualTo("breaker open");
            assertThat(backend.requests()).isEqualTo(4);
            assertThat(prices.price("abc")).isEqualTo("breaker open");
            assertThat(backend.requests()).isEqualTo(4);
            assertThat(context.getBean(ResilienceRegistry.class).circuitBreaker(ID).state())
                    .isEqualTo(CircuitBreakerState.OPEN);
        });
    }
}
