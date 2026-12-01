package dev.resilience4cata.config;

import java.util.ArrayList;
import java.util.List;

/**
 * Thrown when external configuration is invalid. Every problem found is reported at once, each with
 * a stable code ({@code R4C-CFG-nnn}), the offending key, where it came from (file and line,
 * environment variable or system property) and, when possible, the closest valid key.
 */
public final class ConfigException extends IllegalArgumentException {

    private static final long serialVersionUID = 1L;

    private final String[] problems;

    /** Each problem as {@link ProblemException#render()} wrote it: {@code [code] message}. */
    ConfigException(List<String> problems) {
        super(message(problems));
        this.problems = problems.toArray(String[]::new);
    }

    private static String message(List<String> problems) {
        StringBuilder message = new StringBuilder("Invalid resilience4cata configuration (")
                .append(problems.size()).append(problems.size() == 1 ? " problem):" : " problems):");
        for (String problem : problems) {
            message.append("\n  ").append(problem);
        }
        return message.toString();
    }

    /**
     * Returns each problem as one line, {@code [code] message}, in the order found.
     *
     * @return the problems, never empty
     * @see #details()
     */
    public List<String> problems() {
        return List.of(problems);
    }

    /**
     * Returns each problem with its code apart from its message, in the order found, for code that handles problems
     * by code rather than by reading the text.
     *
     * @return the problems, never empty, in the same order as {@link #problems()}
     * @since 1.2.0
     */
    public List<ConfigProblem> details() {
        List<ConfigProblem> details = new ArrayList<>(problems.length);
        for (String problem : problems) {
            int end = problem.indexOf("] ");
            details.add(problem.startsWith("[") && end > 0
                    ? new ConfigProblem(problem.substring(1, end), problem.substring(end + 2))
                    : new ConfigProblem("", problem));
        }
        return List.copyOf(details);
    }
}
