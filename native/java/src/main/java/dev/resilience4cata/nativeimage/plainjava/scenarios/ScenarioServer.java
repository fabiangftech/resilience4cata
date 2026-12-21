package dev.resilience4cata.nativeimage.plainjava.scenarios;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.resilience4cata.CallTimeoutException;
import dev.resilience4cata.Deadline;
import dev.resilience4cata.DeadlineExceededException;
import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.Resilient;
import dev.resilience4cata.config.ResilienceConfig;
import dev.resilience4cata.event.CircuitBreakerEvent;
import dev.resilience4cata.event.EventHistory;
import dev.resilience4cata.event.ResilienceEvent;
import dev.resilience4cata.nativeimage.scenarios.FeatureApi;
import dev.resilience4cata.nativeimage.scenarios.FeatureBackend;
import dev.resilience4cata.nativeimage.scenarios.FeatureContext;
import dev.resilience4cata.nativeimage.scenarios.ScenarioApi;
import dev.resilience4cata.nativeimage.scenarios.ScenarioBackend;
import dev.resilience4cata.nativeimage.scenarios.ScenarioListener;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.Executors;
import org.jspecify.annotations.Nullable;

/**
 * The shared scenarios served by the JDK's own HTTP server, with no framework: the registry comes from
 * {@code resilience4cata.properties}, the annotated class from {@code Resilient.create}, and the listener is
 * registered on the builder. The 1.4.0 features ({@code /features}) too: the event history and the context propagator
 * are registered on the builder, and {@code /features/deadline/*} opens a deadline from the request's
 * {@code X-Request-Timeout} header, as the deadlines guide shows for the JDK's server.
 */
public final class ScenarioServer implements AutoCloseable {

    private final HttpServer server;

    private ScenarioServer(HttpServer server) {
        this.server = server;
    }

    /** Starts a server on a free port of the loopback address. */
    public static ScenarioServer start() throws IOException {
        ScenarioListener listener = new ScenarioListener();
        EventHistory history = EventHistory.create(50);
        ResilienceRegistry registry = ResilienceConfig.load()
                .applyTo(ResilienceRegistry.builder()
                        .listen(CircuitBreakerEvent.StateTransition.class, listener)
                        .listen(ResilienceEvent.class, history)
                        .contextPropagator(FeatureContext.PROPAGATOR))
                .build();
        ScenarioBackend backend = new ScenarioBackend();
        ScenarioPolicies policies = Resilient.create(ScenarioPolicies.class, registry, backend);
        ScenarioApi api = new ScenarioApi(registry, backend, policies, listener);
        FeatureBackend featureBackend = new FeatureBackend();
        FeatureApi features = new FeatureApi(registry, featureBackend,
                Resilient.create(FeaturePolicies.class, registry, featureBackend));

        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/scenarios/", exchange -> {
            try (exchange) {
                answer(exchange, route(api, exchange.getRequestMethod(), exchange.getRequestURI().getPath()));
            }
        });
        server.createContext("/features/", exchange -> {
            try (exchange) {
                String path = exchange.getRequestURI().getPath();
                if (path.startsWith("/features/deadline/")) {
                    answerInsideDeadline(exchange, features, path.substring("/features/deadline/".length()));
                } else {
                    answer(exchange, route(features, history, registry, exchange.getRequestMethod(), path));
                }
            }
        });
        server.start();
        return new ScenarioServer(server);
    }

    public URI uri() {
        return URI.create("http://localhost:" + server.getAddress().getPort());
    }

    @Override
    public void close() {
        server.stop(0);
    }

    private static @Nullable String route(ScenarioApi api, String method, String path) {
        String route = path.substring("/scenarios/".length());
        if (method.equals("POST")) {
            if (route.startsWith("backend/failures/")) {
                return api.fail(Integer.parseInt(route.substring("backend/failures/".length())));
            }
            return switch (route) {
                case "reset" -> api.reset();
                case "backend/release" -> api.release();
                case "breaker/force-open" -> api.forceOpen();
                default -> null;
            };
        }
        return switch (route) {
            case "backend/calls" -> api.calls();
            case "backend/held" -> api.held();
            case "beans" -> api.beans();
            case "rate/permits" -> api.permits();
            case "breaker/transitions" -> api.transitions();
            default -> route.contains("/") ? null : api.run(route);
        };
    }

    private static @Nullable String route(FeatureApi api, EventHistory history, ResilienceRegistry registry,
            String method, String path) {
        String route = path.substring("/features/".length());
        if (method.equals("POST")) {
            if (route.startsWith("backend/failures/")) {
                return api.fail(Integer.parseInt(route.substring("backend/failures/".length())));
            }
            return route.equals("reset") ? api.reset() : null;
        }
        if (route.startsWith("breaker/")) {
            return api.breaker(route.substring("breaker/".length()));
        }
        if (route.equals("events")) {
            return history.toMap().toString();
        }
        if (route.startsWith("events/")) {
            // As the frameworks' endpoints: 404 when no policy has that id.
            String id = route.substring("events/".length());
            return registry.snapshot().only(id).isEmpty() ? null : history.toMap(id).toString();
        }
        return switch (route) {
            case "backend/calls" -> api.calls();
            case "beans" -> api.beans();
            case "attempts/stats" -> api.attemptStats();
            case "context" -> api.context();
            default -> route.contains("/") ? null : api.run(route);
        };
    }

    /** The deadlines guide's handler for the JDK's server: the deadline from the header, 504 when out of time. */
    private static void answerInsideDeadline(HttpExchange exchange, FeatureApi api, String name) throws IOException {
        String header = exchange.getRequestHeaders().getFirst(FeatureApi.TIMEOUT_HEADER); // milliseconds
        Duration allowed = header != null ? Duration.ofMillis(Long.parseLong(header)) : Duration.ofSeconds(2);
        int status;
        String body;
        try {
            body = Deadline.after(allowed).call(() -> api.underRequestDeadline(name));
            status = 200;
        } catch (CallTimeoutException | DeadlineExceededException outOfTime) {
            body = "out of time";
            status = 504;
        }
        answer(exchange, status, body);
    }

    private static void answer(HttpExchange exchange, @Nullable String body) throws IOException {
        if (body == null) {
            exchange.sendResponseHeaders(404, -1);
            return;
        }
        answer(exchange, 200, body);
    }

    private static void answer(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }
}
