# Spring Boot: configuración

De dónde lee Spring Boot los ajustes de las políticas, los beans que personalizan el registro y los interruptores que apagan partes.

## Configuración :id=configuration

Las políticas leen las propiedades de la aplicación bajo `resilience4cata`, con las claves de la
[referencia de configuración](../reference/configuration.md) en kebab-case o camelCase:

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

- Los **ids de instancia** con algo más que letras, dígitos, `_` y `-` (el derivado
  `<tipo>#<método>(<tipos de parámetros>)`) van entre corchetes, como Spring escribe las claves de mapas:
  `"[com.acme.StockClient#available(java.lang.String)]"` en YAML,
  `resilience4cata.instances[com.acme.StockClient#available(java.lang.String)].timeout.value=3s` en
  `.properties`.
- Las **listas** (`retry-on`, `abort-on`, `record-on`, `ignore-on`) pueden ser listas YAML o valores separados
  por comas.
- Los **placeholders** (`${…}`) se resuelven.
- **La precedencia es la de Spring**: argumentos de línea de comandos y propiedades de prueba sobre propiedades
  del sistema sobre variables de entorno sobre `application-<perfil>.yml` sobre `application.yml`. Las variables
  de entorno usan los [nombres `R4C_` o `RESILIENCE4CATA_`](configuration.md) de `resilience4cata-config`. Un
  fichero `resilience4cata.properties` en el class path se sigue leyendo, por debajo de todos ellos.
- **Perfiles**: los documentos de perfil de Spring (`application-prod.yml`, `spring.config.activate.on-profile`)
  son la vía natural; las claves `profiles.<nombre>.*` propias de resilience4cata siguen funcionando
  (`resilience4cata.profiles.active: ${spring.profiles.active:}` las une).
- La configuración se lee una vez, al arrancar, como en todo resilience4cata: no hay recarga.

**Validación al arrancar.** Una clave desconocida o un valor incorrecto detienen el arranque con todos los
problemas a la vez, con el fichero y la línea donde se fijaron:

```text
***************************
APPLICATION FAILED TO START
***************************

Description:

Invalid resilience4cata configuration (1 problem):

    [R4C-CFG-001] unknown key 'resilience4cata.defaults.retry.max-atempts' (class path resource [application.yml] - 4:20). Did you mean 'resilience4cata.defaults.retry.max-attempts'? ...
```

Una vez creados los singletons, cada clave `resilience4cata.instances.<id>.*` debe corresponder a una instancia de
política, o el arranque falla con [`R4C-CFG-013`](../errors.md#r4c-cfg-013). Con beans perezosos o pipelines
construidos más tarde, pon `resilience4cata.spring.verify-instances=warn` (el valor por defecto con
`spring.main.lazy-initialization=true`).

El módulo incluye metadatos de configuración de Spring Boot para las claves `defaults` y los interruptores de
abajo, que los IDE que los leen usan para completarlas y documentarlas.

## Customizers y listeners :id=beans

Un bean `ResilienceRegistryCustomizer` ajusta el builder del registro, por ejemplo una config con nombre en código:

<!-- snippet: spring-customizer -->
```java
@Bean
ResilienceRegistryCustomizer slowBackends() {
    return builder -> builder.retry("slow", retry -> retry.maxAttempts(5).delay(Duration.ofSeconds(1)));
}
```

Los customizers se ejecutan en `@Order`, antes que las propiedades, así que ganan las propiedades:
`configs.slow.retry.delay` de arriba reemplaza el delay del customizer y conserva su `maxAttempts`. Una clave
`defaults.<política>.*` reemplaza el `<política>Defaults(...)` de un customizer para esa política.

Cada bean `EventListener` se registra para el tipo de evento de su firma genérica (un listener sin tipo recibe
todos los eventos):

<!-- snippet: spring-listener -->
```java
@Bean
EventListener<CircuitBreakerEvent.StateTransition> breakerAlerts(Alerts alerts) {
    return transition -> alerts.send(transition.id() + " is now " + transition.to());
}
```

Los listeners se ejecutan en el hilo que causó el evento ([eventos](observability.md#events)). Un bean listener no
debe depender de un bean protegido: el registro necesita el listener, y el bean protegido necesita el registro.

Un bean `Ticker` (el `ManualClock` del testkit) pasa a ser el reloj del registro. Una aplicación que define su
propio bean `ResilienceRegistry` reemplaza al autoconfigurado (entonces no se aplican customizers ni beans
listener); el bean `ResilienceConfig` sigue disponible para construirlo con `config.applyTo(builder)`.

## Interruptores :id=switches

| Propiedad | Por defecto | Efecto |
|---|---|---|
| `resilience4cata.spring.wrap` | `true` | Reemplaza los beans de interfaces anotadas por su envoltorio |
| `resilience4cata.spring.exclude` | vacío | Nombres de beans que dejar tal cual: sin subclase, sin envoltorio, sin comprobaciones |
| `resilience4cata.spring.allow-retry-inside-transaction` | `false` | Permite `@Retry`/`@Hedge` en métodos transaccionales de clases anotadas (una transacción para todos los intentos) en lugar de fallar con R4C-SPR-004 |
| `resilience4cata.spring.allow-missing-processor` | `false` | Arranca aunque un bean tenga anotaciones de resilience4cata sin clase generada (sus políticas no se aplican) en lugar de fallar con R4C-SPR-006 |
| `resilience4cata.spring.verify-instances` | `fail` (`warn` con inicialización perezosa) | `fail`, `warn` u `off` para claves de instancia que no corresponden a nada |
| `resilience4cata.spring.health.down-when-open` | vacío | Ids de breakers (o `*`) que ponen la salud en DOWN mientras están abiertos |
| `resilience4cata.spring.metrics.enabled` | `true` | Registra los medidores de Micrometer |
| `resilience4cata.spring.context-propagation.enabled` | `false` | Registra un `MicrometerContextPropagator` cuando `io.micrometer:context-propagation` está en el class path ([contexto](async.md#context-frameworks)) *Desde 1.4.0.* |
| `management.health.resilience4cata.enabled` | `true` | El indicador de salud |
