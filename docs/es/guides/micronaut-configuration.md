# Micronaut: configuración

De dónde lee Micronaut los ajustes de las políticas, los beans que personalizan el registro y los interruptores que apagan partes.

## Configuración :id=configuration

Las políticas leen la configuración de la aplicación bajo `resilience4cata`, con las claves de la
[referencia de configuración](../reference/configuration.md) en kebab-case o camelCase:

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

- **Los ids de instancia** que no sean letras, dígitos, `_` y `-` (el derivado
  `<tipo>#<método>(<tipos de parámetros>)`) contienen puntos, que Micronaut leería como anidamiento: escribe el id
  entre comillas dobles dentro de la clave YAML, como arriba (`'"com.acme.StockClient#available(java.lang.String)"'`),
  o da a la política un `name`.
- **Las listas** (`retry-on`, `abort-on`, `record-on`, `ignore-on`) pueden ser listas YAML o valores separados por
  comas.
- **Los placeholders** (`${…}`) se resuelven.
- **La precedencia es la de Micronaut**: línea de comandos sobre propiedades del sistema sobre variables de entorno
  sobre `application-<entorno>.yml` sobre `application.yml`. Las variables de entorno usan los
  [nombres `R4C_` o `RESILIENCE4CATA_`](configuration.md) de `resilience4cata-config`, leídos tal cual y no a través
  de la traducción de Micronaut. Un archivo `resilience4cata.properties` en el class path se sigue leyendo, por
  debajo de todos ellos.
- **Entornos**: los de Micronaut (`application-prod.yml`) son la vía natural; las claves propias
  `profiles.<nombre>.*` de resilience4cata siguen funcionando también, por separado.
- La configuración se lee una vez, al arrancar, como en todo resilience4cata: no hay refresco, y los beans no son
  `@Refreshable`.

**Validación al arrancar.** La configuración y el registro son beans `@Context`, así que una clave desconocida o un
valor incorrecto detienen el arranque con todos los problemas a la vez, nombrando el archivo donde se fijaron
(Micronaut no conserva números de línea):

```text
Bean definition [dev.resilience4cata.config.ResilienceConfig] could not be loaded: Error instantiating bean of type [dev.resilience4cata.config.ResilienceConfig]

Message: Invalid resilience4cata configuration (2 problems):
  [R4C-CFG-001] unknown key 'resilience4cata.defaults.retry.max-atempts' (application.yml): ... Did you mean 'resilience4cata.defaults.retry.max-attempts'?
  [R4C-CFG-002] invalid value 'soon' for 'resilience4cata.defaults.retry.delay' (application.yml): ...
```

Al arrancar, cada clave `resilience4cata.instances.<id>.*` debe corresponder a una instancia de política
([`R4C-CFG-013`](../errors.md#r4c-cfg-013)). Micronaut crea los singletons de forma perezosa por defecto, así que
las instancias de la mayoría de los beans aún no existen en ese momento: una clave sin correspondencia solo se
registra como advertencia, que puede ser una falsa alarma. Cuando el contexto crea sus singletons de forma
anticipada (`eagerInitSingletons(true)`), las instancias de los singletons existen y una clave sin correspondencia
detiene el arranque, salvo que la aplicación tenga beans protegidos que no son singletons (`@Prototype`,
`@Refreshable`, ámbito de petición), cuyas instancias aparecen cuando se crean: entonces sigue siendo una
advertencia. `resilience4cata.micronaut.verify-instances` (`fail`, `warn`, `off`) se impone a todos estos casos.

## Personalizar el registro :id=beans

Personaliza el builder del registro al estilo de Micronaut, con un `BeanCreatedEventListener`, por ejemplo una
configuración con nombre en código:

<!-- snippet: micronaut-customizer -->
```java
@Singleton
BeanCreatedEventListener<ResilienceRegistry.Builder> slowBackends() {
    return event -> event.getBean().retry("slow", retry -> retry.maxAttempts(5).delay(Duration.ofSeconds(1)));
}
```

Los listeners se ejecutan en `@Order`, antes de la configuración, así que la configuración gana:
`configs.slow.retry.delay` de arriba sobrescribe el retraso del listener y mantiene su `maxAttempts`. Una clave
`defaults.<política>.*` reemplaza el `<política>Defaults(...)` de un listener para esa política.

Cada bean `EventListener` se registra para el tipo de evento de su firma genérica (un listener sin tipo recibe
todos los eventos):

<!-- snippet: micronaut-listener -->
```java
@Singleton
EventListener<CircuitBreakerEvent.StateTransition> breakerAlerts(Alerts alerts) {
    return transition -> alerts.send(transition.id() + " is now " + transition.to());
}
```

Los listeners se ejecutan en el hilo que causó el evento ([eventos](observability.md#events)). Un bean listener no
debe depender de un bean protegido: el registro necesita el listener, y el bean protegido necesita el registro.

Un bean `Ticker` (el `ManualClock` del testkit) pasa a ser el reloj del registro. Para construir el registro tú
mismo, declara un bean con `@Replaces(ResilienceRegistry.class)`; el bean `ResilienceConfig` sigue ahí para
aplicar la configuración con `config.applyTo(builder)`.

## Interruptores :id=switches

| Propiedad | Por defecto | Efecto |
|---|---|---|
| `resilience4cata.micronaut.verify-instances` | `warn` (`fail` con singletons anticipados) | `fail`, `warn` u `off` para claves de instancia que no corresponden a ninguna instancia al arrancar |
| `resilience4cata.micronaut.exclude` | vacío | Nombres completos de clases de beans que se dejan en paz: no se envuelven, y no se revisan R4C-MN-004 ni R4C-MN-005. A diferencia del `exclude` de Spring y de Quarkus, no puede evitar que una clase anotada se reemplace por su subclase generada cuando se compila con `-Ar4c.inject=micronaut` (Micronaut elige las definiciones de beans antes de leer la configuración). Para correr una clase sin sus políticas en cualquier framework, apágalas: `resilience4cata.instances.<id>.<policy>.enabled=false` |
| `resilience4cata.micronaut.allow-retry-inside-transaction` | `false` | Permite `@Retry`/`@Hedge` en métodos transaccionales de clases anotadas (una transacción para todos los intentos) en lugar de fallar con R4C-MN-005 |
| `resilience4cata.micronaut.allow-missing-processor` | `false` | Crea un bean de una clase anotada que no tiene subclase generada (sus políticas no se aplican) en lugar de fallar con R4C-MN-007 |
| `resilience4cata.micronaut.health.enabled` | `true` | El indicador de salud |
| `resilience4cata.micronaut.health.down-when-open` | vacío | Ids de breakers (o `*`) que ponen la salud en DOWN mientras están abiertos |
| `resilience4cata.micronaut.metrics.enabled` | `true` | Registrar los medidores de Micrometer |
| `resilience4cata.micronaut.context-propagation.enabled` | `true` | Llevar el `PropagatedContext` de Micronaut al trabajo que los policies arrancan en otro hilo ([contexto](async.md#context-frameworks)) *Desde 1.4.0.* |
