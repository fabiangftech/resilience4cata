package dev.resilience4cata.examples.docs.httpcalls.retrofit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import dev.resilience4cata.CallNotPermittedException;
import dev.resilience4cata.CircuitBreakerState;
import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.Resilient;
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
import okhttp3.OkHttpClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import retrofit2.HttpException;
import retrofit2.Response;
import retrofit2.Retrofit;
import retrofit2.converter.scalars.ScalarsConverterFactory;

/**
 * A Retrofit client wrapped with {@code Resilient.of}, against a real HTTP server: the docs/en/guides/http-calls.md
 * scenarios, and why a method that returns Retrofit's {@code Call} is not protected.
 */
class RetrofitClientTest {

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
        server.createContext("/quotes/", exchange -> {
            requests.incrementAndGet();
            Integer next = statuses.poll();
            int status = next != null ? next : last;
            last = status;
            if (status == SLOW) {
                try {
                    Thread.sleep(30_000); // far beyond OkHttp's 1 s read timeout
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
        url = "http://localhost:" + server.getAddress().getPort() + "/";
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private static Retrofit retrofit(String url) {
        return new Retrofit.Builder()
                .baseUrl(url)
                .client(new OkHttpClient.Builder().readTimeout(1, TimeUnit.SECONDS).build())
                .addConverterFactory(ScalarsConverterFactory.create())
                .build();
    }

    // tag::http-calls-retrofit-wiring[]
    static QuoteApi connect(String url, ResilienceRegistry registry) {
        Retrofit retrofit = new Retrofit.Builder()
                .baseUrl(url)
                .client(new OkHttpClient.Builder().readTimeout(1, TimeUnit.SECONDS).build()) // below @Timeout
                .addConverterFactory(ScalarsConverterFactory.create())
                .build();
        return Resilient.of(QuoteApi.class, retrofit.create(QuoteApi.class), registry);
    }
    // end::http-calls-retrofit-wiring[]

    @Test
    void theRetrofitProxyIsWrappedInTheGeneratedClass() {
        QuoteApi quotes = connect(url, ResilienceRegistry.builder().build());

        assertThat(quotes.getClass().getName()).isEqualTo(QuoteApi.class.getName() + "$Resilient");
        assertThat(quotes.quote("abc").join()).isEqualTo("42");
        assertThat(requests).hasValue(1);
    }

    @Test
    void serverErrorsAreRetried() {
        statuses.addAll(List.of(503, 429, 200));
        QuoteApi quotes = connect(url, ResilienceRegistry.builder().build());

        assertThat(quotes.quote("abc").join()).isEqualTo("42");
        assertThat(requests).hasValue(3);
    }

    @Test
    void clientErrorsAreNeitherRetriedNorCountedByTheBreaker() {
        statuses.add(404);
        ResilienceRegistry registry = ResilienceRegistry.builder().build();
        QuoteApi quotes = connect(url, registry);

        assertThatThrownBy(() -> quotes.quote("nope").join()).hasCauseInstanceOf(HttpException.class);
        assertThat(requests).hasValue(1);
        assertThat(registry.circuitBreaker("quotes").snapshot().bufferedCalls()).isZero();
    }

    @Test
    void anUnreachableServiceIsRetriedThenTheDefaultMethodFallbackAnswers() {
        server.stop(0); // nothing listens on that port any more: connection refused

        assertThat(connect(url, ResilienceRegistry.builder().build()).quote("abc").join()).isEqualTo("unknown");
    }

    @Test
    void aSlowAnswerEndsOnOkHttpsReadTimeoutAndIsRetried() {
        statuses.add(SLOW);
        QuoteApi quotes = connect(url, ResilienceRegistry.builder().build());

        assertThat(quotes.quote("abc").join()).isEqualTo("unknown");
        assertThat(requests).as("three attempts, each ended by the 1 s read timeout").hasValue(3);
    }

    @Test
    void anOpenBreakerStopsTheRetriesBeforeTheServiceIsCalledAgain() {
        statuses.add(500);
        ResilienceRegistry registry = ResilienceRegistry.builder()
                .circuitBreakerInstance("quotes", b -> b.windowSize(2).minimumCalls(2))
                .build();
        QuoteApi quotes = connect(url, registry);

        assertThatThrownBy(() -> quotes.quote("abc").join()).hasCauseInstanceOf(CallNotPermittedException.class);
        assertThat(requests).as("the third attempt was rejected without a request").hasValue(2);
        assertThat(registry.circuitBreaker("quotes").state()).isEqualTo(CircuitBreakerState.OPEN);
    }

    @Test
    void aMethodThatReturnsACallIsNotProtected() throws IOException {
        statuses.add(503);
        CallQuoteApi quotes = Resilient.of(CallQuoteApi.class, retrofit(url).create(CallQuoteApi.class),
                ResilienceRegistry.builder().build());

        Response<String> response = quotes.quote("abc").execute(); // the request runs here, outside the policies

        assertThat(response.code()).isEqualTo(503);
        assertThat(requests).as("no retry").hasValue(1);
    }
}
