# Compatibilidad

Qué sigue funcionando al actualizar dentro de una misma versión mayor, desde 1.0.0, y qué puede crecer en una versión menor.

resilience4cata sigue [Semantic Versioning](https://semver.org/spec/v2.0.0.html). Hasta 1.0.0 una versión menor puede cambiar la API, y el [changelog](../changelog.md) lista cada cambio incompatible. Desde 1.0.0, las versiones menores y de parche de una misma mayor mantienen compatible todo lo que describe esta página; solo una nueva versión mayor puede romperlo.

## La API de Java :id=java-api

La API son todos los miembros públicos y protegidos de los paquetes que exporta un módulo publicado (`dev.resilience4cata`, `dev.resilience4cata.event`, `dev.resilience4cata.config`, `dev.resilience4cata.testkit`, etc.; para Spring Boot, `dev.resilience4cata.spring`; para Quarkus, `dev.resilience4cata.quarkus`; para Micronaut, cuyo jar no tiene `module-info`, los tipos públicos de `dev.resilience4cata.micronaut`). Dentro de una versión mayor se mantiene compatible a nivel binario y de código fuente. El build lo comprueba en cada cambio: compara cada módulo con la última release y, desde 1.0.0, falla ante un cambio incompatible.

No forman parte de la API:

- Los miembros marcados `@Internal`: son públicos solo para que otro módulo de resilience4cata, o el `ServiceLoader`, pueda alcanzarlos.
- Los miembros marcados `@Experimental`: pueden cambiar en cualquier versión menor hasta que se asienten. Hoy no hay nada marcado `@Experimental`.
- Los paquetes que un módulo no exporta, como `dev.resilience4cata.internal`, y los paquetes exportados o públicos solo por necesidad de un framework: `dev.resilience4cata.spring.autoconfigure` de Spring Boot (exportado para que `exclude` pueda nombrarlo) y `dev.resilience4cata.quarkus.runtime` de Quarkus (los beans y las raíces de configuración de la extensión). De la autoconfiguración se mantienen los nombres de las clases (para `exclude`), los nombres de los beans y los nombres de las propiedades `resilience4cata.spring.*`.
- `dev.resilience4cata.generated` y `dev.resilience4cata.reactor.generated`: se exportan solo para el código generado. No los llames desde tu código.

## Código generado :id=generated-code

El código generado por el procesador `1.a` funciona sobre core (y reactor) `1.b` para todo `b >= a`. Por eso, una librería compilada con resilience4cata sigue funcionando cuando la aplicación que la usa actualiza resilience4cata dentro de la misma versión mayor. La dirección contraria no está soportada: sobre un runtime más antiguo, el constructor generado falla de inmediato con [R4C-RT-021](../errors.md#r4c-rt-021). Importar el BOM mantiene las versiones alineadas. El texto del código fuente generado no forma parte del contrato y puede cambiar en cualquier versión.

## Más allá de Java :id=beyond-java

Esto también se mantiene dentro de una versión mayor:

- Las anotaciones y sus atributos, y las [claves de configuración](configuration.md) con sus formas como variable de entorno.
- Los nombres de propiedades de las integraciones: `resilience4cata.spring.*`, `resilience4cata.micronaut.*` y `quarkus.resilience4cata.*`.
- Los nombres y tags de las métricas, iguales en los módulos de Micrometer y OpenTelemetry ([Nombres de métricas](../guides/observability.md#metric-names)). Los nombres siguen separados por puntos, cada meter conserva su tag `name` y las tasas del circuit breaker siguen siendo porcentajes.
- El JSON de los endpoints de Spring Boot y Micronaut, que es `ResilienceSnapshot.toMap()` ([Snapshots](../guides/observability.md#snapshots)), y sus operaciones: las rutas, las claves del cuerpo de una escritura y los valores que aceptan.
- El JSON de cada evento en los endpoints `resilience4cataevents` y en la Dev UI de Quarkus, `EventHistory.toMap` ([historial de eventos](../guides/observability.md#history)), desde 1.4.0. Pueden aparecer tipos de evento y campos nuevos.
- El manifiesto que escribe el procesador con `-Ar4c.manifest=true` ([manifiesto](../guides/configuration.md#manifest)): sus campos y los valores de `kind`. Su `format` se queda en `1`.
- Los códigos de error como `R4C-ATR-001`. Un código nunca se renumera ni se reutiliza, y un código retirado conserva su sección en la [referencia de errores](../errors.md). El texto de un mensaje puede mejorar en cualquier versión, así que compara por el código, no por el texto.

## Versiones de los frameworks :id=framework-versions

Cada integración indica la versión más antigua del framework que soporta ([Instalación](../start/installation.md)) y se prueba con esa versión y con la última de su línea. Dos módulos sirven una línea anterior de un framework, compilados con las mismas fuentes que la actual: `resilience4cata-spring-boot3` (Spring Boot 3.5) y `resilience4cata-micronaut4` (Micronaut 4.10).

- **Mientras el proyecto del framework siga publicando correcciones para esa línea**, estos módulos reciben cada versión de resilience4cata, con las mismas funcionalidades, propiedades, métricas, endpoints y códigos de error que el módulo de la línea actual.
- **Cuando deje de hacerlo**, una versión menor posterior puede dejar de publicar el módulo. El changelog lo anuncia al menos una versión menor antes, con su propio encabezado.
- **Nada de lo ya publicado cambia**: las versiones publicadas del módulo siguen en Maven Central. Una aplicación que siga en esa línea se queda en la última versión de resilience4cata que lo publicó, cuya BOM aún lo incluye; la BOM de las versiones posteriores ya no.

## Cómo se comprueba :id=how-it-is-checked

CI ejecuta estas comprobaciones en cada cambio de resilience4cata:

- **La API de Java**: japicmp compara cada módulo publicado con la última release.
- **El código generado**: los tests de punta a punta se compilan con el procesador, las anotaciones y los módulos de la última release, descargados de Maven Central, y se ejecutan sobre los módulos nuevos.
- **Los archivos de configuración**: un archivo escrito para la última release, que usa todas las claves que esa release conoce (todos los atributos de todas las políticas, configs con nombre con `extends`, instancias, un perfil), lo leen esa release, descargada de Maven Central, y el código nuevo. El código nuevo no debe informar ningún problema ni registrar ningún aviso, y debe resolver cada configuración a los mismos valores.
- **Todo lo demás de esta página**: los nombres, tipos, unidades y tags de las métricas en los dos módulos de métricas, el JSON y las operaciones de los endpoints, las claves de configuración con sus variables de entorno y valores, los nombres de propiedades de las integraciones (y, en Spring Boot, los nombres de las autoconfiguraciones y de los beans) los códigos de error y los campos del manifiesto se comparan con los archivos del directorio [`contract`](https://github.com/fabiangftech/resilience4cata/tree/main/contract) del repositorio. Una entrada se puede añadir en una versión menor; quitar o cambiar una hace fallar el build.

## Qué puede crecer en una versión menor :id=growth

Añadir es compatible, así que una versión menor puede hacer cualquiera de estas cosas. Escribe código que lo tolere:

- **Constantes de enums** nuevas (`CircuitBreakerState`, `RetryEvent.Reason`, `Classifier.Outcome` y otros). Deja una rama `default` en un `switch` sobre ellos.
- **Tipos de eventos** nuevos, y componentes nuevos en los records de eventos existentes. Deja una rama `default` en un `switch` sobre eventos, y lee los eventos con sus accessors, no con record patterns que los descompongan. Un record que gana un componente conserva su constructor anterior, así que el código que crea eventos, como los tests de un listener, sigue compilando.
- **Tipos sealed** con subtipos nuevos cuando se añade una política: `PolicyConfig` una configuración nueva, `CallRejectedException` un rechazo nuevo, `ResilienceEvent` una interfaz de eventos nueva. Deja una rama `default` en un `switch` sobre ellos.
- **Métodos** nuevos en los handles (`CircuitBreakerHandle` y los demás) y en `FallbackContext`. La librería implementa estas interfaces; no las implementes ni las mockees.
- **Métodos de `Ticker`**: los que se añadan serán métodos `default`, así que tu propia implementación sigue compilando.
- **Atributos de anotaciones** nuevos, siempre con valor por defecto.
- **Snapshots** con componentes nuevos, y claves nuevas en el JSON de los endpoints. Como con los eventos, un record de snapshot conserva su constructor anterior. Ignora las claves que no conozcas.
- **Métricas**, códigos de error y claves de configuración nuevos.
- **El manifiesto** con campos nuevos, entre ellos la vista previa del plan compilado ([visión](../vision.md#plan-format)); los campos marcados como vista previa pueden cambiar entre versiones menores. Ignora los campos que no conozcas.
