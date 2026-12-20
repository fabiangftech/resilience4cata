package dev.resilience4cata.loadtest.common;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ThreadLocalRandom;

/**
 * The downstream call of every service: one GET to the stub through the JDK's {@link HttpClient} (HTTP/1.1, the
 * client's default executor and connection pool), on the calling thread. An error status or a failed exchange throws
 * {@link DownstreamException}; an interrupt (a synchronous timeout) cancels the exchange and throws
 * {@link InterruptedException}, as {@link HttpClient#send} does.
 *
 * <p>With {@value #URL_VARIABLE} set to {@value #LOCAL}, there is no downstream: a call looks up one of
 * {@value #LOCAL_ENTRIES} prebuilt strings in a {@link HashMap}, at a random key, and returns it. It allocates nothing
 * and takes a few tens of nanoseconds, so that a request costs only the HTTP server, the framework and the policies
 * (the cheap protected call of docs/en/benchmarks.md#http-cheap-call).
 */
public final class DownstreamClient {

    /** The environment variable with the stub's URL. */
    public static final String URL_VARIABLE = "DOWNSTREAM_URL";
    /** The value of {@value #URL_VARIABLE} for an in-process call with no downstream. */
    public static final String LOCAL = "local";
    private static final String DEFAULT_URL = "http://localhost:9080/data";
    private static final int LOCAL_ENTRIES = 1024;

    private final HttpClient client;
    private final HttpRequest request;
    private final Map<String, String> local;
    private final String[] keys;

    /**
     * Creates a client.
     *
     * @param uri the stub's data URL
     * @param requestTimeout the client's own timeout for one exchange
     */
    public DownstreamClient(URI uri, Duration requestTimeout) {
        this.client = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(1))
                .build();
        this.request = HttpRequest.newBuilder(uri).timeout(requestTimeout).GET().build();
        this.local = null;
        this.keys = null;
    }

    private DownstreamClient() {
        this.client = null;
        this.request = null;
        Map<String, String> entries = new HashMap<>();
        String[] names = new String[LOCAL_ENTRIES];
        for (int i = 0; i < LOCAL_ENTRIES; i++) {
            names[i] = "key-" + i;
            entries.put(names[i], "value-" + i);
        }
        this.local = entries;
        this.keys = names;
    }

    /**
     * A client of the URL in {@value #URL_VARIABLE}, with the backstop timeout of
     * {@link Settings#CLIENT_TIMEOUT_MS}.
     *
     * @return the client
     */
    public static DownstreamClient fromEnvironment() {
        return fromEnvironment(Duration.ofMillis(Settings.CLIENT_TIMEOUT_MS));
    }

    /**
     * A client of the URL in {@value #URL_VARIABLE}.
     *
     * @param requestTimeout the client's own timeout for one exchange
     * @return the client
     */
    public static DownstreamClient fromEnvironment(Duration requestTimeout) {
        String url = System.getenv(URL_VARIABLE);
        if (LOCAL.equals(url)) {
            return new DownstreamClient();
        }
        return new DownstreamClient(URI.create(url == null || url.isBlank() ? DEFAULT_URL : url), requestTimeout);
    }

    /**
     * Calls the stub.
     *
     * @return the response body
     * @throws InterruptedException if the calling thread is interrupted; the exchange is cancelled
     * @throws DownstreamException if the stub answers with an error status or the exchange fails
     */
    public String call() throws InterruptedException {
        if (local != null) {
            return local.get(keys[ThreadLocalRandom.current().nextInt(LOCAL_ENTRIES)]);
        }
        HttpResponse<String> response;
        try {
            response = client.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new DownstreamException("exchange failed", e);
        }
        if (response.statusCode() >= 400) {
            throw new DownstreamException("downstream answered " + response.statusCode(), null);
        }
        return response.body();
    }

    /**
     * {@link #call()} for code that cannot throw checked exceptions (a {@code Supplier}): an interrupt restores the
     * flag and throws {@link CancellationException}.
     *
     * @return the response body
     * @throws DownstreamException if the stub answers with an error status or the exchange fails
     */
    public String callUnchecked() {
        try {
            return call();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            CancellationException cancelled = new CancellationException("interrupted");
            cancelled.initCause(e);
            throw cancelled;
        }
    }
}
