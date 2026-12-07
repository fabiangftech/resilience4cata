package dev.resilience4cata.micronaut;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import dev.resilience4cata.event.EventHistory;
import dev.resilience4cata.micronaut.fixtures.Outage;
import dev.resilience4cata.micronaut.fixtures.Shipping;
import io.micronaut.context.ApplicationContext;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import io.micronaut.runtime.server.EmbeddedServer;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

/**
 * The {@code resilience4cataevents} endpoint: the last events of every instance, or of one, kept when
 * {@code resilience4cata.micronaut.events.buffer-size} is above 0. Off by default: no history and no endpoint.
 */
class EventsEndpointTest {

    @Test
    void servesTheLastEventsOfEveryInstanceAndOfOne() {
        try (EmbeddedServer server = ApplicationContext.run(EmbeddedServer.class, Map.of(
                "micronaut.server.port", "-1",
                "endpoints.resilience4cataevents.sensitive", "false",
                "resilience4cata.micronaut.events.buffer-size", "5"));
                HttpClient client = server.getApplicationContext().createBean(HttpClient.class, server.getURL())) {
            ApplicationContext context = server.getApplicationContext();
            context.getBean(Outage.class).failNext(2);
            Shipping shipping = context.getBean(Shipping.class);
            for (int i = 0; i < 2; i++) {
                assertThatThrownBy(() -> shipping.quote("p1")).isInstanceOf(RuntimeException.class);
            }

            assertThat(context.getBean(EventHistory.class).capacity()).isEqualTo(5);
            String all = client.toBlocking().retrieve("/resilience4cataevents");
            assertThat(all).contains("\"id\":\"shipping-quotes\"", "\"type\":\"CircuitBreaker.StateTransition\"",
                    "\"from\":\"CLOSED\"", "\"to\":\"OPEN\"");
            String one = client.toBlocking().retrieve("/resilience4cataevents/shipping-quotes");
            assertThat(one).startsWith("{\"events\":[{\"id\":\"shipping-quotes\"");
            String quiet = client.toBlocking().retrieve("/resilience4cataevents/"
                    + "dev.resilience4cata.micronaut.fixtures.Shipping%23track(java.lang.String)");
            assertThat(quiet).isEqualTo("{\"events\":[]}");
            assertThatThrownBy(() -> client.toBlocking().retrieve("/resilience4cataevents/nobody"))
                    .isInstanceOf(HttpClientResponseException.class).hasMessageContaining("Not Found");
        }
    }

    @Test
    void offByDefault() {
        try (ApplicationContext context = ApplicationContext.run()) {
            assertThat(context.findBean(EventHistory.class)).isEmpty();
            assertThat(context.findBean(ResilienceEventsEndpoint.class)).isEmpty();
        }
    }

    @Test
    void anInvalidBufferSizeFailsTheStartup() {
        for (String value : new String[] {"-1", "many"}) {
            assertThatThrownBy(() -> ApplicationContext.run(Map.of("resilience4cata.micronaut.events.buffer-size", value)))
                    .hasStackTraceContaining("[R4C-MN-006] Invalid value '" + value
                            + "' for resilience4cata.micronaut.events.buffer-size. Use 0 (no history, the default) or the"
                            + " number of events to keep per instance.");
        }
    }

    @Test
    void aRegistryThatDoesNotCallTheHistoryIsReported() {
        Logger logger = (Logger) LoggerFactory.getLogger(ResilienceEventsEndpoint.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            try (ApplicationContext context = ApplicationContext.run(Map.of(
                    "resilience4cata.micronaut.events.buffer-size", "5", "test.own-registry", "true"))) {
                context.getBean(ResilienceEventsEndpoint.class);
            }
            assertThat(appender.list).singleElement().extracting(ILoggingEvent::getFormattedMessage).asString()
                    .startsWith("The resilience4cataevents endpoint serves an EventHistory that the ResilienceRegistry"
                            + " bean does not call")
                    .contains("builder.listen(ResilienceEvent.class, history)");

            appender.list.clear();
            try (ApplicationContext context = ApplicationContext.run(Map.of(
                    "resilience4cata.micronaut.events.buffer-size", "5"))) {
                context.getBean(ResilienceEventsEndpoint.class);
            }
            assertThat(appender.list).isEmpty();
        } finally {
            logger.detachAppender(appender);
        }
    }
}
