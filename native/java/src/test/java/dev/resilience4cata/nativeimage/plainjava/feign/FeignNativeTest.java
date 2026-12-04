package dev.resilience4cata.nativeimage.plainjava.feign;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.Resilient;
import feign.AsyncFeign;
import feign.Feign;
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
 * Feign clients wrapped with {@code Resilient.of}, on the JVM ({@code test}) and inside a GraalVM native image
 * ({@code nativeTest}): Feign builds a JDK proxy and reads its annotations by reflection, so the image needs the
 * metadata in src/test/resources/META-INF/native-image (the proxy, the interfaces' methods for Feign's contract and
 * its default-method handler). The generated classes need nothing more than what the processor ships.
 */
class FeignNativeTest {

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
                    Thread.sleep(30_000);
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
        url = "http://localhost:" + server.getAddress().getPort();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private static final Request.Options OPTIONS = new Request.Options(1, TimeUnit.SECONDS, 1, TimeUnit.SECONDS, true);

    private FeignPrices sync() {
        FeignPrices feign = Feign.builder().retryer(Retryer.NEVER_RETRY).options(OPTIONS).target(FeignPrices.class, url);
        return Resilient.of(FeignPrices.class, feign, ResilienceRegistry.builder().build());
    }

    private FeignPrices.Async async() {
        FeignPrices.Async feign = AsyncFeign.<Object>builder().retryer(Retryer.NEVER_RETRY).options(OPTIONS)
                .target(FeignPrices.Async.class, url);
        return Resilient.of(FeignPrices.Async.class, feign, ResilienceRegistry.builder().build());
    }

    @Test
    void theFeignProxyIsWrappedInTheGeneratedClass() {
        assertThat(sync().getClass().getName()).isEqualTo(FeignPrices.class.getName() + "$Resilient");
    }

    @Test
    void theRawFeignClientReachesTheServer() {
        // Unwrapped, with no fallback to hide what the image lacks (a URL protocol, a proxy, reflection metadata).
        FeignPrices raw = Feign.builder().retryer(Retryer.NEVER_RETRY).options(OPTIONS).target(FeignPrices.class, url);

        assertThat(raw.price("abc")).isEqualTo("42");
    }

    @Test
    void serverErrorsAreRetried() {
        statuses.addAll(List.of(503, 503, 200));

        assertThat(sync().price("abc")).isEqualTo("42");
        assertThat(requests).hasValue(3);
    }

    @Test
    void clientErrorsAreNotRetried() {
        statuses.add(404);

        assertThatThrownBy(() -> sync().price("nope")).isInstanceOf(FeignException.NotFound.class);
        assertThat(requests).hasValue(1);
    }

    @Test
    void aSlowAnswerEndsOnTheReadTimeoutAndTheDefaultMethodFallbackAnswers() {
        statuses.add(SLOW);

        assertThat(sync().price("abc")).isEqualTo("unknown");
        assertThat(requests).hasValue(3);
    }

    @Test
    void anAsyncFeignClientIsRetried() {
        statuses.addAll(List.of(503, 503, 200));

        assertThat(async().price("abc").join()).isEqualTo("42");
        assertThat(requests).hasValue(3);
    }

    @Test
    void anAsyncFeignClientFallsBackOnAnUnreachableService() {
        server.stop(0);

        assertThat(async().price("abc").join()).isEqualTo("unknown");
    }
}
