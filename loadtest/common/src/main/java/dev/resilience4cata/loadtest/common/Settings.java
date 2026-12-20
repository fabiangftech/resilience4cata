package dev.resilience4cata.loadtest.common;

/**
 * The settings of the four policies, the same for every library, as compile-time constants so that annotations can
 * use them. Each library spells them its own way: resilience4cata counts attempts, SmallRye Fault Tolerance and
 * Micronaut count retries. The properties files of the Resilience4j integrations repeat them, and a test in each of
 * those projects compares the two.
 *
 * <p>The order is the same everywhere: retry, circuit breaker, timeout, bulkhead, then the call.
 */
public final class Settings {

    /** Attempts in all, the first included. */
    public static final int MAX_ATTEMPTS = 3;
    /** Retries after the first attempt, for the libraries that count them (SmallRye, Micronaut). */
    public static final int MAX_RETRIES = MAX_ATTEMPTS - 1;
    /** {@link #MAX_RETRIES} as a string, for Micronaut's annotations. */
    public static final String MAX_RETRIES_TEXT = "2";
    /** Fixed delay between attempts, without jitter. */
    public static final long RETRY_DELAY_MS = 5;
    /** {@link #RETRY_DELAY_MS} as a duration string. */
    public static final String RETRY_DELAY = "5ms";

    /** Size of the circuit breaker's count window. */
    public static final int WINDOW_SIZE = 50;
    /** Calls recorded before the failure rate is evaluated; equal to the window, as SmallRye has no separate value. */
    public static final int MINIMUM_CALLS = WINDOW_SIZE;
    /** Failure rate, in percent, that opens the breaker. */
    public static final int FAILURE_RATE = 50;
    /** {@link #FAILURE_RATE} as a ratio, for SmallRye. */
    public static final double FAILURE_RATIO = FAILURE_RATE / 100.0;
    /** How long the breaker stays open before letting probes through. */
    public static final long WAIT_IN_OPEN_MS = 5_000;
    /** {@link #WAIT_IN_OPEN_MS} as a duration string. */
    public static final String WAIT_IN_OPEN = "5s";
    /** Probe calls in the half-open state. */
    public static final int HALF_OPEN_CALLS = 5;

    /** Timeout of one attempt. */
    public static final long TIMEOUT_MS = 100;
    /** {@link #TIMEOUT_MS} as a duration string. */
    public static final String TIMEOUT = "100ms";

    /** Concurrent calls the bulkhead lets through; it never waits for a slot. */
    public static final int MAX_CONCURRENT = 100;

    /**
     * The HTTP client's own request timeout, a backstop far above {@link #TIMEOUT_MS} that every variant has (the
     * baselines included), so that no request hangs.
     */
    public static final long CLIENT_TIMEOUT_MS = 2_000;

    private Settings() {
    }
}
