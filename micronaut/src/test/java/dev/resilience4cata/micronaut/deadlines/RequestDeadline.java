package dev.resilience4cata.micronaut.deadlines;

import static java.lang.annotation.ElementType.METHOD;
import static java.lang.annotation.ElementType.TYPE;
import static java.lang.annotation.RetentionPolicy.RUNTIME;

import io.micronaut.aop.Around;
import java.lang.annotation.Retention;
import java.lang.annotation.Target;

// tag::micronaut-request-deadline-annotation[]
@Around
@Retention(RUNTIME)
@Target({TYPE, METHOD})
public @interface RequestDeadline {
}
// end::micronaut-request-deadline-annotation[]
