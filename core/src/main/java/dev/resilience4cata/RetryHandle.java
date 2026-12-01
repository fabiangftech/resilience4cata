package dev.resilience4cata;

/**
 * Inspects one retry, for operations and tests. Obtained from {@link ResilienceRegistry#retry(String)} once the
 * annotated interface has been wrapped.
 *
 * <p>Implemented by the library only, not meant to be implemented or mocked: methods may be added in minor versions.
 */
public interface RetryHandle {

    /**
     * The retry's id: its {@code name}, or the derived
     * {@code <type>#<method>(<parameter types>)}: the qualified name of the annotated interface or class (nested types joined by {@code .}), then the method name and its erased parameter types, fully qualified and separated by commas without spaces, for example {@code com.acme.PaymentClient#charge(java.lang.String,int)}.
     */
    String id();

    /** The configuration the retry was created from. */
    RetryConfig config();

    /** Reads the current state into a record: the configuration and, with a retry budget, its window. */
    RetrySnapshot snapshot();
}
