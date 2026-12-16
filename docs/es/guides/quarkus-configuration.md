# Quarkus: configuración

De dónde lee Quarkus los ajustes de las políticas, los beans que personalizan el registro y los interruptores que apagan partes.

## Configuración :id=configuration

Las políticas leen la configuración de la aplicación bajo `resilience4cata.` (o `r4c.`), con las claves de la
[referencia de configuración](../reference/configuration.md) en camelCase o kebab-case:

<!-- snippet: quarkus-properties -->
```properties
resilience4cata.defaults.retry.delay=50ms
resilience4cata.defaults.circuit-breaker.minimum-calls=20
resilience4cata.configs.slow.retry.delay=500ms
resilience4cata.instances.orders.circuit-breaker.failure-rate-threshold=25
resilience4cata.instances."dev.resilience4cata.quarkus.guide.PaymentsGateway#charge(java.lang.String,long)".timeout.value=3s
%dev.resilience4cata.defaults.retry.max-attempts=2
```

- Los valores vienen de SmallRye Config, así que funciona cualquier fuente de Quarkus: `application.properties`,
  YAML (`quarkus-config-yaml`), `.env`, propiedades del sistema, `-D` y expresiones (`${…}`).
- **Los perfiles son los de Quarkus**: `%dev.`, `%test.`, `%prod.` y los tuyos. Las claves propias de
  resilience4cata `profiles.<nombre>.*` siguen funcionando también.
- **La precedencia es la de Quarkus**: propiedades del sistema sobre variables de entorno sobre
  `application.properties`. Las variables de entorno usan los
  [nombres `R4C_` o `RESILIENCE4CATA_`](configuration.md) de `resilience4cata-config` (SmallRye no puede
  convertirlos de vuelta en claves camelCase). Un fichero `resilience4cata.properties` en el classpath se sigue
  leyendo, por debajo de todos ellos.
- Los **ids de instancia** que no sean solo letras, dígitos, `_` y `-` (el derivado
  `<tipo>#<método>(<tipos de parámetros>)`) van entre comillas dobles, como arriba.
- La configuración se lee una vez, al arrancar, como en todo resilience4cata: no hay recarga.
- Las claves bajo `quarkus.resilience4cata.` son los [interruptores](#switches) propios de la extensión.

**Validación al arrancar.** El registro se crea cuando arranca la aplicación, así que una clave desconocida o un
valor incorrecto la detiene con todos los problemas a la vez, y el fichero y la línea donde se puso cada clave:

```text
ERROR [io.quarkus.runtime.Application] Failed to start application
dev.resilience4cata.config.ConfigException: Invalid resilience4cata configuration (1 problem):
  [R4C-CFG-001] unknown key 'resilience4cata.defaults.retry.maxAtempts' (application.properties:2). Did you mean 'resilience4cata.defaults.retry.maxAttempts'? ...
```

Al arrancar también se comprueban las claves `resilience4cata.instances.<id>.*` frente a las instancias de
políticas creadas hasta ese momento ([`R4C-CFG-013`](../errors.md#r4c-cfg-013)). Quarkus crea los beans de forma
perezosa, así que por defecto es una advertencia (`quarkus.resilience4cata.verify-instances=warn`): los envoltorios
de las interfaces se crean al arrancar, pero las clases anotadas solo cuando se usan por primera vez, salvo que sean
beans `@Startup`. Pon `fail` cuando todas las clases protegidas se crean al arrancar.

## Customizers y listeners :id=beans

Un bean `ResilienceRegistryCustomizer` ajusta el builder del registro, por ejemplo una configuración con nombre en
código:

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

Los customizers se ejecutan en orden de `@Priority`, antes de las propiedades, así que las propiedades ganan:
`resilience4cata.configs.slow.retry.delay` de arriba sustituye el retraso del customizer y mantiene su
`maxAttempts`.

Cada bean `EventListener` se registra para el tipo de evento de sus tipos de bean (un listener sin tipo recibe
todos los eventos):

<!-- snippet: quarkus-listener -->
```java
@Produces
@Singleton
EventListener<CircuitBreakerEvent.StateTransition> breakerAlerts(Alerts alerts) {
    return transition -> alerts.send(transition.id() + " is now " + transition.to());
}
```

Un bean `Ticker` (el `ManualClock` del testkit) pasa a ser el reloj del registro. Una aplicación que produce su
propio bean `ResilienceRegistry` sustituye al de la extensión (entonces no se aplican customizers, listeners ni
métricas); el bean `ResilienceConfig` sigue ahí para construirlo con `config.applyTo(builder)`.

## Interruptores :id=switches

| Propiedad | Fase | Por defecto | Efecto |
|---|---|---|---|
| `quarkus.resilience4cata.beans.enabled` | construcción | `true` | Convertir las clases generadas en los beans (las subclases sustituyen a las clases anotadas, los envoltorios representan a los beans de interfaces) |
| `quarkus.resilience4cata.beans.exclude` | construcción | vacío | Clases de beans (con nombre completo) que se dejan como están |
| `quarkus.resilience4cata.allow-retry-inside-transaction` | construcción | `false` | Permitir `@Retry`/`@Hedge` en métodos `@Transactional` de clases anotadas en lugar de fallar con R4C-QK-002 |
| `quarkus.resilience4cata.allow-missing-processor` | construcción | `false` | Compilar aunque un bean tenga anotaciones de resilience4cata sin clase generada (sus políticas no se aplican) en lugar de fallar con R4C-QK-008 |
| `quarkus.resilience4cata.health.enabled` | construcción | `true` | La comprobación de preparación, cuando SmallRye Health está presente |
| `quarkus.resilience4cata.metrics.enabled` | construcción | `true` | Vincular el registro a Micrometer u OpenTelemetry |
| `quarkus.resilience4cata.context-propagation.enabled` | construcción | `true` | Llevar el contexto de OpenTelemetry al trabajo que los policies arrancan en otro hilo ([contexto](async.md#context-frameworks)) *Desde 1.4.0.* |
| `quarkus.resilience4cata.verify-instances` | ejecución | `warn` | `fail`, `warn` u `off` para claves de instancia que no coinciden con nada al arrancar |
| `quarkus.resilience4cata.health.down-when-open` | ejecución | vacío | Ids de breakers (o `*`) que ponen la comprobación en DOWN mientras están abiertos |
