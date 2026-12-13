/**
 * The Micronaut soak test ({@code ./gradlew :micronaut:soakTest}): a Netty application under the load of
 * {@code dev.resilience4cata.soak.HttpSoak} for {@code -Psoak.duration}. Its beans exist in the {@code soak}
 * environment only. Not in {@code test}.
 */
package dev.resilience4cata.micronaut.soak;
