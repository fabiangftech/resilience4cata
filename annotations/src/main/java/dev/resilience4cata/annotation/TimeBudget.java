package dev.resilience4cata.annotation;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * The longest a call may take, policies included: every attempt, every wait between attempts, the hedges, and the
 * waits of the rate limiter and the bulkhead. The worst case that the method's policies allow is checked against it
 * twice: at compile time with the annotations' values (and the built-in defaults for the attributes they leave
 * unset), and when the generated class is created, with the values resolved from configuration. A worst case above
 * the budget, or a method that no timeout bounds, fails the compilation or the creation and shows the sum term by
 * term.
 *
 * <p>Not counted: the fallback's own time, a timeout firing late (at most about two watchdog ticks), and synchronous
 * code that ignores the timeout's interrupt. Not for methods that return a {@code Flux}, whose timeout restarts on
 * every element. On a method, on a type (for every protected method) or in a {@link ResiliencePolicy} bundle; the
 * method's wins over the type's. Checking costs nothing per call.
 *
 * @since 1.4.0
 */
@Documented
@Retention(RetentionPolicy.CLASS)
@Target({ElementType.METHOD, ElementType.TYPE})
public @interface TimeBudget {

    /** The longest a call may take, for example {@code "3s"}. Greater than zero. */
    String value();
}
