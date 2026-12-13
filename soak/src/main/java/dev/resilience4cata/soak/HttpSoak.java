package dev.resilience4cata.soak;

import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.ResilienceSnapshot;
import java.lang.management.ManagementFactory;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import org.jspecify.annotations.Nullable;

/**
 * The soak load of a framework application, the same for each framework: HTTP requests to {@code GET
 * /soak/{operation}?n=<call>[&mark=<mark>]}, which answer 200 with the call's outcome ({@link #outcome}), and once a
 * second the application's own endpoints (health, metrics...). Two requests in three carry a mark, which the
 * application puts in its context (Micrometer's context propagation, Micronaut's propagated context, OpenTelemetry's
 * context) for the protected method to find; the {@link Backend} compares it with the request's.
 *
 * <p>The operations each application serves, on a bean whose calls end at the {@link Backend}:
 * <ul>
 *   <li>{@code stock}: a retry around a named breaker (80% of failures, so that the storms open it), synchronous;
 *   <li>{@code slow}: a 20 ms timeout inside a bulkhead of 4, synchronous;
 *   <li>{@code later}: a retry around a 30 ms timeout, asynchronous ({@code CompletableFuture}): the retries run on
 *       the library's threads, where the mark must arrive too ({@link Backend#async});
 *   <li>{@code quote}: a rate limiter of 100 calls a second;
 *   <li>{@code scoped}: a request-scoped bean (one instance per request) with an unnamed retry and a named breaker.
 * </ul>
 */
public final class HttpSoak {

    /** The operations, in the order the calls go through them. */
    public static final List<String> OPERATIONS = List.of("stock", "slow", "later", "quote", "scoped");

    /** The outcomes the policies and the backend produce on purpose. */
    private static final Set<String> EXPECTED = Set.of("value", "IOException", "CallTimeoutException",
            "CallNotPermittedException", "BulkheadFullException", "RateLimitExceededException");

    private static final int DRIVERS = 16;

    private HttpSoak() {
    }

    /**
     * What the application answers for one call: {@code value}, or the simple name of the exception it ended with.
     *
     * @param call the protected call; an asynchronous one waits for its result
     * @return the outcome
     */
    public static String outcome(Callable<?> call) {
        try {
            Object result = call.call();
            if (result instanceof java.util.concurrent.Future<?> future) {
                future.get();
            }
            return "value";
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return e.getClass().getSimpleName();
        } catch (Exception e) {
            Throwable failure = e;
            while ((failure instanceof ExecutionException || failure instanceof CompletionException)
                    && failure.getCause() != null) {
                failure = failure.getCause();
            }
            return failure.getClass().getSimpleName();
        }
    }

    /**
     * The mark of a call's request, if it carries one: none for one call in three.
     *
     * @param n the call's number
     * @return the mark, or null
     */
    public static @Nullable String mark(int n) {
        return n % 3 == 0 ? null : "m" + n;
    }

    /**
     * The policy instances of a registry, of every kind.
     *
     * @param registry the registry
     * @return how many there are
     */
    public static int instances(ResilienceRegistry registry) {
        ResilienceSnapshot snapshot = registry.snapshot();
        return snapshot.circuitBreakers().size() + snapshot.retries().size() + snapshot.rateLimiters().size()
                + snapshot.timeouts().size() + snapshot.bulkheads().size() + snapshot.hedges().size()
                + snapshot.adaptiveLimits().size();
    }

    /**
     * Runs the load against an application, then checks what each framework must hold, and finishes the run.
     *
     * @param soak the run, with the values the framework watches
     * @param root the application's root, ending with {@code /}
     * @param backend the application's backend
     * @param periodic the application's own endpoints read once a second, relative to the root; each answers 200 or
     *     503 (health with an open breaker)
     * @throws Exception if the run cannot finish
     */
    public static void run(Soak soak, URI root, Backend backend, List<String> periodic) throws Exception {
        soak.bounded("platform threads", () -> ManagementFactory.getThreadMXBean().getThreadCount(), 32);
        try (HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(10)).build()) {
            soak.run(DRIVERS, n -> call(soak, http, root, n), n -> {
                for (String path : periodic) {
                    int status = http.send(HttpRequest.newBuilder(root.resolve(path)).timeout(Duration.ofSeconds(30))
                            .build(), HttpResponse.BodyHandlers.discarding()).statusCode();
                    soak.outcome(path, "HTTP " + status);
                    if (status != 200 && status != 503) {
                        throw new AssertionError(path + " answered " + status);
                    }
                }
            });
        }
        soak.check("the backend holds no call", Soak.settles(() -> backend.inside() == 0),
                backend.inside() + " calls inside");
        for (String operation : OPERATIONS) {
            soak.check(operation + " answered and failed",
                    soak.count(operation, "value") > 0 && soak.failures(operation) > 0, "");
        }
        soak.check("breakers opened", soak.count("stock", "CallNotPermittedException") > 0
                && soak.count("scoped", "CallNotPermittedException") > 0, "no rejection by an open breaker");
        soak.check("timeouts fired", soak.count("slow", "CallTimeoutException") > 0
                && soak.count("later", "CallTimeoutException") > 0, "no timeout");
        soak.check("every call found its request's mark (" + backend.marksChecked() + " compared)",
                backend.marksChecked() > 0 && backend.wrongMarks() == 0,
                backend.wrongMarks() + " did not, the first: " + backend.firstWrongMarks());
        soak.finish();
    }

    private static void call(Soak soak, HttpClient http, URI root, int n) throws Exception {
        String operation = OPERATIONS.get(n / 10 % OPERATIONS.size()); // every operation sees every kind of call
        String mark = mark(n);
        URI uri = root.resolve("soak/" + operation + "?n=" + n + (mark == null ? "" : "&mark=" + mark));
        HttpResponse<String> response = http.send(HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(30)).build(),
                HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new AssertionError(uri + " answered " + response.statusCode() + ": " + response.body());
        }
        String outcome = response.body();
        soak.outcome(operation, outcome);
        if (!EXPECTED.contains(outcome)) {
            throw new AssertionError(uri + " ended with " + outcome);
        }
    }
}
