# Spring Boot: configuration

Where Spring Boot reads the policies' settings from, the beans that customize the registry, and the switches that turn parts off.

## Configuration :id=configuration

The policies read the application's properties under `resilience4cata`, with the keys of the
[configuration reference](../reference/configuration.md) in kebab-case or camelCase:

<!-- snippet: spring-yaml -->
```yaml
resilience4cata:
  defaults:
    retry:
      delay: 50ms
    circuit-breaker:
      minimum-calls: 20
  configs:
    slow:
      retry.delay: 500ms
  instances:
    orders:
      circuit-breaker.failure-rate-threshold: 25
    "[dev.resilience4cata.spring.guide.StockClient#available(java.lang.String)]":
      timeout.value: 3s
```

- **Instance ids** other than letters, digits, `_` and `-` (the derived `<type>#<method>(<parameter types>)`)
  go in brackets, as Spring writes map keys: `"[com.acme.StockClient#available(java.lang.String)]"` in YAML,
  `resilience4cata.instances[com.acme.StockClient#available(java.lang.String)].timeout.value=3s` in
  `.properties`.
- **Lists** (`retry-on`, `abort-on`, `record-on`, `ignore-on`) can be YAML lists or comma-separated values.
- **Placeholders** (`${…}`) are resolved.
- **Precedence is Spring's**: command-line arguments and test properties over system properties over environment
  variables over `application-<profile>.yml` over `application.yml`. Environment variables use the
  [`R4C_` or `RESILIENCE4CATA_` names](configuration.md) of `resilience4cata-config`. A
  `resilience4cata.properties` file on the class path is still read, below all of them.
- **Profiles**: Spring profile documents (`application-prod.yml`, `spring.config.activate.on-profile`) are
  the natural way; resilience4cata's own `profiles.<name>.*` keys keep working too
  (`resilience4cata.profiles.active: ${spring.profiles.active:}` ties them together).
- Configuration is read once, at startup, like everywhere else in resilience4cata: there is no refresh.

**Validation at startup.** An unknown key or a bad value stops the startup with every problem at once, with
the file and line where it was set:

```text
***************************
APPLICATION FAILED TO START
***************************

Description:

Invalid resilience4cata configuration (1 problem):

    [R4C-CFG-001] unknown key 'resilience4cata.defaults.retry.max-atempts' (class path resource [application.yml] - 4:20). Did you mean 'resilience4cata.defaults.retry.max-attempts'? ...
```

Once the singletons exist, every `resilience4cata.instances.<id>.*` key must match a policy instance, or the
startup fails with [`R4C-CFG-013`](../errors.md#r4c-cfg-013). With lazy beans or pipelines built later, set
`resilience4cata.spring.verify-instances=warn` (the default under `spring.main.lazy-initialization=true`).

The module ships Spring Boot configuration metadata for the `defaults` keys and the switches below, which IDEs
that read it use to complete and document them.

## Customizers and listeners :id=beans

A `ResilienceRegistryCustomizer` bean adjusts the registry builder, for example a named config in code:

<!-- snippet: spring-customizer -->
```java
@Bean
ResilienceRegistryCustomizer slowBackends() {
    return builder -> builder.retry("slow", retry -> retry.maxAttempts(5).delay(Duration.ofSeconds(1)));
}
```

Customizers run in `@Order`, before the properties, so the properties win: `configs.slow.retry.delay` above
overrides the customizer's delay and keeps its `maxAttempts`. A `defaults.<policy>.*` key replaces a
customizer's `<policy>Defaults(...)` for that policy.

Every `EventListener` bean is registered for the event type in its generic signature (a raw listener gets every
event):

<!-- snippet: spring-listener -->
```java
@Bean
EventListener<CircuitBreakerEvent.StateTransition> breakerAlerts(Alerts alerts) {
    return transition -> alerts.send(transition.id() + " is now " + transition.to());
}
```

Listeners run on the thread that caused the event ([events](observability.md#events)). A listener bean must not
depend on a protected bean: the registry needs the listener, and the protected bean needs the registry.

A `Ticker` bean (the testkit's `ManualClock`) becomes the registry's clock. An application that defines its own
`ResilienceRegistry` bean replaces the auto-configured one (customizers and listener beans are then not
applied); the `ResilienceConfig` bean is still there to build it with `config.applyTo(builder)`.

## Switches :id=switches

| Property | Default | Effect |
|---|---|---|
| `resilience4cata.spring.wrap` | `true` | Replace beans of annotated interfaces by their wrapper |
| `resilience4cata.spring.exclude` | empty | Bean names to leave alone: no subclass, no wrapper, no checks |
| `resilience4cata.spring.allow-retry-inside-transaction` | `false` | Allow `@Retry`/`@Hedge` on transactional methods of annotated classes (one transaction for every attempt) instead of failing with R4C-SPR-004 |
| `resilience4cata.spring.allow-missing-processor` | `false` | Start even when a bean has resilience4cata annotations but no generated class (its policies do not run) instead of failing with R4C-SPR-006 |
| `resilience4cata.spring.verify-instances` | `fail` (`warn` with lazy initialization) | `fail`, `warn` or `off` for instance keys that match nothing |
| `resilience4cata.spring.health.down-when-open` | empty | Breaker ids (or `*`) that turn the health DOWN while open |
| `resilience4cata.spring.metrics.enabled` | `true` | Register the Micrometer meters |
| `resilience4cata.spring.context-propagation.enabled` | `false` | Register a `MicrometerContextPropagator` when `io.micrometer:context-propagation` is on the class path ([context](async.md#context-frameworks)) *Since 1.4.0.* |
| `management.health.resilience4cata.enabled` | `true` | The health indicator |
