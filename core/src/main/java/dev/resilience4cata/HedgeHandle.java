package dev.resilience4cata;

/**
 * Inspects one hedge, for operations and tests. Obtained from {@link ResilienceRegistry#hedge(String)} once the
 * annotated interface has been wrapped.
 *
 * <p>Implemented by the library only, not meant to be implemented or mocked: methods may be added in minor versions.
 */
public interface HedgeHandle {

    /**
     * The hedge's id: its {@code name}, or the derived
     * {@code <type>#<method>(<parameter types>)}: the qualified name of the annotated interface or class (nested types joined by {@code .}), then the method name and its erased parameter types, fully qualified and separated by commas without spaces, for example {@code com.acme.PaymentClient#charge(java.lang.String,int)}.
     */
    String id();

    /** The configuration the hedge was created from. */
    HedgeConfig config();

    /** Reads the current state into a record: the configuration and, with a hedge budget, its window. */
    HedgeSnapshot snapshot();
}
