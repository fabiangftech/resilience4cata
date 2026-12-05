package dev.resilience4cata.examples.docs.httpcalls.retrofit;

import dev.resilience4cata.annotation.Retry;
import retrofit2.Call;
import retrofit2.http.GET;
import retrofit2.http.Path;

/** What not to do: the method returns a Call that has not run yet, so the retry protects only building it. */
public interface CallQuoteApi {

    @GET("quotes/{sku}")
    @Retry(maxAttempts = 3, delay = "10ms")
    Call<String> quote(@Path("sku") String sku);
}
