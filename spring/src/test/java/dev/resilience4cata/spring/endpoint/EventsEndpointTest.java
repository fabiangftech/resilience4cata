package dev.resilience4cata.spring.endpoint;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.annotation.CircuitBreaker;
import dev.resilience4cata.annotation.Retry;
import dev.resilience4cata.event.EventHistory;
import dev.resilience4cata.spring.ResilienceEventsEndpoint;
import dev.resilience4cata.spring.Runners;
import dev.resilience4cata.spring.autoconfigure.ResilienceAutoConfiguration;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.stereotype.Component;

/**
 * The {@code resilience4cataevents} endpoint over HTTP: the last events of every instance, or of one, kept when
 * {@code resilience4cata.spring.events.buffer-size} is above 0. Off by default: no history and no endpoint.
 */
class EventsEndpointTest {

    @SpringBootApplication(scanBasePackageClasses = EventsEndpointTest.class)
    static class App {
    }

    /** A retry that always fails, and a quiet breaker. */
    @Component
    public static class Quotes {

        @Retry(name = "quotes", maxAttempts = 2, delay = "1ms")
        public String quote(String symbol) {
            throw new IllegalStateException("down: " + symbol);
        }

        @CircuitBreaker(name = "quiet")
        public String quiet() {
            return "ok";
        }
    }

    @Nested
    @SpringBootTest(classes = App.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
            "spring.main.web-application-type=servlet",
            "management.endpoints.web.exposure.include=resilience4cataevents",
            "resilience4cata.spring.events.buffer-size=5"})
    class On {

        @LocalServerPort
        int port;

        @Autowired
        Quotes quotes;

        @Autowired
        EventHistory history;

        @Test
        void servesTheLastEventsOfEveryInstanceAndOfOne() throws Exception {
            assertThatThrownBy(() -> quotes.quote("ACME")).isInstanceOf(IllegalStateException.class);

            assertThat(history.capacity()).isEqualTo(5);
            HttpResponse<String> all = EndpointWriteTest.get(port, "/actuator/resilience4cataevents");
            assertThat(all.statusCode()).isEqualTo(200);
            assertThat(all.body()).contains("\"id\":\"quotes\"", "\"type\":\"Retry.Retrying\"", "\"type\":\"Retry.GaveUp\"",
                    "\"failure\":{\"type\":\"java.lang.IllegalStateException\",\"message\":\"down: ACME\"}");
            HttpResponse<String> one = EndpointWriteTest.get(port, "/actuator/resilience4cataevents/quotes");
            assertThat(one.statusCode()).isEqualTo(200);
            assertThat(one.body()).startsWith("{\"events\":[{\"id\":\"quotes\",\"type\":\"Retry.Retrying\"");
        }

        @Test
        void anInstanceWithoutEventsHasAnEmptyListAndAnUnknownIdIsNotFound() throws Exception {
            assertThat(EndpointWriteTest.get(port, "/actuator/resilience4cataevents/quiet").body())
                    .isEqualTo("{\"events\":[]}");
            assertThat(EndpointWriteTest.get(port, "/actuator/resilience4cataevents/nobody").statusCode()).isEqualTo(404);
        }
    }

    @Nested
    @SpringBootTest(classes = App.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
            "spring.main.web-application-type=servlet",
            "management.endpoints.web.exposure.include=resilience4cataevents"})
    class OffByDefault {

        @LocalServerPort
        int port;

        @Autowired
        ApplicationContext context;

        @Test
        void keepsNoHistoryAndHasNoEndpoint() throws Exception {
            assertThat(context.getBeanNamesForType(EventHistory.class)).isEmpty();
            assertThat(context.getBeanNamesForType(ResilienceEventsEndpoint.class)).isEmpty();
            assertThat(EndpointWriteTest.get(port, "/actuator/resilience4cataevents").statusCode()).isEqualTo(404);
        }
    }

    /** In a nested class: Spring Boot's test scanning leaves out the components nested in a class with tests. */
    @Nested
    class NegativeSize {

        @Test
        void failsTheStartup() {
            SpringApplication application = new SpringApplication(App.class);
            application.setDefaultProperties(java.util.Map.of("spring.main.web-application-type", "none",
                    "resilience4cata.spring.events.buffer-size", "-1"));
            assertThatThrownBy(application::run).hasStackTraceContaining(
                    "[R4C-SPR-007] Invalid value -1 for resilience4cata.spring.events.buffer-size. Use 0 (no history,"
                            + " the default) or the number of events to keep per instance.");
        }
    }

    /** The property's text: what is no number fails the startup with the property's name, blank included. */
    @Nested
    class SizeText {

        private final ApplicationContextRunner runner = new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(ResilienceAutoConfiguration.class));

        @ParameterizedTest
        @ValueSource(strings = {"0", " 0 ", "00", "${EVENTS_NOT_SET:0}"})
        void zeroIsNoHistory(String size) {
            runner.withPropertyValues("resilience4cata.spring.events.buffer-size=" + size)
                    .run(context -> assertThat(context).hasNotFailed().doesNotHaveBean(EventHistory.class));
        }

        @Test
        void spacesAroundTheNumberAreLeftOut() {
            runner.withPropertyValues("resilience4cata.spring.events.buffer-size= 5 ").run(context ->
                    assertThat(context.getBean(EventHistory.class).capacity()).isEqualTo(5));
        }

        @ParameterizedTest
        @ValueSource(strings = {"", "${EVENTS_NOT_SET:}", "abc", "1_000", "5 events"})
        void whatIsNoNumberFailsWithTheNameOfTheProperty(String size) {
            runner.withPropertyValues("resilience4cata.spring.events.buffer-size=" + size)
                    .run(context -> assertThat(context).getFailure()
                            .hasStackTraceContaining("resilience4cata.spring.events.buffer-size"));
        }
    }

    /** An application that builds its own registry without the history: the endpoint would stay empty, so it warns. */
    @Nested
    @ExtendWith(OutputCaptureExtension.class)
    class OwnRegistry {

        @Test
        void aRegistryThatDoesNotCallTheHistoryIsReported(CapturedOutput output) {
            // SpringApplication, not a context runner: it sets up the logging system, which the capture needs.
            SpringApplication application = new SpringApplication(App.class);
            application.addInitializers(context -> ((GenericApplicationContext) context).registerBean(
                    ResilienceRegistry.class, () -> ResilienceRegistry.builder().build()));
            try (ConfigurableApplicationContext context = application.run("--server.port=0",
                    "--resilience4cata.spring.events.buffer-size=5",
                    "--management.endpoints.web.exposure.include=resilience4cataevents")) {
                assertThat(context.getBeanNamesForType(ResilienceEventsEndpoint.class)).hasSize(1);
            }
            assertThat(output).contains("The resilience4cataevents endpoint serves an EventHistory that the"
                    + " ResilienceRegistry bean does not call", "builder.listen(ResilienceEvent.class, history)");
        }

        @Test
        void theIntegrationsRegistryCallsIt(CapturedOutput output) {
            Runners.runner()
                    .withPropertyValues("resilience4cata.spring.events.buffer-size=5",
                            "management.endpoints.web.exposure.include=resilience4cataevents")
                    .run(context -> assertThat(context.getBean(ResilienceRegistry.class)
                            .hasListener(context.getBean(EventHistory.class))).isTrue());
            assertThat(output).doesNotContain("resilience4cataevents endpoint serves an EventHistory");
        }
    }
}
