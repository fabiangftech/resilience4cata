package dev.resilience4cata.build;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;
import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;
import org.gradle.work.DisableCachingByDefault;

/**
 * Compares the bytes allocated per operation ({@code gc.alloc.rate.norm} from JMH's {@code -prof gc})
 * of each benchmark listed in the budgets file with its budget, and fails if any is over budget or
 * missing from the results.
 *
 * <p>The budgets file is a properties file: {@code <BenchmarkClass>.<method> = <bytes per op>}. A
 * benchmark passes if it allocates less than its budget plus {@value #TOLERANCE} byte, so a budget of
 * 0 accepts the fractions of a byte that JMH's own bookkeeping adds over a short run, but not one
 * object per call (16 bytes at least).
 *
 * <p>Each benchmark runs in several forks, and the fork that allocates least is the one compared with
 * the budget. Whether C2 scalar-replaces an object is decided once per JVM: a fork keeps the same
 * bytes in every iteration, and the next fork can allocate an object or two more (the Flux and Mono
 * benchmarks do on the CI runner, up to 56 B). An allocation the code started making shows in every
 * fork, so the lowest still catches it, while one unlucky fork no longer fails the gate.
 *
 * <p>A benchmark whose forks split often between two values can ask for more of them with a line
 * {@code extraForks.<BenchmarkClass>.<method> = <forks>}: {@code allocationExtraForks} runs it again in that many
 * forks ({@link #getExtraResults()}), and its lowest fork is taken from all of them.
 */
@DisableCachingByDefault(because = "The results come from a fresh benchmark run every time")
public abstract class AllocationCheck extends DefaultTask {

    /** Bytes per operation accepted above each budget. */
    static final double TOLERANCE = 1.0;

    private static final String METRIC = "gc.alloc.rate.norm";

    private static final String EXTRA_FORKS = "extraForks.";

    /** The budgets file. */
    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getBudgets();

    /** JMH's JSON result file. */
    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getResults();

    /**
     * JMH's JSON result file of the extra forks, read only when the budgets file asks for some. Internal: it exists
     * only then, and {@code allocationExtraForks}, on which this task depends, writes it afresh each time it runs.
     */
    @Internal
    public abstract RegularFileProperty getExtraResults();

    /** Markdown report, for CI summaries. */
    @OutputFile
    public abstract RegularFileProperty getReport();

    @TaskAction
    void check() throws IOException {
        Map<String, Double> budgets = readBudgets(getBudgets().get().getAsFile().toPath());
        Path budgetsFile = getBudgets().get().getAsFile().toPath();
        List<Path> resultFiles = new ArrayList<>(List.of(getResults().get().getAsFile().toPath()));
        if (!extraForks(budgetsFile).isEmpty()) {
            resultFiles.add(getExtraResults().get().getAsFile().toPath());
        }
        Map<String, List<Double>> forks = readResults(resultFiles);

        List<String[]> rows = new ArrayList<>();
        List<String> failures = new ArrayList<>();
        budgets.forEach((name, budget) -> {
            List<Double> perFork = forks.get(name);
            Double bytes = perFork == null ? null : perFork.stream().min(Double::compare).orElseThrow();
            String status;
            if (bytes == null) {
                status = "MISSING";
                failures.add(name + ": no " + METRIC + " result");
            } else if (bytes >= budget + TOLERANCE) {
                status = "OVER BUDGET";
                failures.add(String.format(Locale.ROOT, "%s: %.2f B/op in its lowest fork (forks: %s), budget %s B/op",
                        name, bytes, forks(perFork), format(budget)));
            } else {
                status = "ok";
            }
            rows.add(new String[] {name, bytes == null ? "-" : String.format(Locale.ROOT, "%.2f", bytes), format(budget), status,
                    perFork == null ? "-" : forks(perFork)});
        });

        String table = table(rows);
        Files.writeString(getReport().get().getAsFile().toPath(), markdown(rows, failures.isEmpty()), StandardCharsets.UTF_8);
        getLogger().lifecycle("Allocation per operation (JMH -prof gc, " + METRIC + ", lowest fork):\n" + table);
        if (!failures.isEmpty()) {
            throw new GradleException("Allocation gate failed for " + failures.size() + " of " + budgets.size()
                    + " benchmarks:\n  " + String.join("\n  ", failures)
                    + "\nOver budget: a success or rejection path started allocating. Find the allocation with"
                    + " ./gradlew :benchmark:jmh -Pjmh=\"<benchmark> -prof gc\" (or a JFR allocation profile);"
                    + " raise the budget only for an allocation that is intended and documented."
                    + "\nMissing: the benchmark was renamed or removed; update "
                    + getBudgets().get().getAsFile().getName() + ".");
        }
    }

    private static Properties load(Path file) throws IOException {
        Properties properties = new Properties();
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            properties.load(reader);
        }
        return properties;
    }

    private static Map<String, Double> readBudgets(Path file) throws IOException {
        Properties properties = load(file);
        Map<String, Double> budgets = new TreeMap<>();
        for (String name : properties.stringPropertyNames()) {
            if (name.startsWith(EXTRA_FORKS)) {
                continue;
            }
            String value = properties.getProperty(name).trim();
            try {
                budgets.put(name, Double.valueOf(value));
            } catch (NumberFormatException e) {
                throw new GradleException(file.getFileName() + ": budget of " + name + " is not a number: '" + value + "'", e);
            }
        }
        if (budgets.isEmpty()) {
            throw new GradleException(file.getFileName() + " lists no benchmarks");
        }
        return budgets;
    }

    /** The extra forks the budgets file asks for: {@code <BenchmarkClass>.<method>} to a number of forks. */
    static Map<String, Integer> extraForks(Path file) {
        try {
            Properties properties = load(file);
            Map<String, Double> budgets = readBudgets(file);
            Map<String, Integer> extra = new TreeMap<>();
            for (String key : properties.stringPropertyNames()) {
                if (!key.startsWith(EXTRA_FORKS)) {
                    continue;
                }
                String name = key.substring(EXTRA_FORKS.length());
                String value = properties.getProperty(key).trim();
                if (!budgets.containsKey(name)) {
                    throw new GradleException(file.getFileName() + ": " + key + " names a benchmark without a budget");
                }
                try {
                    int forks = Integer.parseInt(value);
                    if (forks < 1) {
                        throw new NumberFormatException(value);
                    }
                    extra.put(name, forks);
                } catch (NumberFormatException e) {
                    throw new GradleException(file.getFileName() + ": " + key + " is not a positive number of forks: '"
                            + value + "'", e);
                }
            }
            return extra;
        } catch (IOException e) {
            throw new GradleException("Cannot read " + file, e);
        }
    }

    /**
     * Maps {@code <BenchmarkClass>.<method>} to its bytes per operation in each fork: the mean of the fork's
     * iterations ({@code rawData}), or the score when there is no raw data. A benchmark listed twice (several
     * parameter sets) keeps the run whose lowest fork is highest. The forks of the same benchmark and parameters in
     * several files (the extra forks) count together.
     */
    private static Map<String, List<Double>> readResults(List<Path> files) throws IOException {
        Map<String, String> names = new LinkedHashMap<>();
        Map<String, List<Double>> runsByParams = new LinkedHashMap<>();
        for (Path file : files) {
            if (!(JsonReader.parse(Files.readString(file, StandardCharsets.UTF_8)) instanceof List<?> runs)) {
                throw new GradleException(file + " is not a JMH JSON result file");
            }
            for (Object run : runs) {
                if (run instanceof Map<?, ?> result
                        && result.get("benchmark") instanceof String benchmark
                        && result.get("secondaryMetrics") instanceof Map<?, ?> secondary
                        && secondary.get(METRIC) instanceof Map<?, ?> metric
                        && metric.get("score") instanceof Double score) {
                    String[] parts = benchmark.split("\\.");
                    String name = parts.length < 2 ? benchmark : parts[parts.length - 2] + "." + parts[parts.length - 1];
                    String key = benchmark + " " + result.get("params");
                    names.put(key, name);
                    runsByParams.computeIfAbsent(key, k -> new ArrayList<>()).addAll(perFork(metric.get("rawData"), score));
                }
            }
        }
        Map<String, List<Double>> measured = new TreeMap<>();
        runsByParams.forEach((key, perFork) ->
                measured.merge(names.get(key), perFork, (a, b) -> lowest(a) >= lowest(b) ? a : b));
        return measured;
    }

    private static List<Double> perFork(Object rawData, double score) {
        List<Double> perFork = new ArrayList<>();
        if (rawData instanceof List<?> forks) {
            for (Object fork : forks) {
                if (fork instanceof List<?> iterations && !iterations.isEmpty()) {
                    double sum = 0;
                    for (Object iteration : iterations) {
                        sum += ((Number) iteration).doubleValue();
                    }
                    perFork.add(sum / iterations.size());
                }
            }
        }
        return perFork.isEmpty() ? List.of(score) : perFork;
    }

    private static double lowest(List<Double> perFork) {
        return perFork.stream().min(Double::compare).orElseThrow();
    }

    private static String forks(List<Double> perFork) {
        List<String> values = new ArrayList<>();
        for (double bytes : perFork) {
            values.add(String.format(Locale.ROOT, "%.0f", bytes));
        }
        return String.join(" / ", values);
    }

    /** Include patterns for JMH, one per budgeted benchmark. */
    static List<String> includes(Path budgetsFile) {
        try {
            return includes(readBudgets(budgetsFile).keySet());
        } catch (IOException e) {
            throw new GradleException("Cannot read " + budgetsFile, e);
        }
    }

    /** Include patterns for JMH, one per benchmark name. */
    static List<String> includes(Iterable<String> names) {
        List<String> includes = new ArrayList<>();
        for (String name : names) {
            includes.add("\\." + name.replace(".", "\\.") + "$");
        }
        return includes;
    }

    private static String format(double budget) {
        return budget == Math.rint(budget) ? Long.toString((long) budget) : Double.toString(budget);
    }

    private static String table(List<String[]> rows) {
        String[] header = {"Benchmark", "B/op", "Budget", "Status", "Forks"};
        int[] width = new int[header.length];
        for (int i = 0; i < header.length; i++) {
            width[i] = header[i].length();
            for (String[] row : rows) {
                width[i] = Math.max(width[i], row[i].length());
            }
        }
        StringBuilder out = new StringBuilder();
        line(out, header, width);
        StringBuilder rule = new StringBuilder();
        for (int w : width) {
            rule.append("-".repeat(w)).append("  ");
        }
        out.append(rule.toString().stripTrailing()).append('\n');
        for (String[] row : rows) {
            line(out, row, width);
        }
        return out.toString();
    }

    private static void line(StringBuilder out, String[] cells, int[] width) {
        StringBuilder line = new StringBuilder();
        for (int i = 0; i < cells.length; i++) {
            String cell = cells[i];
            // Left-align the name and status, right-align the numbers.
            line.append(i == 1 || i == 2 ? " ".repeat(width[i] - cell.length()) + cell
                    : cell + " ".repeat(width[i] - cell.length()));
            line.append("  ");
        }
        out.append(line.toString().stripTrailing()).append('\n');
    }

    private static String markdown(List<String[]> rows, boolean passed) {
        StringBuilder out = new StringBuilder("## Allocation gate: ").append(passed ? "passed" : "FAILED").append("\n\n");
        out.append("B/op is the lowest fork's.\n\n");
        out.append("| Benchmark | B/op | Budget | Status | Forks |\n|---|---:|---:|---|---|\n");
        for (String[] row : rows) {
            out.append("| `").append(row[0]).append("` | ").append(row[1]).append(" | ").append(row[2]).append(" | ")
                    .append(row[3].equals("ok") ? "ok" : "**" + row[3] + "**").append(" | ").append(row[4]).append(" |\n");
        }
        return out.toString();
    }
}
