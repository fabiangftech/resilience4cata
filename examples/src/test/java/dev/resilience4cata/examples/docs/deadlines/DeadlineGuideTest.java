package dev.resilience4cata.examples.docs.deadlines;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import dev.resilience4cata.CallTimeoutException;
import dev.resilience4cata.Deadline;
import dev.resilience4cata.DeadlineExceededException;
import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.Resilient;
import dev.resilience4cata.examples.docs.deadlines.OrderClients.InventoryClient;
import dev.resilience4cata.examples.docs.deadlines.OrderClients.PaymentsClient;
import dev.resilience4cata.testkit.ManualClock;
import dev.resilience4cata.testkit.ResilienceTesting;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** The claims of docs/{en,es,pt,zh}/guides/deadlines.md. */
class DeadlineGuideTest {

    private final ManualClock clock = new ManualClock();
    private final List<Duration> attempts = new CopyOnWriteArrayList<>();
    private final AtomicInteger calls = new AtomicInteger();

    @AfterEach
    void clearInterrupt() {
        Thread.interrupted();
    }

    /** Hangs until the timeout interrupts it, one millisecond of the manual clock at a time. */
    private String hang() {
        attempts.add(clock.elapsed());
        try {
            while (true) {
                clock.sleep(Duration.ofMillis(1));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted", e);
        }
    }

    @Test
    void aCallMadeInsideADeadline() {
        PricingClient pricing = Resilient.of(PricingClient.class, sku -> {
            calls.incrementAndGet();
            return "9.99";
        }, ResilienceRegistry.builder().build());

        // tag::deadline-run[]
        String price = Deadline.after(Duration.ofMillis(500)).call(() -> pricing.quotePrice("sku-1"));
        // end::deadline-run[]

        assertThat(price).isEqualTo("9.99");
        assertThat(Deadline.current()).isNull();
    }

    /** The timeline in the guide: attempts at 0 and 350 ms, the second cut to 150 ms, nothing at 500 ms. */
    @Test
    void theTimelineOfTheGuide() {
        PricingClient pricing = Resilient.of(PricingClient.class, sku -> hang(), ResilienceTesting.registry(clock).build());

        assertThatThrownBy(() -> Deadline.after(Duration.ofMillis(500), clock).call(() -> pricing.quotePrice("sku-1")))
                .isInstanceOfSatisfying(CallTimeoutException.class, timeout -> {
                    assertThat(timeout.cutByDeadline()).isTrue();
                    assertThat(timeout.timeout()).isEqualTo(Duration.ofMillis(150));
                });
        assertThat(attempts).containsExactly(Duration.ZERO, Duration.ofMillis(350));
        assertThat(clock.elapsed()).isEqualTo(Duration.ofMillis(500));

        attempts.clear();
        clock.advance(Duration.ofSeconds(1));
        assertThatThrownBy(() -> pricing.quotePrice("sku-1")).isInstanceOf(CallTimeoutException.class);
        assertThat(attempts).as("without a deadline").hasSize(3);
    }

    /** reserve takes 600 ms of the 1 s; charge gets 400 ms, and no time for a retry. */
    @Test
    void aNestedCallGetsWhatIsLeft() {
        ResilienceRegistry registry = ResilienceTesting.registry(clock).build();
        InventoryClient inventory = Resilient.of(InventoryClient.class, sku -> {
            try {
                clock.sleep(Duration.ofMillis(600));
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            return "reserved";
        }, registry);
        PaymentsClient payments = Resilient.of(PaymentsClient.class, card -> hang(), registry);

        assertThatThrownBy(() -> Deadline.after(Duration.ofSeconds(1), clock).call(() -> {
            inventory.reserve("sku-1");
            return payments.charge("card");
        })).isInstanceOfSatisfying(CallTimeoutException.class,
                timeout -> assertThat(timeout.timeout()).isEqualTo(Duration.ofMillis(400)));
        assertThat(attempts).containsExactly(Duration.ofMillis(600));
        assertThat(clock.elapsed()).isEqualTo(Duration.ofSeconds(1));
    }

    @Test
    void aDeadlineFromARequestHeader() throws Exception {
        PricingClient pricing = Resilient.of(PricingClient.class, sku -> {
            calls.incrementAndGet();
            return "9.99";
        }, ResilienceRegistry.builder().build());
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        // tag::deadline-header[]
        server.createContext("/price", exchange -> {
            String header = exchange.getRequestHeaders().getFirst("X-Request-Timeout"); // milliseconds
            Duration allowed = header != null ? Duration.ofMillis(Long.parseLong(header)) : Duration.ofSeconds(2);
            int status;
            String body;
            try {
                body = Deadline.after(allowed).call(() -> pricing.quotePrice("sku-1"));
                status = 200;
            } catch (CallTimeoutException | DeadlineExceededException outOfTime) {
                body = "out of time";
                status = 504;
            }
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        // end::deadline-header[]
        server.start();
        try (HttpClient http = HttpClient.newHttpClient()) {
            URI uri = URI.create("http://localhost:" + server.getAddress().getPort() + "/price");

            HttpResponse<String> inTime = http.send(HttpRequest.newBuilder(uri).header("X-Request-Timeout", "800").build(),
                    HttpResponse.BodyHandlers.ofString());
            HttpResponse<String> tooLate = http.send(HttpRequest.newBuilder(uri).header("X-Request-Timeout", "0").build(),
                    HttpResponse.BodyHandlers.ofString());

            assertThat(inTime.statusCode()).isEqualTo(200);
            assertThat(inTime.body()).isEqualTo("9.99");
            assertThat(tooLate.statusCode()).isEqualTo(504);
            assertThat(calls).as("the late request never reached the price service").hasValue(1);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void passTheTimeLeftToAClientOfYourOwn() {
        Duration seen = Deadline.after(Duration.ofSeconds(2)).call(() -> {
            // tag::deadline-remaining[]
            Deadline deadline = Deadline.current();
            Duration timeout = deadline != null ? deadline.remaining() : Duration.ofSeconds(2);
            // end::deadline-remaining[]
            return timeout;
        });

        assertThat(seen).isPositive().isLessThanOrEqualTo(Duration.ofSeconds(2));
    }
}
