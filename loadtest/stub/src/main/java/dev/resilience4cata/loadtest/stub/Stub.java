package dev.resilience4cata.loadtest.stub;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.resilience4cata.loadtest.common.PlainHttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;

/**
 * The downstream service of the HTTP load test: the JDK's HTTP server on virtual threads.
 *
 * <ul>
 *   <li>{@code GET /data} on {@code DATA_PORT} (default 9080) waits the current latency, then answers 200 with a
 *       small body, or 503 with the current failure ratio.</li>
 *   <li>{@code GET /mode?latencyMs=<n>&failureRatio=<0..1>} on {@code ADMIN_PORT} (default 9081) changes the mode
 *       at once (either parameter alone is fine) and answers the new mode; {@code GET /health} answers UP. The load
 *       generator switches scenarios this way in the middle of a run.</li>
 * </ul>
 *
 * <p>The default mode is a latency of 2 ms and no failures.
 */
public final class Stub {

    private static final String BODY = "{\"id\":42,\"name\":\"resilience4cata load test\",\"items\":[1,2,3,4,5,6,7,8],"
            + "\"note\":\"a small downstream answer\"}";

    private volatile long latencyMicros = 2_000;
    private volatile double failureRatio;

    private Stub() {
    }

    /**
     * Starts the stub.
     *
     * @param args unused
     * @throws IOException if a port cannot be bound
     */
    public static void main(String[] args) throws IOException {
        Stub stub = new Stub();
        int dataPort = port("DATA_PORT", 9080);
        int adminPort = port("ADMIN_PORT", 9081);
        HttpServer data = HttpServer.create(new InetSocketAddress(dataPort), 4096);
        data.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        data.createContext("/data", stub::data);
        data.start();
        HttpServer admin = HttpServer.create(new InetSocketAddress(adminPort), 64);
        admin.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        admin.createContext("/mode", stub::mode);
        admin.createContext("/health", exchange -> PlainHttpServer.respond(exchange, 200, "UP"));
        admin.start();
        System.out.println("stub: data on " + dataPort + ", admin on " + adminPort + ", " + stub.describe());
    }

    private void data(HttpExchange exchange) throws IOException {
        long latency = latencyMicros;
        if (latency > 0) {
            try {
                Thread.sleep(Duration.ofNanos(latency * 1000));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        double ratio = failureRatio;
        if (ratio > 0 && ThreadLocalRandom.current().nextDouble() < ratio) {
            PlainHttpServer.respond(exchange, 503, "failure");
        } else {
            PlainHttpServer.respond(exchange, 200, BODY);
        }
    }

    private void mode(HttpExchange exchange) throws IOException {
        String query = exchange.getRequestURI().getQuery();
        if (query != null) {
            for (String pair : query.split("&")) {
                int eq = pair.indexOf('=');
                if (eq < 0) {
                    continue;
                }
                String value = pair.substring(eq + 1);
                switch (pair.substring(0, eq)) {
                    case "latencyMs" -> latencyMicros = Math.round(Double.parseDouble(value) * 1000);
                    case "failureRatio" -> failureRatio = Double.parseDouble(value);
                    default -> {
                        PlainHttpServer.respond(exchange, 400, "unknown parameter: " + pair);
                        return;
                    }
                }
            }
        }
        String mode = describe();
        System.out.println("stub: " + mode);
        PlainHttpServer.respond(exchange, 200, mode);
    }

    private String describe() {
        return String.format(Locale.ROOT, "latencyMs=%.3f failureRatio=%.3f", latencyMicros / 1000.0, failureRatio);
    }

    private static int port(String variable, int fallback) {
        String value = System.getenv(variable);
        return value == null || value.isBlank() ? fallback : Integer.parseInt(value);
    }
}
