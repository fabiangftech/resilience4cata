package dev.resilience4cata.nativeimage.plainjava.scenarios;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.Resilient;
import dev.resilience4cata.config.ResilienceConfig;
import dev.resilience4cata.event.CircuitBreakerEvent;
import dev.resilience4cata.nativeimage.scenarios.ScenarioApi;
import dev.resilience4cata.nativeimage.scenarios.ScenarioBackend;
import dev.resilience4cata.nativeimage.scenarios.ScenarioListener;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;
import org.jspecify.annotations.Nullable;

/**
 * The shared scenarios served by the JDK's own HTTP server, with no framework: the registry comes from
 * {@code resilience4cata.properties}, the annotated class from {@code Resilient.create}, and the listener is
 * registered on the builder.
 */
public final class ScenarioServer implements AutoCloseable {

    private final HttpServer server;

    private ScenarioServer(HttpServer server) {
        this.server = server;
    }

    /** Starts a server on a free port of the loopback address. */
    public static ScenarioServer start() throws IOException {
        ScenarioListener listener = new ScenarioListener();
        ResilienceRegistry registry = ResilienceConfig.load()
                .applyTo(ResilienceRegistry.builder().listen(CircuitBreakerEvent.StateTransition.class, listener))
                .build();
        ScenarioBackend backend = new ScenarioBackend();
        ScenarioPolicies policies = Resilient.create(ScenarioPolicies.class, registry, backend);
        ScenarioApi api = new ScenarioApi(registry, backend, policies, listener);

        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/scenarios/", exchange -> {
            try (exchange) {
                answer(exchange, route(api, exchange.getRequestMethod(), exchange.getRequestURI().getPath()));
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

    private static void answer(HttpExchange exchange, @Nullable String body) throws IOException {
        if (body == null) {
            exchange.sendResponseHeaders(404, -1);
            return;
        }
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
        exchange.sendResponseHeaders(200, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }
}
