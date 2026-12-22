# Blog

Articles about how resilience4cata is built, what it measures, and how to use it well.

## resilience4cata 1.4.0 is out

*1 January 2027*

How to upgrade, what changes on its own in Micronaut and Quarkus (context in asynchronous attempts, and why Spring Boot asks first), and what came after the preview: deadlines across calls and `@Timeout(total)`, attempt counts, a policy order for `Pipeline`, compile errors that link to their fix, a guide to combining policies, a support policy and the frameworks under load. [Read the article](release-1-4.md)

## resilience4cata 1.4.0, out on 1 January: what is coming

*10 December 2026*

Seven features, all off by default: context for asynchronous calls, call counts and latency, a circuit breaker that moves to half-open on its own and waits longer each time, time budgets checked by the compiler, a manifest and an event history. Also a faster async retry and a rate limiter regression fixed. [Read the article](coming-in-1-4.md)

## resilience4cata 1.3.0: Spring Boot 3 and Micronaut 4

*3 December 2026*

Two new modules bring the Spring Boot and Micronaut integrations to Spring Boot 3.5 and to Micronaut 4.10 on Java 21: how they are built from the same sources, what differs, how they are tested and how long they stay. [Read the article](spring-boot-3-and-micronaut-4.md)

## resilience4cata 1.0.0-RC4: your own bulkhead no longer opens the breaker

*14 November 2026*

The pilot found the circuit breaker opening through the method's own full bulkhead at a cold start, with no failure from the backend. Why that is a trap, the rule in RC4, and the pilot run on the new code. [Read the article](release-candidate-4.md)

## Testing lock-free code on ARM as well as x86

*10 November 2026*

The concurrency tests now run on ARM and x86 after every merge: why x86 alone could not catch a weakened memory ordering, what three runs on each showed, and why the one race they find is as common on x86. [Read the article](jcstress-on-arm-and-x86.md)

## Hedging when the hedges compete for the same service

*5 November 2026*

A simulation of `@Hedge` against one shared service, at loads from 30 % to 95 %: when hedging cuts the tail, when it collapses the service, and what the budget, the adaptive limit and cancellation change. [Read the article](hedging-under-contention.md)

## resilience4cata 1.0.0-RC2: try it before 1.0

*4 November 2026*

The API is frozen for 1.0: what a release candidate means here, what changed on the way, how to try it, and which feedback can still change 1.0.0. [Read the article](release-candidate.md)

## What a resilience annotation costs in Spring, Micronaut and Quarkus

*1 November 2026*

The beans each framework hands to an application, measured against Resilience4j's aspects and interceptors and SmallRye Fault Tolerance, plus the six cases resilience4cata did not win and what was done about the hedge. [Read the article](framework-annotations.md)

## A 1.9 ns circuit breaker: resilience generated at compile time

*27 October 2026*

Why decorators cost something on every call, what an annotation processor writes instead, and how resilience4cata compares with Resilience4j 2.4.0, ties and caveats included. [Read the article](compile-time-resilience.md)
