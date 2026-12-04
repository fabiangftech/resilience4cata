package dev.resilience4cata.examples.docs.httpcalls.feign;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import dev.resilience4cata.CallNotPermittedException;
import dev.resilience4cata.CircuitBreakerState;
import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.Resilient;
import feign.AsyncFeign;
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
 * The same scenarios as {@link FeignClientTest} with {@code AsyncFeign}: the methods return a
 * {@code CompletableFuture}, so the policies run asynchronously, judge a failed future by its cause, and retry by
 * calling the method again, which sends a new request.
 */
class AsyncFeignClientTest {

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

    // tag::http-calls-feign-async-wiring[]
    static AsyncPriceApi connect(String url, ResilienceRegistry registry) {
        AsyncPriceApi feign = AsyncFeign.<Object>builder()
                .retryer(Retryer.NEVER_RETRY)
                .options(new Request.Options(1, TimeUnit.SECONDS, 1, TimeUnit.SECONDS, true))
                .target(AsyncPriceApi.class, url);
        return Resilient.of(AsyncPriceApi.class, feign, registry);
    }
    // end::http-calls-feign-async-wiring[]

    @Test
    void theAsyncFeignProxyIsWrappedInTheGeneratedClass() {
        AsyncPriceApi prices = connect(url, ResilienceRegistry.builder().build());

        assertThat(prices.getClass().getName()).isEqualTo(AsyncPriceApi.class.getName() + "$Resilient");
        assertThat(prices.price("abc").join()).isEqualTo("42");
        assertThat(requests).hasValue(1);
    }

    @Test
    void serverErrorsAreRetried() {
        statuses.addAll(List.of(503, 503, 200));
        AsyncPriceApi prices = connect(url, ResilienceRegistry.builder().build());

        assertThat(prices.price("abc").join()).isEqualTo("42");
        assertThat(requests).hasValue(3);
    }

    @Test
    void clientErrorsAreNeitherRetriedNorCountedByTheBreaker() {
        statuses.add(404);
        ResilienceRegistry registry = ResilienceRegistry.builder().build();
        AsyncPriceApi prices = connect(url, registry);

        assertThatThrownBy(() -> prices.price("nope").join()).hasCauseInstanceOf(FeignException.NotFound.class);
        assertThat(requests).hasValue(1);
        assertThat(registry.circuitBreaker("async-prices").snapshot().bufferedCalls()).isZero();
    }

    @Test
    void anUnreachableServiceIsRetriedThenTheDefaultMethodFallbackAnswers() {
        server.stop(0); // nothing listens on that port any more: connection refused

        assertThat(connect(url, ResilienceRegistry.builder().build()).price("abc").join()).isEqualTo("unknown");
    }

    @Test
    void aSlowAnswerEndsOnFeignsReadTimeoutAndIsRetried() {
        statuses.add(SLOW);
        AsyncPriceApi prices = connect(url, ResilienceRegistry.builder().build());

        assertThat(prices.price("abc").join()).isEqualTo("unknown");
        assertThat(requests).as("three attempts, each ended by the 1 s read timeout").hasValue(3);
    }

    @Test
    void anOpenBreakerStopsTheRetriesBeforeTheServiceIsCalledAgain() {
        statuses.add(500);
        ResilienceRegistry registry = ResilienceRegistry.builder()
                .circuitBreakerInstance("async-prices", b -> b.windowSize(2).minimumCalls(2))
                .build();
        AsyncPriceApi prices = connect(url, registry);

        assertThatThrownBy(() -> prices.price("abc").join()).hasCauseInstanceOf(CallNotPermittedException.class);
        assertThat(requests).as("the third attempt was rejected without a request").hasValue(2);
        assertThat(registry.circuitBreaker("async-prices").state()).isEqualTo(CircuitBreakerState.OPEN);
    }
}
