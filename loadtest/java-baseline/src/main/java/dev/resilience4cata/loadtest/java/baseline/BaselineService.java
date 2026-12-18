package dev.resilience4cata.loadtest.java.baseline;

import dev.resilience4cata.loadtest.common.DownstreamClient;
import dev.resilience4cata.loadtest.common.Outcome;
import dev.resilience4cata.loadtest.common.PlainHttpServer;
import java.io.IOException;

/**
 * Plain Java without resilience: the JDK HTTP server on virtual threads calls the stub through the JDK HttpClient, with
 * nothing in between but the client's own 2 s backstop timeout. What the resilience4cata and Resilience4j services add
 * is measured against it.
 */
public final class BaselineService {

    private BaselineService() {
    }

    /**
     * Starts the service.
     *
     * @param args unused
     * @throws IOException if the port cannot be bound
     */
    public static void main(String[] args) throws IOException {
        DownstreamClient client = DownstreamClient.fromEnvironment();
        PlainHttpServer.start(client::call, Outcome::ofOther);
    }
}
