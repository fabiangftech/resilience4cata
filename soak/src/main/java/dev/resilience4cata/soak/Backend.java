package dev.resilience4cata.soak;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;
import org.jspecify.annotations.Nullable;

/**
 * The dependency the protected methods call, by call number: it answers at once (six calls in ten), fails with an
 * {@link IOException} (two), answers after 50 ms, longer than the timeouts (one), or after 5 ms (one); and for one
 * second in four it fails every call, a storm that opens the breakers. Each framework's application makes it a bean.
 *
 * <p>Every call also says which mark the request carried and which one the protected method found in the framework's
 * context, so that a context that did not reach a retry's next attempt, or that stayed on a thread after a call, is
 * counted.
 */
public class Backend {

    private static final ExecutorService ASYNC = Executors.newVirtualThreadPerTaskExecutor();

    private final AtomicInteger inside = new AtomicInteger();
    private final LongAdder marksChecked = new LongAdder();
    private final LongAdder wrongMarks = new LongAdder();
    private final List<String> firstWrongMarks = new CopyOnWriteArrayList<>();

    /** A backend; each application makes it a bean. */
    public Backend() {
    }

    /**
     * One call.
     *
     * @param n the call's number, which decides what it does
     * @param expected the request's mark, null when it carried none
     * @param seen the mark the protected method found in the framework's context
     * @return {@code ok}
     * @throws IOException a failure on purpose
     */
    public String work(int n, @Nullable String expected, @Nullable String seen) throws IOException {
        marksChecked.increment();
        if (!Objects.equals(expected, seen)) {
            wrongMarks.increment();
            if (firstWrongMarks.size() < 10) {
                firstWrongMarks.add("call " + n + " expected " + expected + ", saw " + seen + " on "
                        + Thread.currentThread());
            }
        }
        inside.incrementAndGet();
        try {
            if (System.currentTimeMillis() / 1000 % 4 == 0) {
                throw new IOException("storm");
            }
            switch (n % 10) {
                case 6, 7 -> throw new IOException("down");
                case 8 -> sleep(50);
                case 9 -> sleep(5);
                default -> {
                }
            }
            return "ok";
        } finally {
            inside.decrementAndGet();
        }
    }

    /**
     * Runs a call on a new virtual thread, for the asynchronous operation: the future fails with the call's own
     * exception.
     *
     * @param call the call
     * @return its result, later
     */
    public static CompletableFuture<String> async(Callable<String> call) {
        CompletableFuture<String> result = new CompletableFuture<>();
        ASYNC.execute(() -> {
            try {
                result.complete(call.call());
            } catch (Exception e) {
                result.completeExceptionally(e);
            }
        });
        return result;
    }

    private static void sleep(long millis) throws InterruptedIOException {
        try {
            TimeUnit.MILLISECONDS.sleep(millis);
        } catch (InterruptedException e) { // a timeout interrupted the call
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("interrupted");
        }
    }

    /**
     * The calls running now.
     *
     * @return the count
     */
    public int inside() {
        return inside.get();
    }

    /**
     * The calls whose mark was compared.
     *
     * @return the count
     */
    public long marksChecked() {
        return marksChecked.sum();
    }

    /**
     * The calls that found another mark than their request's.
     *
     * @return the count
     */
    public long wrongMarks() {
        return wrongMarks.sum();
    }

    /**
     * The first calls that found another mark, described.
     *
     * @return up to ten descriptions
     */
    public List<String> firstWrongMarks() {
        return List.copyOf(firstWrongMarks);
    }
}
