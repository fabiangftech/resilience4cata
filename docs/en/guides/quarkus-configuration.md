# Quarkus: configuration

Where Quarkus reads the policies' settings from, the beans that customize the registry, and the switches that turn parts off.

## Configuration :id=configuration

The policies read the application's configuration under `resilience4cata.` (or `r4c.`), with the keys of the
[configuration reference](../reference/configuration.md) in camelCase or kebab-case:

<!-- snippet: quarkus-properties -->
```properties
resilience4cata.defaults.retry.delay=50ms
resilience4cata.defaults.circuit-breaker.minimum-calls=20
resilience4cata.configs.slow.retry.delay=500ms
resilience4cata.instances.orders.circuit-breaker.failure-rate-threshold=25
resilience4cata.instances."dev.resilience4cata.quarkus.guide.PaymentsGateway#charge(java.lang.String,long)".timeout.value=3s
%dev.resilience4cata.defaults.retry.max-attempts=2
```

- The values come from SmallRye Config, so every Quarkus source works: `application.properties`, YAML
  (`quarkus-config-yaml`), `.env`, system properties, `-D`, and expressions (`${…}`).
- **Profiles are Quarkus's**: `%dev.`, `%test.`, `%prod.` and your own. resilience4cata's own `profiles.<name>.*`
  keys keep working too.
- **Precedence is Quarkus's**: system properties over environment variables over `application.properties`.
  Environment variables use the [`R4C_` or `RESILIENCE4CATA_` names](configuration.md) of
  `resilience4cata-config` (SmallRye cannot map them back to camelCase keys). A `resilience4cata.properties` file on
  the class path is still read, below all of them.
- **Instance ids** other than letters, digits, `_` and `-` (the derived `<type>#<method>(<parameter types>)`) go in
  double quotes, as above.
- Configuration is read once, at startup, like everywhere else in resilience4cata: there is no reload.
- Keys under `quarkus.resilience4cata.` are the extension's own [switches](#switches).

**Validation at startup.** The registry is created when the application starts, so an unknown key or a bad value
stops it with every problem at once, and the file and line where each key was set:

```text
ERROR [io.quarkus.runtime.Application] Failed to start application
dev.resilience4cata.config.ConfigException: Invalid resilience4cata configuration (1 problem):
  [R4C-CFG-001] unknown key 'resilience4cata.defaults.retry.maxAtempts' (application.properties:2). Did you mean 'resilience4cata.defaults.retry.maxAttempts'? ...
```

At startup the `resilience4cata.instances.<id>.*` keys are also checked against the policy instances created so
far ([`R4C-CFG-013`](../errors.md#r4c-cfg-013)). Quarkus creates beans lazily, so the default is a warning
(`quarkus.resilience4cata.verify-instances=warn`): the wrappers of interfaces are created at startup, but annotated
classes only when first used, unless they are `@Startup` beans. Set `fail` when every protected class is created at
startup.

## Customizers and listeners :id=beans

A `ResilienceRegistryCustomizer` bean adjusts the registry builder, for example a named config in code:

<!-- snippet: quarkus-customizer -->
```java
@Singleton
public class ResilienceSetup implements ResilienceRegistryCustomizer {

    @Override
    public void customize(ResilienceRegistry.Builder builder) {
        builder.retry("slow", retry -> retry.maxAttempts(5).delay(Duration.ofSeconds(1)));
    }
}
```

Customizers run in `@Priority` order, before the properties, so the properties win:
`resilience4cata.configs.slow.retry.delay` above overrides the customizer's delay and keeps its `maxAttempts`.

Every `EventListener` bean is registered for the event type in its bean types (a raw listener gets every event):

<!-- snippet: quarkus-listener -->
```java
@Produces
@Singleton
EventListener<CircuitBreakerEvent.StateTransition> breakerAlerts(Alerts alerts) {
    return transition -> alerts.send(transition.id() + " is now " + transition.to());
}
```

A `Ticker` bean (the testkit's `ManualClock`) becomes the registry's clock. An application that produces its own
`ResilienceRegistry` bean replaces the extension's (customizers, listeners and metrics are then not applied); the
`ResilienceConfig` bean is still there to build it with `config.applyTo(builder)`.

## Switches :id=switches

| Property | Phase | Default | Effect |
|---|---|---|---|
| `quarkus.resilience4cata.beans.enabled` | build | `true` | Make the generated classes the beans (subclasses replace annotated classes, wrappers stand for interface beans) |
| `quarkus.resilience4cata.beans.exclude` | build | empty | Bean classes (fully qualified) to leave alone |
| `quarkus.resilience4cata.allow-retry-inside-transaction` | build | `false` | Allow `@Retry`/`@Hedge` on `@Transactional` methods of annotated classes instead of failing with R4C-QK-002 |
| `quarkus.resilience4cata.allow-missing-processor` | build | `false` | Build even when a bean has resilience4cata annotations but no generated class (its policies do not run) instead of failing with R4C-QK-008 |
| `quarkus.resilience4cata.health.enabled` | build | `true` | The readiness check, when SmallRye Health is present |
| `quarkus.resilience4cata.metrics.enabled` | build | `true` | Bind the registry to Micrometer or OpenTelemetry |
| `quarkus.resilience4cata.context-propagation.enabled` | build | `true` | Carry OpenTelemetry's context into the work policies start on another thread ([context](async.md#context-frameworks)) *Since 1.4.0.* |
| `quarkus.resilience4cata.verify-instances` | run time | `warn` | `fail`, `warn` or `off` for instance keys that match nothing at startup |
| `quarkus.resilience4cata.health.down-when-open` | run time | empty | Breaker ids (or `*`) that turn the readiness check DOWN while open |
