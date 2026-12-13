/**
 * The Spring Boot soak test ({@code ./gradlew :spring:soakTest}): an MVC application on Tomcat with virtual threads,
 * under the load of {@code dev.resilience4cata.soak.HttpSoak} for {@code -Psoak.duration}. Not in {@code test}.
 */
package dev.resilience4cata.spring.soak;
