/**
 * The scenarios every native test application serves (native/scenarios): {@code ScenariosIT} runs them, and
 * {@code FeaturesCatalogIT} the 1.4.0 features, against the packaged application, the native image included
 * ({@code testNative}). Not on the JVM with {@code @QuarkusTest}, whose {@code ManualClock} would stop the timeouts,
 * hedges, pauses and retry delays they wait for.
 */
package dev.resilience4cata.quarkus.scenarios;
