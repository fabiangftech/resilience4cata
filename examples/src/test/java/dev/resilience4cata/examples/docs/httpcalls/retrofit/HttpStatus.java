package dev.resilience4cata.examples.docs.httpcalls.retrofit;

// tag::http-calls-retrofit-classifier[]
import dev.resilience4cata.Classifier;
import org.jspecify.annotations.Nullable;
import retrofit2.HttpException;

/** Retrofit fails with one HttpException for every status: a 5xx or 429 is worth a retry, a 4xx is not. */
public final class HttpStatus implements Classifier<Object> {

    @Override
    public Outcome classify(@Nullable Object result, @Nullable Throwable failure) {
        if (failure instanceof HttpException http) {
            return http.code() >= 500 || http.code() == 429 ? Outcome.FAILURE : Outcome.IGNORE;
        }
        return failure == null ? Outcome.SUCCESS : Outcome.FAILURE;   // an IOException, or a timeout
    }
}
// end::http-calls-retrofit-classifier[]
