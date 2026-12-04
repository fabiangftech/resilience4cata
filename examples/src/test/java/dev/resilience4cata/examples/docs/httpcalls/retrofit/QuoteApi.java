package dev.resilience4cata.examples.docs.httpcalls.retrofit;

// tag::http-calls-retrofit-interface[]
import dev.resilience4cata.annotation.CircuitBreaker;
import dev.resilience4cata.annotation.Fallback;
import dev.resilience4cata.annotation.Retry;
import dev.resilience4cata.annotation.Timeout;
import java.io.IOException;
import java.util.concurrent.CompletableFuture;
import retrofit2.http.GET;
import retrofit2.http.Path;

public interface QuoteApi {

    @GET("quotes/{sku}")
    @Retry(maxAttempts = 3, delay = "200ms", classifier = HttpStatus.class)
    @CircuitBreaker(name = "quotes", classifier = HttpStatus.class)
    @Timeout("2s")
    @Fallback(method = "unknown")
    CompletableFuture<String> quote(@Path("sku") String sku);

    /** No answer, even after the retries: OkHttp reports I/O errors and read timeouts as IOException. */
    default String unknown(String sku, IOException unreachable) {
        return "unknown";
    }
}
// end::http-calls-retrofit-interface[]
