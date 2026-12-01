package dev.resilience4cata.config;

import java.util.Objects;

/**
 * One problem of a {@link ConfigException}, from {@link ConfigException#details()}. Components may be added in minor
 * versions (for example the key and where it came from, which the message already names); this constructor stays.
 *
 * @param code the stable code, such as {@code R4C-CFG-002} (see the error reference)
 * @param message what is wrong and how to fix it, without the code; its text may improve in any version
 * @since 1.2.0
 */
public record ConfigProblem(String code, String message) {

    /** Checks that nothing is null. */
    public ConfigProblem {
        Objects.requireNonNull(code, "code");
        Objects.requireNonNull(message, "message");
    }
}
