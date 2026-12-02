/**
 * The scenarios every native test application serves (native/scenarios): {@code ScenariosIT} runs them against the
 * packaged application, the native image included ({@code testNative}). Not on the JVM with {@code @QuarkusTest},
 * whose {@code ManualClock} would stop the timeouts, hedges and pauses they wait for.
 */
package dev.resilience4cata.quarkus.scenarios;
