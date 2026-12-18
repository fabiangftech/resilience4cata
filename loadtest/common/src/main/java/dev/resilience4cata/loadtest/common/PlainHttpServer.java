package dev.resilience4cata.loadtest.common;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;
import java.util.function.Function;

/**
 * The HTTP server of the plain Java services: the JDK's {@link HttpServer}, one virtual thread per request, with
 * {@code GET /work} (the protected downstream call) and {@code GET /health}.
 *
 * <p>The services and the stub start with {@code -Dsun.net.httpserver.nodelay=true} (their {@code launch.args}):
 * the JDK server leaves Nagle's algorithm on by default, where Tomcat and Netty turn it off, and on Linux a response
 * then waited for the client's delayed acknowledgement. In a first AWS run (2026-12-18) the plain Java services
 * answered in 46 to 91 ms at a median where Spring Boot answered in 2.5 ms.
 */
public final class PlainHttpServer {

    /** The environment variable with the port to listen on (default 8080). */
    public static final String PORT_VARIABLE = "PORT";

    /** The work of one request. */
    @FunctionalInterface
    public interface Work {
        /**
         * Does the work.
         *
         * @return the response body
         * @throws Exception if it fails
         */
        String run() throws Exception;
    }

    private PlainHttpServer() {
    }

    /**
     * Starts the server on {@value #PORT_VARIABLE} and returns it.
     *
     * @param work what {@code /work} does
     * @param outcomes the outcome of each exception {@code work} throws
     * @return the started server
     * @throws IOException if the port cannot be bound
     */
    public static HttpServer start(Work work, Function<Throwable, Outcome> outcomes) throws IOException {
        return start(port(8080), work, outcomes);
    }

    /**
     * Starts the server and returns it.
     *
     * @param port the port to listen on
     * @param work what {@code /work} does
     * @param outcomes the outcome of each exception {@code work} throws
     * @return the started server
     * @throws IOException if the port cannot be bound
     */
    public static HttpServer start(int port, Work work, Function<Throwable, Outcome> outcomes) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress(port), 4096);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/work", exchange -> {
            int status;
            String body;
            try {
                body = work.run();
                status = Outcome.OK.status();
            } catch (Exception e) {
                if (e instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                Outcome outcome = outcomes.apply(e);
                status = outcome.status();
                body = outcome.name();
            }
            respond(exchange, status, body);
        });
        server.createContext("/health", exchange -> respond(exchange, 200, "UP"));
        server.start();
        return server;
    }

    /**
     * The port in {@value #PORT_VARIABLE}.
     *
     * @param fallback the port when the variable is not set
     * @return the port
     */
    public static int port(int fallback) {
        String port = System.getenv(PORT_VARIABLE);
        return port == null || port.isBlank() ? fallback : Integer.parseInt(port);
    }

    /**
     * Sends a plain-text response and closes the exchange.
     *
     * @param exchange the exchange
     * @param status the status
     * @param body the body
     * @throws IOException if the response cannot be written
     */
    public static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "text/plain");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }
}
