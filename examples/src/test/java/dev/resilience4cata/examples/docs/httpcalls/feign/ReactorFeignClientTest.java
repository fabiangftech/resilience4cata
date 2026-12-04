package dev.resilience4cata.examples.docs.httpcalls.feign;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import dev.resilience4cata.CallNotPermittedException;
import dev.resilience4cata.CircuitBreakerState;
import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.Resilient;
import feign.codec.StringDecoder;
import feign.reactive.ReactorDecoder;
import feign.reactive.ReactorFeign;
import feign.FeignException;
import feign.Request;
import feign.Retryer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The same scenarios as {@link FeignClientTest} with Feign's Reactor wrapper ({@code ReactorFeign}): the methods
 * return a {@code Mono}, so the policies run when it is subscribed, and retry by calling the method again for a new
 * {@code Mono}, which sends a new request.
 */
class ReactorFeignClientTest {

    /** Queued instead of a status: answer 200, but only after 30 seconds. */
    private static final int SLOW = -1;

    private final Queue<Integer> statuses = new ConcurrentLinkedQueue<>();
    private final AtomicInteger requests = new AtomicInteger();
    private volatile int last = 200;
    private HttpServer server;
    private String url;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/prices/", exchange -> {
            requests.incrementAndGet();
            Integer next = statuses.poll();
            int status = next != null ? next : last;
            last = status;
            if (status == SLOW) {
                try {
                    Thread.sleep(30_000); // far beyond Feign's 1 s read timeout
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                status = 200;
            }
            byte[] body = (status == 200 ? "42" : "error").getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor()); // a slow answer must not block the next request
        server.start();
        url = "http://localhost:" + server.getAddress().getPort();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    // tag::http-calls-feign-reactor-wiring[]
    static ReactorPriceApi connect(String url, ResilienceRegistry registry) {
        ReactorPriceApi feign = ReactorFeign.builder()
                .decoder(new ReactorDecoder(new StringDecoder())) // reads the Mono's value type
                .retryer(Retryer.NEVER_RETRY)
                .options(new Request.Options(1, TimeUnit.SECONDS, 1, TimeUnit.SECONDS, true))
                .target(ReactorPriceApi.class, url);
        return Resilient.of(ReactorPriceApi.class, feign, registry);
    }
    // end::http-calls-feign-reactor-wiring[]

    @Test
    void theReactorFeignProxyIsWrappedInTheGeneratedClass() {
        ReactorPriceApi prices = connect(url, ResilienceRegistry.builder().build());

        assertThat(prices.getClass().getName()).isEqualTo(ReactorPriceApi.class.getName() + "$Resilient");
        assertThat(prices.price("abc").block()).isEqualTo("42");
        assertThat(requests).hasValue(1);
    }

    @Test
    void serverErrorsAreRetried() {
        statuses.addAll(List.of(503, 503, 200));
        ReactorPriceApi prices = connect(url, ResilienceRegistry.builder().build());

        assertThat(prices.price("abc").block()).isEqualTo("42");
        assertThat(requests).hasValue(3);
    }

    @Test
    void clientErrorsAreNeitherRetriedNorCountedByTheBreaker() {
        statuses.add(404);
        ResilienceRegistry registry = ResilienceRegistry.builder().build();
        ReactorPriceApi prices = connect(url, registry);

        assertThatThrownBy(() -> prices.price("nope").block()).isInstanceOf(FeignException.NotFound.class);
        assertThat(requests).hasValue(1);
        assertThat(registry.circuitBreaker("reactor-prices").snapshot().bufferedCalls()).isZero();
    }

    @Test
    void anUnreachableServiceIsRetriedThenTheHandlerFallbackAnswers() {
        server.stop(0); // nothing listens on that port any more: connection refused

        assertThat(connect(url, ResilienceRegistry.builder().build()).price("abc").block()).isEqualTo("unknown");
    }

    @Test
    void aSlowAnswerEndsOnFeignsReadTimeoutAndIsRetried() {
        statuses.add(SLOW);
        ReactorPriceApi prices = connect(url, ResilienceRegistry.builder().build());

        assertThat(prices.price("abc").block()).isEqualTo("unknown");
        assertThat(requests).as("three attempts, each ended by the 1 s read timeout").hasValue(3);
    }

    @Test
    void anOpenBreakerStopsTheRetriesBeforeTheServiceIsCalledAgain() {
        statuses.add(500);
        ResilienceRegistry registry = ResilienceRegistry.builder()
                .circuitBreakerInstance("reactor-prices", b -> b.windowSize(2).minimumCalls(2))
                .build();
        ReactorPriceApi prices = connect(url, registry);

        assertThatThrownBy(() -> prices.price("abc").block()).isInstanceOf(CallNotPermittedException.class);
        assertThat(requests).as("the third attempt was rejected without a request").hasValue(2);
        assertThat(registry.circuitBreaker("reactor-prices").state()).isEqualTo(CircuitBreakerState.OPEN);
    }
}
