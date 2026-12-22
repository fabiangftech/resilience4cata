package dev.resilience4cata.nativeimage.micronaut4.features;

import static java.lang.annotation.ElementType.METHOD;
import static java.lang.annotation.ElementType.TYPE;
import static java.lang.annotation.RetentionPolicy.RUNTIME;

import io.micronaut.aop.Around;
import java.lang.annotation.Retention;
import java.lang.annotation.Target;

/** The Micronaut guide's request deadline ({@code docs/en/guides/micronaut-policies.md#feature-deadlines}). */
@Around
@Retention(RUNTIME)
@Target({TYPE, METHOD})
public @interface RequestDeadline {
}
