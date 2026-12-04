package dev.resilience4cata.spring.httpservice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import dev.resilience4cata.CallTimeoutException;
import dev.resilience4cata.spring.autoconfigure.ResilienceAutoConfiguration;
import dev.resilience4cata.spring.httpservice.PriceBackend.Answer;
import java.io.IOException;
import java.time.Duration;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.support.RestClientAdapter;
import org.springframework.web.service.invoker.HttpServiceProxyFactory;

/**
 * An {@code @HttpExchange} client created by the application with {@code HttpServiceProxyFactory} and declared as a
 * {@code @Bean}, the way Spring Boot 3 applications do it (Boot 3 has no HTTP service groups): the bean is the
 * proxy, and the integration wraps it like any bean that implements an annotated interface. Runs on Spring Boot 4 and,
 * in the spring-boot3 module, on Spring Boot 3.5.
 */
class ProxyFactoryClientTest {

    private final PriceBackend backend;

    ProxyFactoryClientTest() throws IOException {
        backend = new PriceBackend();
    }

    @AfterEach
    void stopBackend() {
        backend.close();
    }

    // tag::spring-http-service-proxy-factory[]
    @Configuration(proxyBeanMethods = false)
    static class Clients {

        @Bean
        PriceService priceService(Environment environment) {
            RestClient rest = RestClient.create(environment.getRequiredProperty("prices.url"));
            return HttpServiceProxyFactory.builderFor(RestClientAdapter.create(rest)).build()
                    .createClient(PriceService.class);
        }
    }
    // end::spring-http-service-proxy-factory[]

    private void run(String baseUrl, Consumer<AssertableApplicationContext> test) {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(ResilienceAutoConfiguration.class))
                .withUserConfiguration(Clients.class)
                .withPropertyValues("prices.url=" + baseUrl)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    test.accept(context);
                });
    }

    @Test
    void theProxyBeanIsWrappedInTheGeneratedClass() {
        run(backend.baseUrl(), context -> {
            PriceService prices = context.getBean(PriceService.class);

            assertThat(prices.getClass().getName()).isEqualTo(PriceService.class.getName() + "$Resilient");
            assertThat(prices.price("abc")).isEqualTo("42");
            assertThat(backend.requests()).isOne();
        });
    }

    @Test
    void serverErrorsAreRetried() {
        backend.answer(Answer.of(503, "busy"), Answer.of(503, "busy"), Answer.of(200, "42"));

        run(backend.baseUrl(), context -> {
            assertThat(context.getBean(PriceService.class).price("abc")).isEqualTo("42");
            assertThat(backend.requests()).isEqualTo(3);
        });
    }

    @Test
    void anUnreachableBackendIsRetriedThenTheDefaultMethodFallbackAnswers() {
        String baseUrl = backend.baseUrl();
        backend.close(); // nothing listens on that port any more: connection refused

        run(baseUrl, context -> assertThat(context.getBean(PriceService.class).price("abc")).isEqualTo("unknown"));
    }

    @Test
    void aSlowAnswerIsCutOffByTheTimeout() {
        backend.answer(new Answer(200, "late", Duration.ofSeconds(30)));

        run(backend.baseUrl(), context -> {
            Throwable thrown = catchThrowable(() -> context.getBean(PriceService.class).price("abc"));

            assertThat(thrown).isInstanceOf(CallTimeoutException.class);
            assertThat(backend.requests()).isOne(); // a timeout is not in retryOn
        });
    }
}
