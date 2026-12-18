package dev.resilience4cata.loadtest.quarkus.r4j;

import dev.resilience4cata.loadtest.common.DownstreamClient;
import dev.resilience4cata.loadtest.r4j.R4jDownstream;
import jakarta.annotation.PreDestroy;
import jakarta.inject.Singleton;

/**
 * Resilience4j in a Quarkus bean, used in code: it has no Quarkus extension, so this is what an application writes. The
 * decorators are the plain Java service's ({@link R4jDownstream}, whose Javadoc lists the fairness adjustments: its
 * time limiter runs each attempt on a virtual thread of its own).
 */
@Singleton
public class DownstreamCalls {

    private final R4jDownstream downstream = new R4jDownstream(DownstreamClient.fromEnvironment());

    /**
     * Calls the stub.
     *
     * @return the response body
     * @throws Exception the call's failure, or a policy's
     */
    public String call() throws Exception {
        return downstream.call();
    }

    @PreDestroy
    void close() {
        downstream.close();
    }
}
