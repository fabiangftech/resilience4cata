package dev.resilience4cata.spring.endpoint;

import static org.assertj.core.api.Assertions.assertThat;

import dev.resilience4cata.CircuitBreakerState;
import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.annotation.CircuitBreaker;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.stereotype.Component;

/**
 * The endpoint's write operation over HTTP, on Spring MVC and Tomcat: {@code POST /actuator/resilience4cata/{instance}}
 * with {@code {"circuitBreaker": "force-open"}} or {@code "reset"}. The endpoint's access is read-only by default, so
 * the operation answers only once it is unrestricted.
 */
class EndpointWriteTest {

    @SpringBootApplication(scanBasePackageClasses = EndpointWriteTest.class)
    static class App {
    }

    /** A circuit breaker to control. */
    @Component
    public static class Inventory {

        @CircuitBreaker(name = "inventory")
        public String stock(String item) {
            return "in stock: " + item;
        }
    }

    @Nested
    @SpringBootTest(classes = App.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
            "spring.main.web-application-type=servlet",
            "management.endpoints.web.exposure.include=resilience4cata",
            "management.endpoint.resilience4cata.access=unrestricted"})
    class Unrestricted {

        @LocalServerPort
        int port;

        @Autowired
        ResilienceRegistry registry;

        @Test
        void forceOpenRejectsEveryCallUntilAReset() throws Exception {
            HttpResponse<String> opened = post(port, "/actuator/resilience4cata/inventory",
                    "{\"circuitBreaker\": \"force-open\"}");
            assertThat(opened.statusCode()).isEqualTo(200);
            assertThat(opened.body()).as("the instance's snapshot after the change")
                    .contains("\"id\":\"inventory\"", "\"state\":\"FORCED_OPEN\"");
            assertThat(registry.circuitBreaker("inventory").state()).isEqualTo(CircuitBreakerState.FORCED_OPEN);

            HttpResponse<String> reset = post(port, "/actuator/resilience4cata/inventory",
                    "{\"circuitBreaker\": \"reset\"}");
            assertThat(reset.statusCode()).isEqualTo(200);
            assertThat(reset.body()).contains("\"state\":\"CLOSED\"");
            assertThat(registry.circuitBreaker("inventory").state()).isEqualTo(CircuitBreakerState.CLOSED);
        }

        @Test
        void anInstanceWithNoCircuitBreakerIsNotFound() throws Exception {
            assertThat(post(port, "/actuator/resilience4cata/nobody", "{\"circuitBreaker\": \"reset\"}").statusCode())
                    .isEqualTo(404);
        }

        @Test
        void anUnknownOperationIsABadRequestAndChangesNothing() throws Exception {
            assertThat(post(port, "/actuator/resilience4cata/inventory", "{\"circuitBreaker\": \"close\"}")
                    .statusCode()).isEqualTo(400);
            assertThat(post(port, "/actuator/resilience4cata/inventory", "{}").statusCode()).isEqualTo(400);
            assertThat(registry.circuitBreaker("inventory").state()).isEqualTo(CircuitBreakerState.CLOSED);
        }
    }

    @Nested
    @SpringBootTest(classes = App.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
            "spring.main.web-application-type=servlet",
            "management.endpoints.web.exposure.include=resilience4cata"})
    class ReadOnlyByDefault {

        @LocalServerPort
        int port;

        @Autowired
        ResilienceRegistry registry;

        @Test
        void theWriteOperationIsNotAvailable() throws Exception {
            HttpResponse<String> response = post(port, "/actuator/resilience4cata/inventory",
                    "{\"circuitBreaker\": \"force-open\"}");
            assertThat(response.statusCode()).isEqualTo(405);
            assertThat(registry.circuitBreaker("inventory").state()).isEqualTo(CircuitBreakerState.CLOSED);
            assertThat(get(port, "/actuator/resilience4cata/inventory").statusCode()).as("reading still works")
                    .isEqualTo(200);
        }
    }

    static HttpResponse<String> post(int port, String path, String json) throws Exception {
        return HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json)).build(), HttpResponse.BodyHandlers.ofString());
    }

    static HttpResponse<String> get(int port, String path) throws Exception {
        return HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .GET().build(), HttpResponse.BodyHandlers.ofString());
    }
}
