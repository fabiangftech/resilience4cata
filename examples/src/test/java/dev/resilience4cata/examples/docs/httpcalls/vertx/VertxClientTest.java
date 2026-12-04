package dev.resilience4cata.examples.docs.httpcalls.vertx;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import dev.resilience4cata.CallNotPermittedException;
import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.Resilient;
import dev.resilience4cata.examples.docs.httpcalls.InventoryClient.ClientError;
import io.vertx.core.Context;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.ext.web.client.WebClient;
import io.vertx.ext.web.client.WebClientOptions;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * A Vert.x WebClient behind an interface that returns a CompletionStage, wrapped with {@code Resilient.of}, against a
 * real HTTP server: the docs/en/guides/http-calls.md scenarios, and a call from the event loop.
 */
class VertxClientTest {

    /** Queued instead of a status: answer 200, but only after 30 seconds. */
    private static final int SLOW = -1;

    private final Queue<Integer> statuses = new ConcurrentLinkedQueue<>();
    private final AtomicInteger requests = new AtomicInteger();
    private volatile int last = 200;
    private HttpServer server;
    private Vertx vertx;
    private WebClient web;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/stock/", exchange -> {
            requests.incrementAndGet();
            Integer next = statuses.poll();
            int status = next != null ? next : last;
            last = status;
            if (status == SLOW) {
                try {
                    Thread.sleep(30_000); // far beyond the request's 1 s timeout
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
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.start();
        vertx = Vertx.vertx();
        web = WebClient.create(vertx, new WebClientOptions()
                .setDefaultHost("localhost").setDefaultPort(server.getAddress().getPort()));
    }

    @AfterEach
    void stop() throws Exception {
        server.stop(0);
        web.close();
        vertx.close().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
    }

    private StockApi connect(ResilienceRegistry registry) {
        // tag::http-calls-vertx-wiring[]
        StockApi stock = Resilient.of(StockApi.class, new VertxStockApi(web), registry);
        // end::http-calls-vertx-wiring[]
        return stock;
    }

    private static <T> T join(java.util.concurrent.CompletionStage<T> stage) {
        return stage.toCompletableFuture().join();
    }

    @Test
    void serverErrorsAreRetried() {
        statuses.addAll(List.of(503, 503, 200));

        assertThat(join(connect(ResilienceRegistry.builder().build()).stock("abc"))).isEqualTo(42);
        assertThat(requests).hasValue(3);
    }

    @Test
    void clientErrorsAreNeitherRetriedNorCountedByTheBreaker() {
        statuses.add(404);
        ResilienceRegistry registry = ResilienceRegistry.builder().build();

        assertThatThrownBy(() -> join(connect(registry).stock("nope"))).hasCauseInstanceOf(ClientError.class);
        assertThat(requests).hasValue(1);
        assertThat(registry.circuitBreaker("stock").snapshot().bufferedCalls()).isZero();
    }

    @Test
    void aSlowAnswerEndsOnTheRequestTimeoutAndIsRetried() {
        statuses.addAll(List.of(SLOW, 200));

        assertThat(join(connect(ResilienceRegistry.builder().build()).stock("abc"))).isEqualTo(42);
        assertThat(requests).hasValue(2);
    }

    @Test
    void anOpenBreakerStopsTheRetriesBeforeTheServiceIsCalledAgain() {
        statuses.add(500);
        ResilienceRegistry registry = ResilienceRegistry.builder()
                .circuitBreakerInstance("stock", b -> b.windowSize(2).minimumCalls(2))
                .build();

        assertThatThrownBy(() -> join(connect(registry).stock("abc"))).hasCauseInstanceOf(CallNotPermittedException.class);
        assertThat(requests).as("the third attempt was rejected without a request").hasValue(2);
    }

    @Test
    void fromTheEventLoopTheResultComesBackOnTheEventLoopThroughFromCompletionStage() throws Exception {
        statuses.addAll(List.of(503, 200)); // the retry runs on a virtual thread, off the event loop
        StockApi stock = connect(ResilienceRegistry.builder().build());
        CompletableFuture<Boolean> onEventLoop = new CompletableFuture<>();
        CompletableFuture<Integer> value = new CompletableFuture<>();

        vertx.runOnContext(ignored -> {
            // tag::http-calls-vertx-event-loop[]
            Context context = vertx.getOrCreateContext();
            Future<Integer> answer = Future.fromCompletionStage(stock.stock("abc"), context);
            answer.onSuccess(units -> {
                // back on the event loop, whichever thread completed the stage
            });
            // end::http-calls-vertx-event-loop[]
            answer.onComplete(result -> {
                onEventLoop.complete(Context.isOnEventLoopThread());
                value.complete(result.result());
            });
        });

        assertThat(value.get(5, TimeUnit.SECONDS)).isEqualTo(42);
        assertThat(onEventLoop.get()).isTrue();
        assertThat(requests).hasValue(2);
    }

    @Test
    void aMethodThatReturnsAVertxFutureIsNotProtected() {
        statuses.add(503);
        FutureStockApi plain = sku -> web.get("/stock/" + sku).send()
                .compose(response -> response.statusCode() == 200
                        ? Future.succeededFuture(response.bodyAsString())
                        : Future.failedFuture("HTTP " + response.statusCode()));
        FutureStockApi stock = Resilient.of(FutureStockApi.class, plain, ResilienceRegistry.builder().build());

        assertThatThrownBy(() -> join(stock.stock("abc").toCompletionStage())).hasMessageContaining("HTTP 503");
        assertThat(requests).as("no retry").hasValue(1);
    }
}
