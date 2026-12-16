# Micronaut: configuration

Where Micronaut reads the policies' settings from, the beans that customize the registry, and the switches that turn parts off.

## Configuration :id=configuration

The policies read the application's configuration under `resilience4cata`, with the keys of the
[configuration reference](../reference/configuration.md) in kebab-case or camelCase:

<!-- snippet: micronaut-yaml -->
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
    '"dev.resilience4cata.micronaut.guide.StockClient#available(java.lang.String)"':
      timeout.value: 3s
```

- **Instance ids** other than letters, digits, `_` and `-` (the derived `<type>#<method>(<parameter types>)`)
  contain dots, which Micronaut would read as nesting: write the id in double quotes inside the YAML key, as
  above (`'"com.acme.StockClient#available(java.lang.String)"'`), or give the policy a `name`.
- **Lists** (`retry-on`, `abort-on`, `record-on`, `ignore-on`) can be YAML lists or comma-separated values.
- **Placeholders** (`${…}`) are resolved.
- **Precedence is Micronaut's**: command line over system properties over environment variables over
  `application-<environment>.yml` over `application.yml`. Environment variables use the
  [`R4C_` or `RESILIENCE4CATA_` names](configuration.md) of `resilience4cata-config`, read as they are rather
  than through Micronaut's mapping. A `resilience4cata.properties` file on the class path is still read, below all
  of them.
- **Environments**: Micronaut's (`application-prod.yml`) are the natural way; resilience4cata's own
  `profiles.<name>.*` keys keep working too, separately.
- Configuration is read once, at startup, like everywhere else in resilience4cata: there is no refresh, and the
  beans are not `@Refreshable`.

**Validation at startup.** The configuration and the registry are `@Context` beans, so an unknown key or a bad
value stops the startup with every problem at once, naming the file where it was set (Micronaut keeps no line
numbers):

```text
Bean definition [dev.resilience4cata.config.ResilienceConfig] could not be loaded: Error instantiating bean of type [dev.resilience4cata.config.ResilienceConfig]

Message: Invalid resilience4cata configuration (2 problems):
  [R4C-CFG-001] unknown key 'resilience4cata.defaults.retry.max-atempts' (application.yml): ... Did you mean 'resilience4cata.defaults.retry.max-attempts'?
  [R4C-CFG-002] invalid value 'soon' for 'resilience4cata.defaults.retry.delay' (application.yml): ...
```

At startup, each `resilience4cata.instances.<id>.*` key must match a policy instance
([`R4C-CFG-013`](../errors.md#r4c-cfg-013)). Micronaut creates singletons lazily by default, so the instances of
most beans do not exist yet then: an unmatched key is only logged as a warning, which may be a false alarm. When
the context creates its singletons eagerly (`eagerInitSingletons(true)`), the instances of singletons exist and an
unmatched key stops the startup, unless the application has protected beans that are not singletons
(`@Prototype`, `@Refreshable`, request scope), whose instances appear when they are created: then it stays a
warning. `resilience4cata.micronaut.verify-instances` (`fail`, `warn`, `off`) overrides all of these.

## Customizing the registry :id=beans

Customize the registry builder the Micronaut way, with a `BeanCreatedEventListener`, for example a named config
in code:

<!-- snippet: micronaut-customizer -->
```java
@Singleton
BeanCreatedEventListener<ResilienceRegistry.Builder> slowBackends() {
    return event -> event.getBean().retry("slow", retry -> retry.maxAttempts(5).delay(Duration.ofSeconds(1)));
}
```

Listeners run in `@Order`, before the configuration, so the configuration wins: `configs.slow.retry.delay` above
overrides the listener's delay and keeps its `maxAttempts`. A `defaults.<policy>.*` key replaces a listener's
`<policy>Defaults(...)` for that policy.

Every `EventListener` bean is registered for the event type in its generic signature (a raw listener gets every
event):

<!-- snippet: micronaut-listener -->
```java
@Singleton
EventListener<CircuitBreakerEvent.StateTransition> breakerAlerts(Alerts alerts) {
    return transition -> alerts.send(transition.id() + " is now " + transition.to());
}
```

Listeners run on the thread that caused the event ([events](observability.md#events)). A listener bean must not
depend on a protected bean: the registry needs the listener, and the protected bean needs the registry.

A `Ticker` bean (the testkit's `ManualClock`) becomes the registry's clock. To build the registry yourself,
declare a bean with `@Replaces(ResilienceRegistry.class)`; the `ResilienceConfig` bean is still there to apply
the configuration with `config.applyTo(builder)`.

## Switches :id=switches

| Property | Default | Effect |
|---|---|---|
| `resilience4cata.micronaut.verify-instances` | `warn` (`fail` with eager singletons) | `fail`, `warn` or `off` for instance keys that match no instance at startup |
| `resilience4cata.micronaut.exclude` | empty | Fully qualified class names of beans to leave alone: not wrapped, and R4C-MN-004 and R4C-MN-005 are not checked. Unlike Spring's and Quarkus's `exclude`, it cannot keep an annotated class from being replaced by its generated subclass when it is compiled with `-Ar4c.inject=micronaut` (Micronaut picks the bean definitions before it reads the configuration). To run a class without its policies in every framework, switch them off: `resilience4cata.instances.<id>.<policy>.enabled=false` |
| `resilience4cata.micronaut.allow-retry-inside-transaction` | `false` | Allow `@Retry`/`@Hedge` on transactional methods of annotated classes (one transaction for every attempt) instead of failing with R4C-MN-005 |
| `resilience4cata.micronaut.allow-missing-processor` | `false` | Create a bean of an annotated class that has no generated subclass (its policies do not run) instead of failing with R4C-MN-007 |
| `resilience4cata.micronaut.health.enabled` | `true` | The health indicator |
| `resilience4cata.micronaut.health.down-when-open` | empty | Breaker ids (or `*`) that turn the health DOWN while open |
| `resilience4cata.micronaut.metrics.enabled` | `true` | Register the Micrometer meters |
| `resilience4cata.micronaut.context-propagation.enabled` | `true` | Carry Micronaut's `PropagatedContext` into the work policies start on another thread ([context](async.md#context-frameworks)) *Since 1.4.0.* |
