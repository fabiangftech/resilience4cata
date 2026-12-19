package dev.resilience4cata.loadtest.java.r4j;

import dev.resilience4cata.loadtest.common.DownstreamClient;
import dev.resilience4cata.loadtest.common.PlainHttpServer;
import dev.resilience4cata.loadtest.r4j.R4jDownstream;
import dev.resilience4cata.loadtest.r4j.R4jOutcomes;
import java.io.IOException;

/**
 * Plain Java with Resilience4j: the JDK HTTP server on virtual threads calls the stub through Resilience4j's core API
 * decorators ({@link R4jDownstream}, whose Javadoc lists the fairness adjustments: its time limiter runs each attempt
 * on a virtual thread of its own).
 */
public final class R4jService {

    private R4jService() {
    }

    /**
     * Starts the service.
     *
     * @param args unused
     * @throws IOException if the port cannot be bound
     */
    public static void main(String[] args) throws IOException {
        R4jDownstream downstream = new R4jDownstream(DownstreamClient.fromEnvironment());
        PlainHttpServer.start(downstream::call, R4jOutcomes::of);
    }
}
