package dev.resilience4cata.loadtest.java.cata;

import dev.resilience4cata.CallRejectedException;
import dev.resilience4cata.CallTimeoutException;
import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.Resilient;
import dev.resilience4cata.loadtest.common.DownstreamClient;
import dev.resilience4cata.loadtest.common.Outcome;
import dev.resilience4cata.loadtest.common.PlainHttpServer;
import java.io.IOException;

/**
 * Plain Java with resilience4cata: the JDK HTTP server on virtual threads calls {@link Downstream}, the annotated
 * interface wrapped around the HttpClient call with {@code Resilient.of}. No fairness adjustment: every policy runs on
 * the request's thread.
 */
public final class CataService {

    private CataService() {
    }

    /**
     * Starts the service.
     *
     * @param args unused
     * @throws IOException if the port cannot be bound
     */
    public static void main(String[] args) throws IOException {
        DownstreamClient client = DownstreamClient.fromEnvironment();
        ResilienceRegistry registry = ResilienceRegistry.builder().build();
        Downstream downstream = Resilient.of(Downstream.class, client::call, registry);
        PlainHttpServer.start(downstream::call, CataService::outcome);
    }

    static Outcome outcome(Throwable failure) {
        if (failure instanceof CallRejectedException) {
            return Outcome.REJECTED;
        }
        if (failure instanceof CallTimeoutException) {
            return Outcome.TIMED_OUT;
        }
        return Outcome.ofOther(failure);
    }
}
