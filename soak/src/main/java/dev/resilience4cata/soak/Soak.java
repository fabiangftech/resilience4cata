package dev.resilience4cata.soak;

import com.sun.management.HotSpotDiagnosticMXBean;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.BooleanSupplier;
import java.util.function.IntSupplier;
import java.util.function.ToLongFunction;
import java.util.stream.Collectors;

/**
 * A long run of a load, looking for what grows: the heap after a full GC, the library's threads, and the values the
 * test names (meters, registry instances...), sampled about 60 times. The report, with every check, the outcomes and
 * the samples, goes to {@code report.md} in the report directory, with a heap dump next to it when the heap grew.
 *
 * <p>The heap check compares the lowest heap after a full GC in the last quarter of the run with the lowest one
 * between 20% and 45% of it (before that, the JIT, the class loading and the framework's caches settle), within the
 * heap budget. A {@linkplain #constant constant} value must keep, from 20% of the run on, the value it had then; a
 * {@linkplain #bounded bounded} one must stay, in the last quarter, within a slack of its highest value between 20% and
 * 45%.
 *
 * <p>Settings, as system properties: {@code test.soak.duration} (such as {@code 90s}, {@code 30m} or {@code 2h},
 * default 2 minutes), {@code test.soak.heapBudgetMb} (default 32) and {@code test.soak.reportDir} (default
 * {@code build/soak}).
 */
public final class Soak {

    private static final long MB = 1024 * 1024;
    private static final Duration SETTLE = Duration.ofSeconds(60);

    /** One call of the load. */
    @FunctionalInterface
    public interface Call {

        /**
         * Makes call number {@code n}.
         *
         * @param n the call's number, from 0, unique across the drivers
         * @throws Exception an unexpected failure, which fails the run
         */
        void call(int n) throws Exception;
    }

    private record Watched(String what, IntSupplier value, int slack, boolean constant) {
    }

    private record Sample(Duration elapsed, long calls, long heapAfterGc, Set<String> libraryThreads,
            Map<String, Integer> values) {
    }

    private final String name;
    private final Duration duration;
    private final long heapBudget;
    private final Path reportDir;
    private final List<Watched> watched = new ArrayList<>();
    private final List<Sample> samples = new ArrayList<>();
    private final List<String> checks = new ArrayList<>();
    private final Map<String, LongAdder> outcomes = new ConcurrentHashMap<>();
    private final List<Throwable> unexpected = new CopyOnWriteArrayList<>();
    private final LongAdder calls = new LongAdder();
    private final AtomicInteger callNumbers = new AtomicInteger();
    private long start;

    private Soak(String name, Duration duration, long heapBudget, Path reportDir) {
        this.name = name;
        this.duration = duration;
        this.heapBudget = heapBudget;
        this.reportDir = reportDir;
    }

    /**
     * A soak run with the settings of the system properties.
     *
     * @param name what runs, the report's title
     * @return the run, not started
     */
    public static Soak fromSystemProperties(String name) {
        return new Soak(name, parse(System.getProperty("test.soak.duration", "2m")),
                Long.getLong("test.soak.heapBudgetMb", 32) * MB,
                Path.of(System.getProperty("test.soak.reportDir", "build/soak")));
    }

    /**
     * How long the load runs.
     *
     * @return the duration
     */
    public Duration duration() {
        return duration;
    }

    /**
     * Samples a value that must not change once the load is warm (from 20% of the run on).
     *
     * @param what the value's name in the report
     * @param value reads it
     * @return this run
     */
    public Soak constant(String what, IntSupplier value) {
        watched.add(new Watched(what, value, 0, true));
        return this;
    }

    /**
     * Samples a value that may move but must not grow: in the last quarter it stays within {@code slack} of its
     * highest value between 20% and 45% of the run.
     *
     * @param what the value's name in the report
     * @param value reads it
     * @param slack how much higher it may go
     * @return this run
     */
    public Soak bounded(String what, IntSupplier value, int slack) {
        watched.add(new Watched(what, value, slack, false));
        return this;
    }

    /**
     * Runs the load for the run's duration: {@code drivers} threads that each make one call after the other, and
     * {@code periodic} once a second on a thread of its own; samples all along. Returns once the drivers stopped.
     *
     * @param drivers how many threads call at once
     * @param call one call of the load
     * @param periodic what runs once a second, such as reading the health endpoint
     * @throws InterruptedException if interrupted
     */
    public void run(int drivers, Call call, Call periodic) throws InterruptedException {
        start = System.nanoTime();
        long deadline = start + duration.toNanos();
        long every = Math.clamp(duration.toNanos() / 60, Duration.ofSeconds(1).toNanos(),
                Duration.ofSeconds(60).toNanos());
        List<Thread> threads = new ArrayList<>();
        for (int d = 0; d < drivers; d++) {
            threads.add(Thread.ofPlatform().name("soak-driver-" + d).daemon().start(() -> {
                while (System.nanoTime() - deadline < 0) {
                    attempt(call, callNumbers.getAndIncrement());
                    calls.increment();
                }
            }));
        }
        threads.add(Thread.ofPlatform().name("soak-periodic").daemon().start(() -> {
            int n = 0;
            while (System.nanoTime() - deadline < 0) {
                attempt(periodic, n++);
                try {
                    TimeUnit.SECONDS.sleep(1);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }));
        while (System.nanoTime() - deadline < 0) {
            TimeUnit.NANOSECONDS.sleep(Math.min(every, deadline - System.nanoTime()));
            samples.add(sample());
        }
        List<String> running = new ArrayList<>();
        for (Thread thread : threads) {
            thread.join(SETTLE.toMillis());
            if (thread.isAlive()) {
                running.add(thread.getName());
            }
        }
        check("every driver stopped", running.isEmpty(), running + " still running");
    }

    private void attempt(Call call, int n) {
        try {
            call.call(n);
        } catch (InterruptedException e) {
            unexpected(e);
            Thread.currentThread().interrupt();
        } catch (Exception | AssertionError e) {
            unexpected(e);
        }
    }

    /**
     * Counts one outcome of an operation.
     *
     * @param operation the operation, such as an endpoint
     * @param outcome what it gave, such as {@code value} or an exception's simple name
     */
    public void outcome(String operation, String outcome) {
        outcomes.computeIfAbsent(operation + " " + outcome, k -> new LongAdder()).increment();
    }

    /**
     * How many times an operation gave an outcome.
     *
     * @param operation the operation
     * @param outcome the outcome
     * @return the count
     */
    public long count(String operation, String outcome) {
        LongAdder count = outcomes.get(operation + " " + outcome);
        return count == null ? 0 : count.sum();
    }

    /**
     * How many times an operation gave an outcome other than {@code value}.
     *
     * @param operation the operation
     * @return the count
     */
    public long failures(String operation) {
        return outcomes.entrySet().stream()
                .filter(e -> e.getKey().startsWith(operation + " ") && !e.getKey().equals(operation + " value"))
                .mapToLong(e -> e.getValue().sum()).sum();
    }

    /**
     * Records a failure nobody expected; the run fails.
     *
     * @param failure the failure
     */
    public void unexpected(Throwable failure) {
        if (unexpected.size() < 100) {
            unexpected.add(failure);
        }
    }

    /**
     * Records a check; the run fails if one did not hold.
     *
     * @param what what must hold
     * @param ok whether it held
     * @param detail what the report says when it did not
     */
    public void check(String what, boolean ok, String detail) {
        checks.add((ok ? "- ✅ " : "- ❌ ") + what + (ok || detail.isEmpty() ? "" : ": " + detail));
    }

    /**
     * Whether a condition holds within a minute, for what settles once the load stopped.
     *
     * @param condition the condition
     * @return whether it held in time
     * @throws InterruptedException if interrupted
     */
    public static boolean settles(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + SETTLE.toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() - deadline > 0) {
                return false;
            }
            TimeUnit.MILLISECONDS.sleep(100);
        }
        return true;
    }

    /**
     * Takes the last sample, checks what grew, writes the report, and fails if a check did not hold.
     *
     * @throws IOException if the report cannot be written
     */
    public void finish() throws IOException {
        samples.add(sample());
        checkGrowth();
        check("no unexpected failure", unexpected.isEmpty(), unexpected.size() + " failures, the first: "
                + (unexpected.isEmpty() ? "" : stackTrace(unexpected.getFirst())));
        writeReport();
        List<String> failed = checks.stream().filter(line -> !line.startsWith("- ✅")).toList();
        if (!failed.isEmpty()) {
            throw new AssertionError(name + ": " + failed.size() + " checks failed (see " + reportDir.resolve("report.md")
                    + "):\n" + String.join("\n", failed));
        }
    }

    private Sample sample() {
        System.gc();
        System.gc();
        long heap = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed();
        Set<String> library = Thread.getAllStackTraces().keySet().stream().map(Thread::getName)
                .filter(threadName -> threadName.startsWith("resilience4cata"))
                .collect(Collectors.toCollection(TreeSet::new));
        Map<String, Integer> values = new LinkedHashMap<>();
        for (Watched w : watched) {
            values.put(w.what(), w.value().getAsInt());
        }
        return new Sample(Duration.ofNanos(System.nanoTime() - start), calls.sum(), heap, library, values);
    }

    private void checkGrowth() throws IOException {
        // the last sample is taken after the load: leave it out of the windows
        List<Sample> loaded = samples.subList(0, samples.size() - 1);
        long total = duration.toNanos();
        List<Sample> baseline = between(loaded, total / 5, total * 9 / 20);
        List<Sample> end = between(loaded, total * 3 / 4, Long.MAX_VALUE);
        List<Sample> warm = between(loaded, total / 5, Long.MAX_VALUE);
        if (baseline.isEmpty() || end.isEmpty()) {
            check("enough samples", false, samples.size() + " samples");
            return;
        }
        long before = lowest(baseline, Sample::heapAfterGc);
        long after = lowest(end, Sample::heapAfterGc);
        boolean heapOk = after - before <= heapBudget;
        check(String.format(Locale.ROOT, "the heap after GC did not grow (%.1f → %.1f MB, budget %d MB)",
                before / (double) MB, after / (double) MB, heapBudget / MB), heapOk, "");
        if (!heapOk) {
            dumpHeap();
        }
        Set<String> threads = warm.getFirst().libraryThreads();
        check("no new library thread", warm.stream().allMatch(s -> s.libraryThreads().equals(threads)),
                threads + ", then " + warm.stream().map(Sample::libraryThreads).filter(t -> !t.equals(threads))
                        .findFirst().orElse(Set.of()));
        for (Watched w : watched) {
            ToLongFunction<Sample> value = s -> s.values().get(w.what());
            if (w.constant()) {
                long first = value.applyAsLong(warm.getFirst());
                check(w.what() + " stayed at " + first, warm.stream().allMatch(s -> value.applyAsLong(s) == first),
                        "then " + highest(warm, value) + " at most");
            } else {
                long limit = highest(baseline, value) + w.slack();
                check(w.what() + " did not grow (at most " + limit + ")", highest(end, value) <= limit,
                        highest(end, value) + " in the last quarter");
            }
        }
    }

    private static List<Sample> between(List<Sample> samples, long fromNanos, long toNanos) {
        return samples.stream().filter(s -> s.elapsed().toNanos() >= fromNanos && s.elapsed().toNanos() < toNanos)
                .toList();
    }

    private static long lowest(List<Sample> samples, ToLongFunction<Sample> value) {
        return samples.stream().mapToLong(value).min().orElseThrow();
    }

    private static long highest(List<Sample> samples, ToLongFunction<Sample> value) {
        return samples.stream().mapToLong(value).max().orElseThrow();
    }

    private void dumpHeap() throws IOException {
        Files.createDirectories(reportDir);
        Path dump = reportDir.resolve("heap.hprof");
        Files.deleteIfExists(dump);
        ManagementFactory.getPlatformMXBean(HotSpotDiagnosticMXBean.class).dumpHeap(dump.toString(), true);
    }

    private void writeReport() throws IOException {
        Files.createDirectories(reportDir);
        StringBuilder out = new StringBuilder();
        out.append("## Soak: ").append(name).append("\n\n")
                .append(String.format(Locale.ROOT, "%s, Java %s, %d processors, max heap %d MB: %,d calls.%n%n",
                        duration, Runtime.version(), Runtime.getRuntime().availableProcessors(),
                        Runtime.getRuntime().maxMemory() / MB, calls.sum()));
        out.append("### Checks\n\n");
        checks.forEach(line -> out.append(line).append('\n'));
        out.append("\n### Outcomes\n\n| Operation | Outcome | Count |\n|---|---|---:|\n");
        new TreeMap<>(outcomes).forEach((key, count) -> {
            int space = key.indexOf(' ');
            out.append(String.format(Locale.ROOT, "| %s | %s | %,d |%n", key.substring(0, space),
                    key.substring(space + 1), count.sum()));
        });
        out.append("\n### Samples\n\n| Elapsed | Calls | Heap after GC (MB) | Library threads");
        watched.forEach(w -> out.append(" | ").append(w.what()));
        out.append(" |\n|---:|---:|---:|---:").append("|---:".repeat(watched.size())).append("|\n");
        for (Sample s : samples) {
            out.append(String.format(Locale.ROOT, "| %s | %,d | %.1f | %d", format(s.elapsed()), s.calls(),
                    s.heapAfterGc() / (double) MB, s.libraryThreads().size()));
            s.values().values().forEach(v -> out.append(" | ").append(v));
            out.append(" |\n");
        }
        if (!samples.isEmpty()) {
            out.append("\nLibrary threads: ").append(samples.getLast().libraryThreads()).append('\n');
        }
        if (!unexpected.isEmpty()) {
            out.append("\n### First unexpected failure\n\n```\n").append(stackTrace(unexpected.getFirst()))
                    .append("```\n");
        }
        Files.writeString(reportDir.resolve("report.md"), out);
        System.out.println(out);
    }

    private static String stackTrace(Throwable failure) {
        StringWriter text = new StringWriter();
        failure.printStackTrace(new PrintWriter(text));
        return text.toString();
    }

    private static String format(Duration elapsed) {
        long seconds = elapsed.toSeconds();
        return String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60);
    }

    private static Duration parse(String text) {
        String value = text.strip().toLowerCase(Locale.ROOT);
        long amount = Long.parseLong(value.substring(0, value.length() - 1));
        return switch (value.charAt(value.length() - 1)) {
            case 's' -> Duration.ofSeconds(amount);
            case 'm' -> Duration.ofMinutes(amount);
            case 'h' -> Duration.ofHours(amount);
            default -> throw new IllegalArgumentException("A duration such as 90s, 30m or 2h: " + text);
        };
    }
}
