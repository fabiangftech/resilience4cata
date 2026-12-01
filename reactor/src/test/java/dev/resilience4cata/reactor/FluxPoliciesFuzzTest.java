package dev.resilience4cata.reactor;

import static org.assertj.core.api.Assertions.assertThat;

import dev.resilience4cata.Pipeline;
import dev.resilience4cata.ResilienceRegistry;
import dev.resilience4cata.RetryConfig.Backoff;
import dev.resilience4cata.RetryConfig.Jitter;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.stream.IntStream;
import java.util.stream.LongStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Hooks;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * Fuzz test of {@code Flux} pipelines whose policies wait: each seed builds a random {@link Pipeline} (retry,
 * circuit breaker, a rate limiter and a bulkhead that may wait with {@code maxWait}, adaptive limit, timeout,
 * fallback) and sends hundreds of overlapping callers through {@link FluxPipelineOperator} on real timers. The
 * callers ask for small demand, give up after a few elements or milliseconds (often while they still wait for a
 * slot or a permit), and the attempts emit, stall, fail before or after their first element, or never end. The
 * seed fixes the pipeline and every caller's and attempt's behaviour; the thread interleaving is left to chance,
 * so a seed explores a different one on each run.
 *
 * <p>What must hold every time, as in the examples' {@code FluxConcurrencyTest}: each caller sees the elements of
 * one attempt (or the fallback), in order, with no gap and no repeat, never more than it requested, and at most
 * one end; every attempt's subscription ends and is cancelled at most once; the bulkhead never lets more attempts
 * in than its limit; the rate limiter never lets attempts start faster than its rate; no error is dropped; and
 * once everything has settled, no slot, waiter or adaptive-limit permit is left.
 *
 * <p>The build runs seeds {@code 0 .. 39}. {@code -Ptest.seed=<n>} replays one, {@code -Ptest.seedStart=<n>} and
 * {@code -Ptest.seedFactor=<n>} run others (the nightly {@code fuzz} workflow), as for core's model tests. A replayed
 * seed gets the same pipeline and behaviours but a new interleaving, so a failure may take a few replays to show again;
 * its message names the callers that went wrong and what each one saw.
 */
class FluxPoliciesFuzzTest {

    private static final int SEEDS = 40;
    private static final int CALLERS = 300;
    private static final int CONCURRENCY = 64;
    private static final Duration SETTLE = Duration.ofSeconds(20);
    private static final String ID = "fuzz";

    static LongStream seeds() {
        String only = System.getProperty("test.seed");
        if (only != null && !only.isBlank()) {
            return LongStream.of(Long.parseLong(only.trim()));
        }
        long start = Long.getLong("test.seedStart", 0);
        return LongStream.range(start, start + (long) SEEDS * Integer.getInteger("test.seedFactor", 1));
    }

    /** A random pipeline, fixed by the seed. A {@code 0} turns a policy off; a {@code 0} wait means "never waits". */
    record Shape(int retryAttempts, int retryDelayMillis, boolean breaker, boolean slowCalls, int permits,
            int permitWaitMillis, boolean adaptiveLimit, int timeoutMillis, int bulkhead, int bulkheadWaitMillis,
            boolean fallback) {

        static Shape random(SplittableRandom random) {
            boolean limiter = random.nextInt(3) != 0;
            boolean bulkheaded = random.nextInt(3) != 0;
            return new Shape(
                    random.nextInt(3) == 0 ? 0 : 2 + random.nextInt(2), 1 + random.nextInt(3),
                    random.nextBoolean(), random.nextBoolean(),
                    limiter ? 5 + random.nextInt(40) : 0,
                    limiter && random.nextInt(3) != 0 ? 1 + random.nextInt(20) : 0,
                    random.nextInt(4) == 0,
                    random.nextBoolean() ? 5 + random.nextInt(20) : 0,
                    bulkheaded ? 1 + random.nextInt(8) : 0,
                    bulkheaded && random.nextInt(3) != 0 ? 1 + random.nextInt(50) : 0,
                    random.nextInt(3) == 0);
        }

        boolean timeout() {
            return timeoutMillis > 0;
        }

        /** Both waiting policies, waiting, with a retry around them: the combination this test is for. */
        boolean everythingWaits() {
            return retryAttempts > 0 && permitWaitMillis > 0 && bulkheadWaitMillis > 0;
        }

        Pipeline<String> build(ResilienceRegistry registry) {
            Pipeline.Builder<String> builder = Pipeline.builder(registry, ID, String.class);
            if (retryAttempts > 0) {
                builder.retry(r -> r.maxAttempts(retryAttempts).delay(Duration.ofMillis(retryDelayMillis))
                        .backoff(Backoff.FIXED).jitter(Jitter.NONE));
            }
            if (breaker) {
                builder.circuitBreaker(b -> {
                    b.windowSize(20).minimumCalls(10).failureRateThreshold(50).waitInOpen(Duration.ofMillis(5));
                    if (slowCalls) {
                        b.slowCallDuration(Duration.ofMillis(3)).slowCallRateThreshold(80);
                    }
                });
            }
            if (permits > 0) {
                builder.rateLimiter(l -> l.permits(permits).period(Duration.ofMillis(10))
                        .maxWait(Duration.ofMillis(permitWaitMillis)));
            }
            if (adaptiveLimit) {
                builder.adaptiveLimit(l -> l.initialLimit(8).minLimit(1).maxLimit(32).window(Duration.ofMillis(10))
                        .minWindowSamples(1));
            }
            if (timeout()) {
                builder.timeout(t -> t.timeout(Duration.ofMillis(timeoutMillis)));
            }
            if (bulkhead > 0) {
                builder.bulkhead(b -> b.maxConcurrent(bulkhead).maxWait(Duration.ofMillis(bulkheadWaitMillis)));
            }
            if (fallback) {
                builder.fallback(failure -> FALLBACK);
            }
            return builder.build();
        }
    }

    private static final String FALLBACK = "fallback";

    /** The default seeds keep covering the case this test exists for. */
    @Test
    void theDefaultSeedsOftenMakeEveryPolicyWait() {
        long waiting = LongStream.range(0, SEEDS)
                .filter(seed -> Shape.random(new SplittableRandom(seed)).everythingWaits()).count();
        assertThat(waiting).as("seeds with a retry around a waiting rate limiter and a waiting bulkhead")
                .isGreaterThanOrEqualTo(5);
    }

    private final AtomicInteger inside = new AtomicInteger();
    private final AtomicInteger maxInside = new AtomicInteger();
    private final AtomicInteger open = new AtomicInteger();
    private final AtomicInteger subscriptions = new AtomicInteger();
    private final Map<Integer, AtomicInteger> cancelsPerSubscription = new ConcurrentHashMap<>();
    private final Map<Integer, AtomicInteger> attemptsPerCaller = new ConcurrentHashMap<>();
    private final List<Drop> dropped = new CopyOnWriteArrayList<>();
    private final List<String> problems = new CopyOnWriteArrayList<>();
    /** What each caller last saw, and how it finished: for the message when callers do not end. */
    private final Map<Integer, String> callerStates = new ConcurrentHashMap<>();
    private final Map<Integer, String> finished = new ConcurrentHashMap<>();

    /** A dropped error and the class that dropped it (the first frame outside Reactor's hooks and this test). */
    private record Drop(Throwable error, String droppedBy) {
    }

    @BeforeEach
    void hooks() {
        Hooks.onErrorDropped(error -> dropped.add(new Drop(error, StackWalker.getInstance().walk(frames -> frames
                .map(StackWalker.StackFrame::getClassName)
                .filter(name -> !name.startsWith("reactor.core.publisher.Operators")
                        && !name.startsWith("reactor.core.publisher.Hooks")
                        && !name.startsWith(FluxPoliciesFuzzTest.class.getName()))
                .findFirst()
                .orElse("?")))));
    }

    @AfterEach
    void resetHooks() {
        Hooks.resetOnErrorDropped();
    }

    @ParameterizedTest(name = "seed {0}")
    @MethodSource("seeds")
    void wherePoliciesWaitEveryStreamStillKeepsTheRules(long seed) {
        Shape shape = Shape.random(new SplittableRandom(seed));
        String context = "seed " + seed + " (replay with -Ptest.seed=" + seed + "), " + shape;
        ResilienceRegistry registry = ResilienceRegistry.builder().build();
        FluxPipelineOperator<String> operator = FluxPipelineOperator.of(shape.build(registry));

        AtomicIntegerArray ends = new AtomicIntegerArray(CALLERS);
        AtomicIntegerArray cancelled = new AtomicIntegerArray(CALLERS);
        long started = System.nanoTime();
        try {
            Flux.range(0, CALLERS)
                    .flatMap(i -> caller(seed, shape, operator, i, ends, cancelled), CONCURRENCY)
                    .then()
                    .block(SETTLE);
        } catch (IllegalStateException timedOut) {
            throw new AssertionError("callers still running after " + SETTLE + ", " + context
                    + stuckCallers(ends, cancelled) + "\n  " + registry.snapshot(), timedOut);
        }

        // A caller whose time ran out before its stream was subscribed completes at once, and its stream's cancel
        // reaches the stream only once the subscribing thread gets there: wait for it.
        awaitUntil(() -> IntStream.range(0, CALLERS).allMatch(i -> ends.get(i) + cancelled.get(i) > 0),
                () -> "every caller ended or cancelled its stream, " + context + stuckCallers(ends, cancelled));
        for (int i = 0; i < CALLERS; i++) {
            assertThat(ends.get(i)).as("ends of caller %d, %s", i, context).isLessThanOrEqualTo(1);
        }
        assertThat(problems).as("what callers saw, " + context).isEmpty();
        awaitUntil(() -> open.get() == 0, "every attempt ended, " + context);
        long elapsed = System.nanoTime() - started;
        assertThat(cancelsPerSubscription.values()).as("no attempt cancelled twice, " + context)
                .allSatisfy(c -> assertThat(c).hasValueLessThanOrEqualTo(1));
        if (shape.bulkhead() > 0) {
            assertThat(maxInside).as("attempts inside the bulkhead at once, " + context)
                    .hasValueLessThanOrEqualTo(shape.bulkhead());
            awaitUntil(() -> registry.bulkhead(ID).concurrentCalls() == 0, "bulkhead slots freed, " + context);
            assertThat(registry.bulkhead(ID).waitingCalls()).as("bulkhead waiters, " + context).isZero();
        }
        if (shape.permits() > 0) {
            // A full burst at once, then one permit per period / permits; one period of slack for the clock reads.
            long allowed = shape.permits() + (elapsed / Duration.ofMillis(10).toNanos() + 1) * shape.permits();
            assertThat((long) subscriptions.get()).as("attempts started under the rate limiter, " + context)
                    .isLessThanOrEqualTo(allowed);
        }
        if (shape.adaptiveLimit()) {
            awaitUntil(() -> registry.adaptiveLimit(ID).concurrentCalls() == 0, "adaptive limit freed, " + context);
        }
        assertThat(dropped).as("errors dropped, other than a delegate operator's rejection when a cancel races its"
                        + " timer, " + context)
                .filteredOn(drop -> !(drop.error() instanceof RejectedExecutionException
                        && drop.droppedBy().startsWith("reactor.core.publisher.")))
                .isEmpty();
    }

    /** The callers that did not complete, with what each one last saw. */
    private String stuckCallers(AtomicIntegerArray ends, AtomicIntegerArray cancelled) {
        StringBuilder stuck = new StringBuilder();
        for (int i = 0; i < CALLERS; i++) {
            if (!"onComplete".equals(finished.get(i)) || ends.get(i) + cancelled.get(i) == 0) {
                stuck.append("\n  caller ").append(i).append(": ").append(callerStates.getOrDefault(i, "not subscribed"))
                        .append(", attempts ").append(attemptsPerCaller.getOrDefault(i, new AtomicInteger()))
                        .append(", ended ").append(ends.get(i)).append(", cancelled ").append(cancelled.get(i));
            }
        }
        return stuck.append("\n  attempts still open: ").append(open.get()).toString();
    }

    /**
     * One caller: checks every element against what it requested and against the elements before it. What it does
     * (its demand, and when it gives up) depends on the seed and the caller only.
     */
    private Mono<Void> caller(long seed, Shape shape, FluxPipelineOperator<String> operator, int i,
            AtomicIntegerArray ends, AtomicIntegerArray cancelled) {
        SplittableRandom random = new SplittableRandom(seed * 1_000_003L + i);
        AtomicLong requested = new AtomicLong();
        AtomicLong received = new AtomicLong();
        String[] source = new String[1];
        Flux<String> stream = operator.defer(() -> attempt(seed, shape, i))
                .doOnSubscribe(s -> callerStates.put(i, "subscribed"))
                .doOnRequest(n -> callerStates.put(i, "requested " + requested.getAndAccumulate(n,
                        (a, b) -> a + b < 0 ? Long.MAX_VALUE : a + b) + " + " + n + ", received " + received.get()))
                .doOnNext(element -> {
                    check(i, element, source, received.incrementAndGet(), requested.get());
                    callerStates.put(i, "received " + element + " (" + received.get() + " of " + requested.get() + ")");
                })
                .doOnComplete(() -> ends.incrementAndGet(i))
                .doOnError(e -> ends.incrementAndGet(i))
                .doOnCancel(() -> cancelled.incrementAndGet(i))
                .onErrorResume(e -> Flux.empty());
        switch (random.nextInt(4)) {
            case 0 -> stream = stream.limitRate(1);
            case 1 -> stream = stream.limitRate(2);
            default -> { }
        }
        int giveUp = random.nextInt(5);
        if (giveUp == 0) {
            stream = stream.take(Duration.ofMillis(random.nextInt(1, 30)), Schedulers.parallel());
        } else if (giveUp == 1) {
            stream = stream.take(random.nextInt(1, 4));
        }
        if (!shape.timeout()) {
            // With no timeout to end a stalled attempt, every caller gives up after a while.
            stream = stream.take(Duration.ofMillis(random.nextInt(20, 60)), Schedulers.parallel());
        }
        return stream.subscribeOn(Schedulers.parallel()).then()
                .doFinally(signal -> finished.put(i, signal.toString()));
    }

    /** One attempt of caller {@code i}: elements named {@code i:attempt:index}, so the caller can check their origin. */
    private Flux<String> attempt(long seed, Shape shape, int i) {
        int attempt = attemptsPerCaller.computeIfAbsent(i, k -> new AtomicInteger()).getAndIncrement();
        SplittableRandom random = new SplittableRandom((seed * 1_000_003L + i) * 31 + attempt);
        String tag = i + ":" + attempt + ":";
        int count = 1 + random.nextInt(8);
        Flux<String> numbered = Flux.range(0, count).map(k -> tag + k);
        Flux<String> outcome = switch (random.nextInt(9)) {
            case 0 -> numbered.delayElements(Duration.ofMillis(1), Schedulers.parallel());
            case 1 -> Flux.error(new IOException("at once"));
            case 2 -> Flux.<String>error(new IOException("later"))
                    .delaySubscription(Duration.ofMillis(1 + random.nextInt(5)), Schedulers.parallel());
            case 3 -> numbered.take(2).delayElements(Duration.ofMillis(1), Schedulers.parallel())
                    .concatWith(Flux.error(new IllegalStateException("broken")));
            case 4 -> Flux.just(tag + 0).concatWith(Flux.never());   // stalls after one element
            case 5 -> Flux.just(tag + 0)
                    .delaySubscription(Duration.ofMillis(1 + random.nextInt(30)), Schedulers.parallel());
            case 6 -> Flux.empty();
            case 7 -> Flux.never();
            default -> numbered;
        };
        return Flux.defer(() -> {
            int id = subscriptions.incrementAndGet();
            AtomicInteger cancels = cancelsPerSubscription.computeIfAbsent(id, k -> new AtomicInteger());
            maxInside.accumulateAndGet(inside.incrementAndGet(), Math::max);
            open.incrementAndGet();
            // Inside from the subscription to the signal that ends it, counted before that signal goes on (and so
            // before the bulkhead frees the slot); a signal racing the first one waits until it is counted.
            AtomicInteger ended = new AtomicInteger(); // 0 inside, 1 ending, 2 counted
            Runnable end = () -> {
                if (ended.compareAndSet(0, 1)) {
                    inside.decrementAndGet();
                    ended.set(2);
                } else {
                    while (ended.get() != 2) {
                        Thread.onSpinWait();
                    }
                }
            };
            return outcome
                    .doOnComplete(end)
                    .doOnError(e -> end.run())
                    .doOnCancel(() -> {
                        cancels.incrementAndGet();
                        end.run();
                    })
                    .doFinally(signal -> open.decrementAndGet());
        });
    }

    private void check(int i, String element, String[] source, long received, long requested) {
        if (received > requested) {
            problems.add("caller " + i + " got element " + received + " having requested " + requested);
        }
        if (element.equals(FALLBACK)) {
            if (received != 1) {
                problems.add("caller " + i + " got the fallback as element " + received);
            }
            source[0] = FALLBACK;
            return;
        }
        String[] parts = element.split(":");
        if (Integer.parseInt(parts[0]) != i) {
            problems.add("caller " + i + " got " + element);
            return;
        }
        if (source[0] == null) {
            source[0] = parts[1];
        } else if (!source[0].equals(parts[1])) {
            problems.add("caller " + i + " got elements of attempts " + source[0] + " and " + parts[1]);
        }
        if (Long.parseLong(parts[2]) != received - 1) {
            problems.add("caller " + i + " got " + element + " as element " + received);
        }
    }

    private static void awaitUntil(BooleanSupplier condition, String what) {
        awaitUntil(condition, () -> what);
    }

    private static void awaitUntil(BooleanSupplier condition, Supplier<String> what) {
        long deadline = System.nanoTime() + SETTLE.toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() - deadline > 0) {
                throw new AssertionError("not settled in " + SETTLE + ": " + what.get());
            }
            Thread.onSpinWait();
        }
    }
}
