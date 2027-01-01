# Decisiones de diseño

> **Estado: en Maven Central y estable desde la 1.0.0** ([changelog](changelog.md)). Las seis políticas del MVP funcionan de punta a punta, sincrónicas y async, en interfaces y en clases anotadas, junto con la configuración externa, los classifiers, la API programática, los eventos, los snapshots y el testkit; ver [estado de la implementación](#estado-de-la-implementación). ¿Recién llegas? Empieza por el [inicio rápido](start/quickstart.md). Esta página también resume las decisiones de diseño tomadas antes del primer código (fase 1).
>
> English version: [en/design.md](../en/design.md)

resilience4cata es una librería de resiliencia para **Java 21+ puro**: circuit breaker, retry, timeout, bulkhead, rate limiter y fallback, declarados con **anotaciones** que funcionan **sin Spring, CDI ni AspectJ**, y pensada para tener **menos overhead que Resilience4j**.

## Por qué otra librería de resiliencia

1. **Anotaciones sin framework.** Las anotaciones de Resilience4j solo hacen algo a través de Spring AOP, AspectJ o Micronaut. El modo standalone de SmallRye Fault Tolerance es solo programático. Ninguna librería conocida ofrece resiliencia declarativa en Java puro ([01 §1.3, §4.2](research/01-landscape.md)).
2. **Rendimiento medible.** Resilience4j asigna memoria en cada llamada (272 B/op para un circuit breaker solo, según su propio JMH), usa un lock en su ventana deslizante por defecto y compone las políticas con lambdas compartidas que el JIT no puede inlinear ([01 §1.7](research/01-landscape.md), [03 §0](research/03-performance-internals.md)). Polly v8 (.NET) demuestra que se puede llegar a casi cero asignaciones.
3. **Múltiples configuraciones como feature principal**: configuraciones con nombre y herencia, perfiles, anotaciones compuestas propias como `@ExternalCall`, y overrides externos sin recompilar ([04 §6](research/04-api-and-configuration.md)).

## Decisiones tomadas en la fase 1

| Tema | Decisión | Detalle |
|---|---|---|
| Versión de Java | Java 21+, probado en 21 y 25 | [arquitectura](architecture.md#build-y-herramientas) |
| Build | Gradle con un DSL de Groovy mínimo; convention plugins escritos en Java; version catalog. Nada de Kotlin en el proyecto | [arquitectura](architecture.md#build-y-herramientas) |
| Mecanismo de anotaciones | **Procesador de anotaciones en compilación (APT)** que genera código Java. Sin proxies, generación de bytecode ni agentes en `core` | [arquitectura](architecture.md#mecanismo-de-anotaciones) |
| Frameworks | Solo Java puro por ahora | — |
| Módulos | Nombres de una palabra: `annotations`, `core`, `processor`, `config`, `testkit`, `micrometer`, `bom`, más los internos `benchmark`, `stress`, `examples` | [arquitectura](architecture.md#módulos) |
| Dependencias de `core` | Ninguna salvo JSpecify (ver abajo) | [arquitectura](architecture.md#módulos) |
| Políticas del MVP | `@CircuitBreaker`, `@Retry`, `@Timeout`, `@Bulkhead`, `@RateLimiter`, `@Fallback` | [features](policies/README.md) |
| Contrato de rendimiento | 0 B/op en el camino exitoso, sin locks en el camino caliente, verificado con JMH en CI | [features](performance.md) |
| Documentación | Markdown en `docs/en` y `docs/es`, servido con Docsify. El inglés es la fuente de verdad | [arquitectura](architecture.md#documentación) |
| Módulo `annotations` | Separado de `core` | [arquitectura](architecture.md#módulos) |
| Duraciones | Strings (`"250ms"`, `"2s"`, `"PT2S"`), validados por el procesador | [features](policies/README.md) |
| Build de convenciones de Gradle | Included build llamado `conventions` (respeta la regla de una palabra) | [arquitectura](architecture.md#build-y-herramientas) |
| Procesador | **Obligatorio.** Sin fallback con proxies en runtime. Si falta la clase generada, `Resilient.of` falla al arrancar con un mensaje que explica cómo agregar el procesador. El código que no se puede anotar usa la API programática de `core` | [arquitectura](architecture.md#mecanismo-de-anotaciones) |
| Retención de las anotaciones | `CLASS`: las anotaciones no se cargan en runtime, así `annotations` puede ser una dependencia `compileOnly`. Pasar a `RUNTIME` más adelante es un cambio compatible si algún día se agrega un fallback con proxies | [arquitectura](architecture.md#mecanismo-de-anotaciones) |
| Anotaciones en la interfaz vs la implementación | Con `Resilient.of(interfaz, impl, registry)` solo cuentan las anotaciones de la interfaz. En el estilo subclase (`Resilient.create(Impl.class, registry)`), al que una clase entra declarando al menos una anotación propia, las anotaciones de la clase **ganan**, atributo por atributo: interfaz < método de la interfaz < clase < método de la clase (un método que sobrescribe uno de una superclase le gana). Los métodos que sobrescriben los de `Object` solo toman las anotaciones escritas en ellos | [arquitectura](architecture.md#anotaciones-en-la-interfaz-vs-la-implementación) |
| Auto-invocación | **Se intercepta** en el estilo subclase: `this.otro()` pasa por el método generado, así que se aplican sus políticas. No es posible en el estilo wrapper de interfaz, porque las llamadas dentro de la implementación del usuario nunca llegan al wrapper; queda documentado, y quien lo necesite anota una clase no final | [arquitectura](architecture.md#auto-invocación) |
| Anotaciones de nulabilidad | JSpecify como dependencia real (`api`) de `core`: la única excepción a "cero dependencias". Es un jar de solo anotaciones de pocos KB, y da información de null al IDE, a Kotlin y a NullAway | [arquitectura](architecture.md#módulos) |
| Recarga en caliente | **Ninguna.** La configuración es inmutable una vez construido el registry; para cambiarla hay que reiniciar la aplicación. Así todos los valores de configuración quedan en campos `final` en el camino caliente | [features](guides/configuration.md) |
| Coordenadas | Dominio `resilience4cata.dev`: groupId de Maven `dev.resilience4cata`, paquete raíz `dev.resilience4cata` | [arquitectura](architecture.md#módulos) |

## Decisiones de API para 1.0 :id=api-decisions

Tomadas al revisar la API antes de congelarla ([plan hacia 1.0](plan-1.0.md), fase 1). Cada una mantiene la API actual a propósito; cambiarla después de 1.0 requeriría una versión mayor nueva, salvo que el cambio sea aditivo.

| Tema | Decisión | Por qué |
|---|---|---|
| `@Timeout` no tiene `name` | Se mantiene | Un timeout no tiene estado que valga la pena compartir por nombre; su `value` es la duración. Añadir `name` después es aditivo |
| Parámetros de lista de los builders (`retryOn(List<Class<? extends Throwable>>)`) | Se mantienen | `List.of(A.class, B.class)` escrito en la llamada infiere el tipo correcto; solo se rechaza una variable de tipo `List<Class<? extends Exception>>`. Ampliar a `Collection<…>` no compensaba una segunda forma para cada atributo de lista |
| Orden de argumentos: `Resilient.of(type, delegate, registry)`, `Resilient.create(type, registry, args…)`, `Pipeline.builder(registry, id)` | Se mantiene | `create` termina con los varargs del constructor, así que el registry no puede ir al final; `of` y `create` empiezan los dos por el tipo, y `Pipeline.builder` no tiene un tipo con el que empezar |
| El enum de la anotación `LimitAlgorithm` frente a `AdaptiveLimitConfig.Algorithm` | Se mantiene | Los enums de las anotaciones son tipos de primer nivel, donde `Algorithm` a secas sería vago; los de las configs están anidados, donde el nombre de la config los califica. Renombrar el enum de la config rompería además el código generado por 0.13.0, que lo nombra |
| Formas de los snapshots (los de retry, timeout y hedge incluyen `config`; los de bulkhead, rate limiter y adaptive limit copian algunos campos; el del circuit breaker no tiene ninguno de los dos) | Se mantienen | Cada snapshot lleva lo que un operador lee junto a los contadores en vivo; se pueden añadir componentes después (conservando el constructor viejo), así que un campo que falte todavía puede llegar |
| Las tasas de `CircuitBreakerSnapshot` son `-1` antes de que la ventana tenga `minimumCalls` | Se mantiene | Documentado en el record, y el JSON de los endpoints muestra el mismo `-1`. Un accesor `hasRates()` se puede añadir después |
| `Pipeline.Builder.retry(String)` junto a `retry(Consumer)` (y los mismos pares en cada política) | Se mantienen | `retry(null)` es ambiguo, pero null nunca es un argumento con sentido ahí; `retry(String, Consumer)` acepta un consumer nulo |
| `LockedOverride.policy` es un `String` | Se mantiene | Es la clave de configuración de la política (`retry`, `circuitBreaker`, …), el mismo texto que un usuario escribe en properties |
| Dos enums llamados `ExhaustedResult` (`Pipeline.ExhaustedResult` y el de la anotación, que además tiene `INHERIT`) | Se mantienen | Están en módulos distintos y rara vez se importan juntos; la anotación necesita `INHERIT` y el pipeline no debe tenerlo |
| Nombres de los interruptores de las tres integraciones: `resilience4cata.spring.*` y `resilience4cata.micronaut.*` pero `quarkus.resilience4cata.*`; `wrap` y un `exclude` de primer nivel en Spring, `beans.enabled` y `beans.exclude` en Quarkus, ningún interruptor general en Micronaut; el health check se apaga con `management.health.resilience4cata.enabled` en Spring pero con el `health.enabled` propio de la extensión en Micronaut y Quarkus | Se mantienen, a propósito | Cada uno sigue a su framework: las extensiones de Quarkus se configuran bajo `quarkus.`, Spring Boot apaga un health indicator bajo `management.health.`, y Micronaut envuelve solo los beans marcados con `@ResilientBean`, así que no hay nada que encender o apagar. Con nombres uniformes, cada integración parecería ajena a su propio framework. Renombrarlos rompería configuración que fijan los archivos de `contract/`; se podrían añadir alias más adelante |

## Estado de la implementación

| Pieza | Estado |
|---|---|
| `@Retry` | **Terminado de punta a punta**: anotación, validación y generación en el procesador, runtime `RetryPolicy`, registry con valores por defecto y configuraciones con nombre, anotaciones compuestas, combinación entre interfaz y método |
| `@CircuitBreaker` | **Terminado de punta a punta**: ventanas por cantidad y por tiempo, máquina de estados sin locks, sondeos en half-open con `maxWaitInHalfOpen`, llamadas lentas, `recordOn`/`ignoreOn`, instancias compartidas por `name`, anidado dentro de `@Retry`, y `forceOpen`/`disable`/`reset` desde `registry.circuitBreaker(id)` |
| `@Timeout` | **Terminado de punta a punta** (async: ver *Métodos async*). Métodos sincrónicos: la llamada sigue en el thread del llamador y un único watchdog compartido la interrumpe cuando se atrasa (resolución: `timeout / 16`, entre 1 y 50 ms, nunca antes de tiempo); la interrupción siempre se limpia después. Se aplica por intento, adentro del circuit breaker |
| `@Bulkhead` | **Terminado de punta a punta**: límite tipo semáforo con `maxConcurrent`; con `maxWait = "0"` un contador sin locks cuyos rechazos solo leen, si no un semáforo no justo con el mismo contador para los slots libres que estaciona a los virtual threads que esperan sin fijarlos; instancias compartidas por `name`; capa más interna, así un slot se ocupa solo mientras corre el método y la espera de uno cuenta para `@Timeout`. Los métodos async con `maxWait > 0` esperan sin bloquear: se encolan en orden FIFO, reciben directamente un slot liberado (la llamada arranca en un thread virtual nuevo) y se rechazan pasado `maxWait`; las llamadas sincrónicas y async comparten los slots, con una equidad aproximada entre ellas |
| `@RateLimiter` | **Terminado de punta a punta**: `permits` por `period` con GCRA (generic cell rate algorithm) sobre un solo `long`: una ráfaga de hasta `permits` después de un rato sin llamadas, y luego un permiso cada `period / permits`; sin thread de fondo, y un rechazo solo lee. Con `maxWait`, la llamada reserva el próximo permiso y duerme hasta que toca; si la espera se interrumpe, el permiso se devuelve. Instancias compartidas por `name`, inspección con `registry.rateLimiter(id)`. Capa dentro del circuit breaker, así las llamadas que rechaza el breaker no gastan permisos |
| `@Fallback` | **Terminado de punta a punta** (async: ver *Métodos async*), como capa más externa, así también ve los rechazos (`CallNotPermittedException`, `BulkheadFullException`, `RateLimitExceededException`, `CallTimeoutException`). Dos formas, las dos verificadas al compilar: una clase handler tipada (`FallbackHandler<T>`, con `T` asignable al tipo de retorno, constructor público sin argumentos y una instancia por método) que recibe un `FallbackContext` con la falla, la cantidad de intentos y los argumentos; o métodos hermanos con los parámetros originales más un parámetro de excepción opcional, donde gana el tipo de excepción más específico. Con el wrapper de interfaz, los métodos hermanos tienen que ser métodos `default`, abstractos o `static` de la interfaz, porque la clase generada no puede llamar a los privados. `applyOn`/`skipOn` filtran las fallas (gana `skipOn`). Con `@Retry`, el fallback corre donde el bucle de retry se rinde, así conoce los intentos sin asignar nada en el camino exitoso. Una excepción checked que lanza un handler se relanza si el método la declara; si no, se envuelve en `UndeclaredThrowableException`. Los métodos genéricos están soportados: los métodos hermanos declaran los mismos parámetros de tipo (por posición, con los mismos límites) y se llaman con argumentos de tipo explícitos; una clase handler solo sirve cuando el tipo del resultado no depende de los parámetros de tipo del método |
| `@Hedge` | **Terminado (solo async)** en 0.4.0: la misma llamada se vuelve a lanzar tras `delay` sin resultado, o enseguida tras una falla de `hedgeOn`; gana el primer éxito y los demás intentos se cancelan a través de cada política interna (un breaker no registra nada, un bulkhead libera el slot). Un `int` de progreso por llamada, cambiado con compare-and-set, decide el resultado exactamente una vez; las esperas van en el timer async sin locks (o exactas sobre un `ManualClock`); un presupuesto de hedge (activo por defecto) limita la carga extra. Excluyente con `@Retry` en un mismo método; los métodos sincrónicos son por ahora un error de compilación ([funcionalidades](policies/hedge.md)) |
| `@AdaptiveLimit` | **Terminado** en 0.6.0, sync y async: un bulkhead cuyo límite se mueve solo, entre `minLimit` y `maxLimit`, según la latencia de las llamadas (concurrency-limits de Netflix: `GRADIENT2`, el valor por defecto, o `AIMD`), recalculado una vez por ventana por el hilo que termina una llamada después de que la ventana terminó; los descartes (`dropOn`: timeouts y bulkheads llenos por defecto) hacen retroceder a AIMD; solo rechazo inmediato, todavía sin Vegas ([página](policies/adaptive-limit.md)) |
| Métodos async | **Terminado** para todas las políticas: un método que devuelve `CompletionStage<T>` o `CompletableFuture<T>` usa el camino async, decidido por el tipo de retorno (sin anotación extra). Una excepción lanzada antes de que el delegado devuelva un stage, o un stage `null`, cuenta como llamada fallida. Los reintentos se programan, nunca duermen: el primer intento corre en el thread del llamador, los siguientes en threads virtuales nuevos. El timeout falla el future con `CallTimeoutException` y cancela el stage atrasado (`Future.cancel`); corre en un timer sin locks (buzones repartidos por thread, un carril por duración, cancelación con un CAS de estado) que nunca dispara antes de tiempo y como mucho unos dos ticks tarde (tick = timeout async más corto / 16, entre 1 y 50 ms), y un stage que ya terminó no usa el timer. El bulkhead ocupa su slot hasta que el stage termina. El `maxWait` del rate limiter reserva el permiso y arranca la llamada cuando toca, sin bloquear. Los fallbacks pueden devolver `T` o un stage de `T`. Un solo thread de timer daemon para la librería; todo lo que dispara corre en un thread virtual. Los stages con comodín (`CompletionStage<? extends X>`, `CompletableFuture<?>`) están soportados: las políticas, los fallbacks y los classifiers trabajan con el límite superior `X`, y los fallbacks también pueden devolver un `CompletionStage<? extends X>`. Límites: sin `? super X` ni tipos de stage propios. Cancelar el future devuelto cancela el stage del delegado y cada capa suelta lo suyo: el bulkhead libera su slot, el breaker no registra nada, no queda ningún timeout ni backoff pendiente, no empieza otro intento y no corre ningún fallback (`AsyncCancellationEndToEndTest`, también con `Pipeline.executeAsync`) |
| `classifier` en `@Retry` / `@CircuitBreaker` | **Hecho**, sincrónico y async: un `Classifier<T>` decide para resultados y excepciones (`SUCCESS`, `FAILURE`, `IGNORE`), verificado al compilar, una instancia por método. Reemplaza a `retryOn`/`recordOn` (combinarlos es un error de compilación); `abortOn`/`ignoreOn` siguen ganando. Un resultado `FAILURE` se reintenta y, cuando se agotan los intentos, se devuelve tal cual (sin `@Fallback`), o se lanza como `ResultRejectedException`, que pasa por `@Fallback`, con `onExhaustedResult = THROW`. Un classifier que lanza una excepción (el del retry o el del breaker) termina la llamada enseguida, con un evento `GaveUp` (`CLASSIFIER_FAILED`). Los métodos sin classifier generan el mismo código que antes ([features](guides/classifiers.md)) |
| API programática (`Pipeline`) | **Hecho**: un pipeline inmutable construido a partir de un `ResilienceRegistry` para código que no se puede anotar; mismas políticas, orden y semántica que el código generado, sincrónico y async, con fallback y classifiers, `run(...)` para llamadas sin resultado, fallbacks async que devuelven un stage, y `onExhaustedResult`; sin asignar memoria en el camino exitoso sincrónico ([features](guides/pipeline.md)) |
| Eventos y snapshots | **Hecho**: eventos tipados y sellados (transiciones y rechazos del breaker, reintentos, timeouts, rechazos del bulkhead y del rate limiter, fallbacks), registrados en el builder del registry, sin costo cuando nadie escucha; `registry.snapshot()` y `snapshot()` en los handles devuelven records de solo lectura ([features](guides/observability.md)) |
| Soporte de tests (`testkit`) | **Hecho**: `ManualClock` controla reintentos, breakers, rate limiters, timeouts sincrónicos y async, esperas sincrónicas y async del bulkhead, y esperas async a través de `Builder.ticker(...)`; jitter con semilla con `Builder.random(...)` ([features](guides/testing.md)) |
| Clases anotadas (estilo subclase) | **Terminado de punta a punta**, sincrónico y async: una clase no final que declara una anotación de resiliencia obtiene una `<Clase>$Resilient extends <Clase>` generada, que se crea con `Resilient.create(Tipo.class, registry, argumentosDelConstructor...)` o con `new Tipo$Resilient(registry, ...)`. Solo se sobrescriben los métodos con políticas, y cada uno termina con `super.metodo(...)`, así que la auto-invocación (`this.otro()`) se intercepta. Las anotaciones de las interfaces implementadas y de las superclases se combinan atributo por atributo: interfaz < método de la interfaz < clase < método de la clase. Las clases final, sealed, abstractas, internas y privadas, los records, los enums y los métodos final anotados a nivel de método son errores de compilación. Una clase que solo implementa una interfaz anotada no se procesa: recibe las políticas de la interfaz con `Resilient.of` ([features](guides/annotated-classes.md)) |
| Configuración externa (módulo `config`) | **Hecho (MVP)**: archivos properties, recursos del classpath, variables de entorno (`R4C_…`) y propiedades del sistema (`r4c.…`); valores por defecto, configuraciones con nombre, `extends`, perfiles, overrides por instancia (`instances.<id>.*`, que ganan sobre los valores de las anotaciones); una configuración con nombre definida a la vez por código y externamente toma los valores externos atributo por atributo; validación estricta que informa todos los problemas a la vez con su fuente y un "¿quisiste decir…?" ([features](guides/configuration.md)), y `verifyInstances(registry)` para ids de overrides que no corresponden a ninguna instancia.; `locked = true` en una anotación protege sus valores de los overrides por instancia ([bloquear](guides/configuration.md#bloquear-una-instancia)). Pendiente: YAML |
| Registro como procesador incremental de Gradle | **Hecho**: el procesador está registrado como isolating (`META-INF/gradle/incremental.annotation.processors`); cada clase generada tiene como único elemento de origen la interfaz que envuelve, así que editar un archivo no relacionado recompila solo ese archivo, y editar un bundle, un handler o una superinterfaz reprocesa solo las interfaces que lo usan |
| Benchmarks JMH | Retry (uno y cuatro servicios), circuit breaker (ventanas por cantidad y por tiempo), timeout, bulkhead y rate limiter (1 y 4 threads), métodos async, classifiers y el `Pipeline` programático, vs Resilience4j; corridas completas base contra nueva en paralelo en AWS con `infra/bench.sh` ([benchmarks](benchmarks.md)) |
| jcstress (módulo `stress`) | **Hecho**: 21 tests jcstress de las políticas sin lock (contador del bulkhead, ráfaga y devolución del rate limiter, transiciones y estado quiet del circuit breaker, protocolo de sellos del timeout/watchdog, eventos de transición del breaker publicados una sola vez), verificados por mutación (17 de 18 mutantes detectados; un CAS solo release en el fin de llamada del timeout queda cubierto por un test, pero no se reprodujo en esta Mac). Se corren con `./gradlew :stress:jcstress -Pjcstress="-m quick"`; `./gradlew build` solo los compila |
| Códigos de error | **Hecho**: cada diagnóstico del procesador (`R4C-APT/ATR/CMP/ASY/CLS/FB/SUB`), error de envoltura o de pipeline en runtime (`R4C-RT`), error del registry y de configuración de políticas (`R4C-REG`: valores inválidos, configuraciones con nombre desconocidas o duplicadas, instancias compartidas en conflicto, ids de instancia desconocidos, con "¿quisiste decir…?") y problema de configuración (`R4C-CFG`) tiene un código estable y una sección en la [referencia de errores](errors.md), con un ejemplo incorrecto y su corrección; el build compila los ejemplos del procesador |
| Publicación | Preparada para Maven Central (`r4c.publish`, `bom`, `centralBundle`); 0.1.0 a 0.13.0 publicadas (`release.yml`) — ver [Publicar una versión](releasing.md) |
| Guía de usuario | **Hecha**: [primeros pasos](start/quickstart.md), con cada snippet compilado y ejecutado por `examples/.../GuideTest.java`; `README.md` en la raíz para GitHub |
| CI (GitHub Actions) | **Hecho**, en GitHub: `build` en JDK 21 y 25 en cada push y PR (`./gradlew build -PtestJdk=N`), `alloc-gate` en cada PR (`./gradlew :benchmark:allocationCheck`: 40 benchmarks contra sus presupuestos de B/op en `benchmark/allocation-budgets.properties`), `stress` (jcstress quick, en x86 y ARM) después de cada push a main y cada noche, `stress-default` (jcstress en modo por defecto en x86 y ARM) cada semana, `stress-mutants` (a mano: debilita una protección a la vez y comprueba que jcstress lo detecta, en x86 y ARM), `fuzz` (los tests de modelo y el fuzz del procesador con semillas nuevas) cada noche, `soak` (todas las políticas bajo carga durante 2 horas, y una aplicación Spring Boot, una Micronaut y una Quarkus durante una hora cada una, revisando que nada crezca: [prueba de carga larga](benchmarks.md#prueba-de-carga-larga)) cada semana, `mutation` (mutation testing de `core`, `processor`, `config` y `reactor` con PIT contra sus tests unitarios, un informe de los mutantes que ningún test detecta) cada semana, `canary` (los checks de los módulos de frameworks sobre la release más nueva de cada línea de framework, antes de que el proyecto la adopte: [canary](verification.md#canary)) cada semana, `sonar` (SonarCloud con cobertura), `consumer` (los artefactos publicados, instalados y usados por un proyecto Gradle y otro Maven, en class path y module path, como lo haría un usuario) en los PRs que tocan el build o el procesador, `actionlint` sobre los archivos de workflow; `release` (manual, sobre un tag `v<versión>`) corre primero el `build` completo; Dependabot para el catálogo de versiones y las actions, que están fijadas a SHAs de commit |

## Contexto para los arranques asíncronos (1.4.0) :id=context

Estado: **aprobada** por el dueño el 2026-12-04, con las tres decisiones tal como se propusieron: esta API, estas
reglas de fallas y el puente de Micrometer en `resilience4cata-micrometer`. El core la tiene desde el paso 2
([pasos](#context-steps)); la API de abajo es pública y se mantiene durante toda la línea 1.x
([hoja de ruta](roadmap.md#context)).

### El problema :id=context-problem

Una llamada asíncrona puede continuar en un thread que el llamador nunca ve. Estos son los lugares donde la librería
arranca trabajo más tarde, cada uno en un thread virtual nuevo (`Threads.startVirtual`):

| Dónde | Lo arranca | Qué se captura hoy |
|---|---|---|
| El siguiente intento de un retry (`RetryPolicy.AsyncAttempts`) | el timer de esperas compartido (`AsyncSupport.later`) | el class loader de contexto, en `later` |
| El siguiente intento de un hedge (`HedgePolicy`), tras su espera o enseguida tras una falla | el timer async, o `later(0, …)` | el class loader de contexto |
| El arranque diferido de un rate limiter (`RateLimiterPolicy.DelayedStart`) | `later(wait, …)` | el class loader de contexto |
| Una llamada encolada en un bulkhead que recibe su slot (`BulkheadPolicy`, `BulkheadWaiters`) | la llamada que libera el slot | el class loader de contexto, al crear el waiter |
| Un timeout async que dispara (`TimeoutTimer`) | el timer de timeouts | el class loader de contexto, al encolar la entrada |

El thread nuevo no hereda ningún valor thread-local, a propósito ([métodos async](guides/async.md)): el thread que lo
arranca pertenece a otra llamada. Así que el MDC, los spans de tracing y los thread-locals de seguridad y de locale
faltan en el intento, en los callbacks de las políticas, en el fallback y en los stages dependientes del llamador que
terminan en ese thread. Los logs y las trazas de un request pierden su contexto sin ningún error.

Al leer el código para este diseño apareció un bug relacionado. El class loader de contexto debería ser el del
llamador, como dice [métodos async](guides/async.md). Pero un retry y un hedge tras una falla lo capturan en `later`,
que corre en el callback del stage del intento fallido. Cuando el stage termina en otro thread (el de un cliente
HTTP), el class loader es el de ese thread. El diseño de abajo arregla las dos cosas con una sola captura.

### El diseño :id=context-design

**Capturar en el thread del llamador, cuando empieza la llamada. Restaurar alrededor del trabajo en el thread nuevo.
Deshacerlo después.**

```java
package dev.resilience4cata;

/** Carries a thread's context into the work the library starts on another thread for an asynchronous call. */
@FunctionalInterface
public interface ContextPropagator {

    /** On the caller's thread, when an asynchronous call starts. Must not hold anything that needs releasing. */
    Snapshot capture();

    @FunctionalInterface
    interface Snapshot {
        /** On the thread that runs the work, before it; the scope is closed after the work, on the same thread. */
        Scope restore();
    }

    @FunctionalInterface
    interface Scope extends AutoCloseable {
        @Override
        void close();
    }
}
```

Se registran en el registry, en el orden dado:

```java
ResilienceRegistry registry = ResilienceRegistry.builder()
        .contextPropagator(mdc)
        .contextPropagator(tracing)
        .build();
```

- **Dónde vive:** `PolicyEnvironment` guarda los propagadores del registry, compuestos en uno solo al construirlo, o
  `null` si no hay ninguno. Las políticas lo copian en un campo `final`, como hacen con el reloj.
- **Cuándo captura:** al empezar cada llamada asíncrona de una política que puede arrancar trabajo más tarde (retry,
  hedge, rate limiter con `maxWait`, bulkhead con `maxWait`, timeout async), en el thread del llamador, dentro del
  objeto de estado de la llamada que ya existe (`AsyncAttempts`, la llamada del hedge, `DelayedStart`, el waiter del
  bulkhead, la entrada del timer). El snapshot reemplaza ahí al campo del class loader: el class loader pasa a ser
  parte del snapshot, capturado en el mismo momento, lo que arregla el bug de arriba.
- **Dónde restaura:** en `Threads.startVirtual`, alrededor de la tarea: `try (Scope s = snapshot.restore()) { task.run(); }`.
  Con un `ManualClock`, las tareas corren en el thread que avanza el reloj, así que ahí `close()` importa: devuelve
  lo que tenía ese thread.
- **Políticas anidadas:** el arranque asíncrono de una política interna corre dentro del contexto restaurado de la
  externa, así que vuelve a capturar los mismos valores. Cada capa captura una vez por llamada; capturar una sola vez
  en la capa más externa requeriría código generado nuevo, y el código generado por procesadores anteriores tiene que
  seguir funcionando con este core.
- **Llamadas sincrónicas:** nada. Sus reintentos duermen y sus timeouts corren en el thread del llamador.
- **Reactor:** sin cambios. Los métodos `Mono` y `Flux` ya pasan el contexto de Reactor a cada intento, y la
  propagación automática de contexto del propio Reactor cubre ahí los thread-locals.
- **Llamadas canceladas:** un snapshot que nunca se restaura simplemente se descarta. Por eso `capture()` no debe
  retener recursos.

### Fallas en un propagador :id=context-failures

- `capture()` lanza: en el thread del llamador, cuando la política empieza la llamada y antes de que empiece un intento.
  En la política más externa la excepción le llega al llamador como la de cualquier código que llamó; en una interna,
  las políticas de fuera ven un intento fallido, como con cualquier excepción que lance la llamada.
- `restore()` lanza: ningún intento empieza sin su contexto. La llamada falla con esa excepción (los intentos que aún no
  empezaron no empiezan nunca), así ninguna llamada espera para siempre. El trabajo que solo termina una llamada (un
  timeout asíncrono que se dispara, una espera del bulkhead que vence) la termina igual, y la excepción va al manejador
  de excepciones no capturadas del thread.
- `close()` lanza: el trabajo ya terminó y su resultado está fijado, así que la excepción va al manejador de
  excepciones no capturadas del thread.

### Costo :id=context-cost

- **Sin propagador:** un chequeo de `null` por llamada asíncrona, en cada capa que puede arrancar trabajo más tarde.
  Los objetos de estado mantienen su tamaño: el campo del snapshot reemplaza al del class loader.
- **Con propagadores:** lo que cueste `capture()`, una vez por llamada y por capa, también en las llamadas que
  terminan sin arrancar ningún trabajo más tarde (un retry cuyo primer intento tiene éxito). Capturar solo cuando se
  programa trabajo leería el thread equivocado, como muestra el bug del class loader. `getCopyOfContextMap()` de MDC
  asigna un mapa en cada captura.
- **Medido antes de mergear:** JMH con uno y cuatro threads, antes y después, para los benchmarks async, y el gate de
  asignaciones sin cambios cuando no hay propagador.

### Las integraciones :id=context-integrations

- **Spring Boot, Micronaut, Quarkus:** se registra cada bean `ContextPropagator`, ordenado según el orden propio del
  framework (`@Order`/`Ordered` en Spring Boot, `@Order` en Micronaut, `@Priority` en Quarkus, la más alta primero).
  Los customizers corren después, así que todavía pueden agregar uno.
- **La propagación de contexto de Micrometer:** `resilience4cata-micrometer` recibe
  `MicrometerContextPropagator.create()`, basado en el `ContextSnapshotFactory` de `io.micrometer:context-propagation`.
  Lleva todos los valores que esa librería conoce (el MDC a través de su accessor de SLF4J, las observaciones y el
  tracing de Micrometer) con un solo propagador. `create(ContextSnapshotFactory)` acepta otro `ContextRegistry` o
  `clearMissing(true)`. La dependencia sigue siendo opcional (`compileOnly`, `requires static`), porque las
  aplicaciones de Spring Boot y Micronaut normalmente ya la tienen.
- **Registrados por su cuenta (1.4.0):** Micronaut declara un propagador de su `PropagatedContext`, que está en su
  core, activo por defecto: un llamante sin contexto captura un snapshot vacío compartido, y uno con contexto cuesta
  unos nanosegundos y ninguna asignación. Spring Boot declara un bean `MicrometerContextPropagator` cuando
  `resilience4cata-micrometer` e `io.micrometer:context-propagation` están en el class path (`@ConditionalOnClass` por
  nombre, `@ConditionalOnMissingBean`), pero solo con `resilience4cata.spring.context-propagation.enabled=true`:
  `captureAll()` asigna de 180 a 210 B en cada llamada asíncrona, también en las que salen bien al primer intento, que es el
  camino de éxito que protegen las reglas de los caminos calientes ([benchmarks](benchmarks.md#context-defaults)). El
  de Micronaut se omite con
  `micronaut.propagation=scoped-value`, donde `PropagatedContext.propagate()` lanza una excepción, para que esas
  aplicaciones sigan funcionando sin el contexto en lugar de fallar en cada llamada. Quarkus registra un `OpenTelemetryContextPropagator` (de `resilience4cata-opentelemetry`) cuando está
  `quarkus-opentelemetry`, activo por defecto (`quarkus.resilience4cata.context-propagation.enabled`, en
  construcción): el contexto de OpenTelemetry es su tracing, y en nuestro hilo virtual, que no tiene contexto de
  Vert.x, el almacenamiento de contexto de Quarkus recurre a un thread-local. SmallRye Context Propagation no permite
  capturar y restaurar por scope fuera de su SPI, así que no se lleva nada más. El tracing de Micronaut guarda el
  contexto de OpenTelemetry como un elemento de `PropagatedContext`, así que su propagador ya lleva el span.
- **La guía:** una sección en [métodos async](guides/async.md) con un propagador de MDC escrito a mano, y el de
  Micrometer.

### Tests :id=context-tests

- Primero, un test que hoy falla: una llamada async con retry cuyo stage termina en otro thread, que revisa el class
  loader del siguiente intento.
- Tests deterministas, con `ManualClock` y costuras package-private, para cada fila de la tabla de arriba: el valor
  se restaura para el intento, el fallback y los stages dependientes, y se quita después; una llamada cancelada antes
  de que arranque su trabajo nunca restaura; una falla en cada uno de los tres métodos.
- El código generado por la última versión publicada, corriendo sobre este core (`-Pr4c.generatedBy=baseline`),
  también obtiene la propagación, porque vive en el core.
- Mutation testing de los caminos nuevos (`:mutation:pitest`).

### Pasos :id=context-steps

1. Este diseño, aprobado (#202).
2. `core`: la API, la captura y la restauración, el arreglo del class loader, los tests y los números de JMH. Hecho.
3. Los beans de las integraciones, y el propagador de Micrometer. Hecho.
4. La guía, en todos los idiomas. Hecho.

## Métricas de llamadas y latencia (1.4.0) :id=call-metrics

Estado: **aprobado** por el responsable el 2026-12-04: las tres políticas y sus resultados, claves por instancia, una
cuenta y una duración total por resultado, y los éxitos de un retry síncrono contados solo por código generado con el
procesador 1.4.0 ([roadmap](roadmap.md#call-metrics)). Tras las primeras mediciones, el responsable eligió dos claves en
vez de una, para que contar nunca pague el reloj ([coste](#call-metrics-cost)), y, antes de los exportadores, un contador
de la duración en vez de un timer ([cómo se guarda](#call-metrics-storage)). Hecho en #209 y #210.

### Qué se cuenta :id=call-metrics-outcomes

| Política | Métrica (Micrometer, OpenTelemetry), tag `outcome` | Resultados |
|---|---|---|
| Circuit breaker | `r4c.circuitbreaker.calls` | `success`, `failure`, `ignored`: cómo clasificó el breaker la llamada |
| Retry | `r4c.retry.calls` | `success_without_retry`, `success_with_retry`, `failure_without_retry`, `failure_with_retry` |
| Timeout | `r4c.timeout.calls` | `success`, `failure`, `timeout` |

- **Los rechazos** siguen en `r4c.calls.rejected`: una llamada rechazada nunca se ejecutó y no tiene duración.
- **La duración del retry** cubre todos los intentos y las esperas entre ellos: lo que esperó quien llama. Un resultado
  que el clasificador rechazó, y para el que no quedan reintentos, es un fallo, igual que un clasificador que lanza.
- **Las llamadas canceladas** no se cuentan, como ya hace el breaker con su ventana.
- **Un timeout desactivado** no cuenta nada: no tiene capa que medir.
- **Los puntos de llamada que comparten el id de un timeout** tienen cada uno su propio timeout (a diferencia de las
  otras políticas, cuyas instancias comparten), pero cuentan en los contadores del primero, para que el handle y los
  exportadores vean todas las llamadas; deciden las claves del primer punto de llamada.

### Cómo se activa :id=call-metrics-switch

- **Dos claves por instancia,** `false` por defecto, heredadas por los valores por defecto y las configuraciones con
  nombre como cualquier otra clave, y en los builders (`CircuitBreakerConfig.Builder.recordCalls(true)`):
  - `recordCalls` (`defaults.circuitBreaker.recordCalls`, `instances.<name>.retry.recordCalls`, …) cuenta las
    llamadas por resultado. No lee el reloj.
  - `recordLatency` también las cuenta, y suma su duración por resultado. Lee el reloj dos veces por llamada.
- **Los exportadores la siguen:** Micrometer y OpenTelemetry exportan las instancias que la tienen activada, sin un
  interruptor propio. Una instancia que la tiene desactivada no exporta nada nuevo.
- **En código:** `CircuitBreakerHandle.callStats()`, `RetryHandle.callStats()` y `TimeoutHandle.callStats()` devuelven
  un `CallStats` (`outcomes()`, `count(outcome)`, `timed()`, `totalNanos(outcome)`), o `null` cuando las dos claves
  están desactivadas.

### Cómo se guarda :id=call-metrics-storage

- **Un `LongAdder` por resultado** para la cuenta, y con `recordLatency` un segundo para el total de nanosegundos, en
  un objeto `CallCounters` que solo existe cuando alguna clave está activada. Los contadores repartidos evitan que los
  hilos que cuentan a la vez escriban la misma línea de caché.
- **Exportado como dos contadores, sin histograma:** los módulos de métricas leen los adders al recolectar.
  `r4c.<policy>.calls` cuenta las llamadas (un `FunctionCounter`, un observable counter de OpenTelemetry) de cada
  instancia con cualquiera de las dos claves, y con `recordLatency` `r4c.<policy>.calls.duration` suma su duración en
  segundos; la media es la tasa de uno sobre la tasa del otro. Un `FunctionTimer` con `recordLatency` fue el primer
  plan, pero habría puesto las cuentas de las instancias con y sin ella en dos series de Prometheus
  (`r4c_retry_calls_total` y `r4c_retry_calls_seconds_count`), y OpenTelemetry no puede dar a un nombre dos tipos de
  instrumento. Los percentiles necesitarían buckets, que se pueden añadir más adelante sin cambiar nada de esto.
- **El reloj:** solo con `recordLatency`, se lee una vez al principio y una vez al final de cada llamada, con el reloj
  del registry (un `ManualClock` en los tests). El breaker lo lee al principio solo cuando lo necesitan la detección de
  llamadas lentas o `recordLatency`. Los objetos de deadline asíncronos del timeout guardan el inicio solo entonces, en
  una subclase, para no crecer cuando está desactivada.

### Código generado :id=call-metrics-generated

El breaker y el timeout ven cada llamada a través de métodos que el código generado ya llama, así que el código
generado por un procesador anterior también obtiene las cuentas. Un retry síncrono que tiene éxito no llama al core: el
bucle retorna. El procesador 1.4.0 añade `RetryPolicy.onSuccess(attempts, start)` antes del retorno, y pasa el inicio a
`pause` y a `onClassifierFailure`, para que se cuenten una espera interrumpida y un fallo del clasificador. Esto sube el
nivel del código generado a 3 (`Abi`, `ReactorAbi`). Con código de un procesador anterior, un retry síncrono cuenta sus
fallos y ningún éxito: la documentación indica recompilar con el procesador 1.4.0. Los retries asíncronos viven en el
core y lo cuentan todo con cualquier código generado.

### Coste :id=call-metrics-cost

- **Desactivado:** una comprobación de `null` sobre un campo `final` por llamada, en cada una de las tres políticas.
  Sin asignaciones ni lecturas del reloj.
- **`recordCalls`:** una suma repartida por llamada y política; sin asignaciones una vez que cada adder ha creado sus
  celdas.
- **`recordLatency`:** dos lecturas del reloj más y una segunda suma repartida. La primera medición en un portátil
  mostró que las lecturas del reloj cuestan mucho más que las sumas, y más aún con cuatro hilos: de ahí las dos claves.
  Los números están en [benchmarks](benchmarks.md#call-metrics).
- **Medido antes del merge:** JMH con uno y cuatro hilos, antes y después, con las claves desactivadas y activadas
  (`CallStatsBenchmark`), y el allocation gate sin cambios con ellas desactivadas.

### Pasos :id=call-metrics-steps

1. Este diseño; las claves, el conteo en el core, el `onSuccess` del procesador, los tests y los números de JMH.
2. Los exportadores de Micrometer y OpenTelemetry, `contract/metrics.txt` y la documentación: la FAQ, la página de
   migración y las guías de métricas.

## Métricas de intentos (1.4.0) :id=attempt-metrics

Estado: **aprobado** por el responsable el 2026-12-16 (R2-METRICS-2 en el [plan](plan-1.0.md)): los intentos del retry
contados por número y resultado, y cronometrados, por instancia, junto a las cuentas de llamadas
([arriba](#call-metrics)). Los intentos del hedge quedan para 1.5.

### Qué se cuenta :id=attempt-metrics-outcomes

| Métrica (Micrometer, OpenTelemetry) | Tipo | Tags |
|---|---|---|
| `r4c.retry.attempts` | counter (`{attempt}`) | `name`, `attempt` = `1` \| `2` \| `3` \| `4+`, `outcome` = `success` \| `failure` \| `rejected` |
| `r4c.retry.attempts.duration` | counter, segundos | `name`, `attempt`, `outcome` |

- **Una cuenta por intento que se ejecutó**, al terminar: una llamada que tiene éxito en su tercer intento cuenta el
  intento `1` `failure`, el `2` `failure` y el `3` `success`.
- **`rejected`** es un intento que terminó con una `CallRejectedException`: lo rechazó un circuit breaker, bulkhead,
  rate limiter o adaptive limit interior, o ya había pasado un [deadline](guides/deadlines.md). No pasó tiempo en el
  método protegido. Cualquier otro fallo es `failure`, y también lo son un resultado que el clasificador rechazó y un
  clasificador que lanza.
- **El tag `attempt`** llega hasta `maxAttempts`, y los intentos 4 y siguientes comparten `4+`, así que un retry tiene
  como mucho doce series por métrica, sea cual sea su `maxAttempts`.
- **La duración de un intento** es solo el intento, sin la espera antes del siguiente. La duración de las cuentas de
  llamadas ([arriba](#call-metrics-outcomes)) cubre los intentos y las esperas.
- **Un retry desactivado** cuenta su único intento como intento `1`.
- **Un intento asíncrono cancelado** no se cuenta, como no se cuentan las llamadas canceladas.
- **El intento de un método `Flux`** abarca su stream hasta el primer elemento, cuando el retry se compromete con él.

### Cómo se activa :id=attempt-metrics-switch

- **Una clave por retry,** `recordAttempts`, `false` por defecto: `defaults.retry.recordAttempts`,
  `instances.<name>.retry.recordAttempts`, una configuración con nombre, o `RetryConfig.Builder.recordAttempts(true)`.
  No hay atributo de anotación, igual que para `recordCalls`.
- **Sola, cuenta** y no lee ningún reloj. **Con `recordLatency`** también cronometra cada intento; el último intento
  comparte la lectura del reloj del final de la llamada, y cada intento que se reintenta cuesta dos más: su final, y el
  inicio del siguiente, tras la espera.
- **Las claves son independientes:** `recordLatency` activa las cuentas de llamadas (como `recordCalls`) pero no los
  intentos, y `recordAttempts` no activa ninguna cuenta de llamadas.
- **En código:** `RetryHandle.attemptStats()` devuelve un `AttemptStats` (`attempts()`, `outcomes()`,
  `count(attempt, outcome)`, `timed()`, `totalNanos(attempt, outcome)`), o `null` cuando la clave está desactivada.
- **Los exportadores la siguen**, sin un interruptor propio: una instancia con `recordAttempts` exporta
  `r4c.retry.attempts`, con una serie por intento y resultado desde el principio; las series `.duration`, solo con
  `recordLatency` también.

### Por qué sumas y no un histograma :id=attempt-metrics-sums

Polly informa la duración de cada intento como un histograma (`resilience.polly.strategy.attempt.duration`, con el
número del intento y si se manejó). Aquí, como en las cuentas de llamadas, una cuenta y una duración total por
serie: la media de un intento es la tasa de una sobre la tasa de la otra, y las cuentas responden la pregunta que
plantea el plan (¿empieza alguna vez un tercer intento?) sin buckets. Un histograma por intento y resultado
multiplicaría las doce series por sus buckets, y registrar en él cuesta más que una suma repartida en cada intento.
Los buckets se pueden añadir más adelante, con una clave propia, sin cambiar estas métricas.

### Código generado :id=attempt-metrics-generated

El bucle de un retry síncrono está en el código generado, así que este tiene que decir cuándo empezó cada intento:
el procesador 1.4.0 guarda un `r4c$attemptStart` junto a `r4c$start`, lo fija con el valor que ahora devuelve
`pause(delay, attempts, start)`, y lo pasa a `onSuccess`, `onFailure`, `onFailedResult` y `onClassifierFailure` (tres
sobrecargas nuevas; los métodos de 1.4 que no recibían el inicio del intento se cambiaron en su sitio, porque ninguna
versión publicada los tiene). Un inicio de `0` significa "no registrar": lo pasan los métodos que llama el código
generado anterior, así que un retry síncrono generado antes de 1.4.0 no cuenta intentos, en vez de contar sus fallos
sin sus éxitos. El nivel del código generado sigue en 3 (`Abi`): esto sale en la misma versión que las cuentas de
llamadas. Los retries asíncronos, los métodos `Mono` y `Flux` (que pasan por `executeAsync`) y `Pipeline` tienen sus
bucles en el core y cuentan los intentos con cualquier código generado.

### Cómo se guarda y lo que cuesta :id=attempt-metrics-cost

- **Un `LongAdder` por etiqueta de intento y resultado** (y un segundo para los nanosegundos con `recordLatency`), en
  un objeto que solo existe con la clave activada. Los contadores de llamadas y los de intentos están detrás de un
  mismo campo, así que un retry con todas las claves desactivadas sigue pagando una sola comprobación de `null` por
  llamada.
- **Desactivado:** nada más que esa comprobación. El estado por llamada del retry asíncrono conserva su tamaño: solo
  con intentos cronometrados usa una subclase que guarda el inicio del intento.
- **Activado:** una suma repartida por intento, y con `recordLatency` dos lecturas del reloj por intento reintentado.
  Sin asignaciones en una llamada síncrona ([medido](benchmarks.md#attempt-metrics)).

## Half-open automático (1.4.0) :id=auto-half-open

Estado: **aprobado** por el dueño el 2026-12-05: una clave de configuración y un setter del builder, sin atributo de
anotación por ahora: se puede agregar uno más adelante sin romper nada, mientras que uno publicado no se podría quitar
dentro de 1.x ([hoja de ruta](roadmap.md#auto-half-open)). Hecho en #213.

- **La clave:** `autoHalfOpen`, `false` por defecto, por instancia como todas las demás
  (`defaults.circuitBreaker.autoHalfOpen`, `instances.<name>.circuitBreaker.autoHalfOpen`), y
  `CircuitBreakerConfig.Builder.autoHalfOpen(true)`. Arranca trabajo en segundo plano, que una aplicación puede querer
  en producción y no en sus tests: una clave, no un valor fijado al compilar.
- **Una tarea por apertura, en el temporizador de demoras.** Cada paso a open, desde cualquier estado, programa una
  tarea con `PolicyEnvironment.later`: el scheduled executor compartido que ya corre los backoff del retry, o el
  `Ticker` del registro. El primer plan era un carril de `TimeoutTimer`, pero su hilo despierta cada `duration / 16`
  (entre 1 y 50 ms) mientras el carril sea alcanzable, es decir durante toda la vida del breaker; las aperturas son
  raras, y una tarea exacta por cada una no cuesta nada entre medio.
- **El mismo compare-and-set.** La tarea mueve la fase abierta para la que se programó con
  `transition(open, halfOpen)`, como lo hace una llamada. Gana exactamente una; una llamada que pierde encuentra la fase
  half-open y prueba. Las fases se comparan por identidad, así que una tarea cuya apertura terminó (reinicio, forzado
  abierto, deshabilitado o abierto de nuevo) no hace nada, y nunca acorta una apertura posterior.
- **Las pruebas empiezan con la primera llamada.** La fase half-open de la tarea está *en espera*: la primera llamada
  la cambia, por compare-and-set y sin evento, por una fase iniciada de la misma generación, para que
  `maxWaitInHalfOpen` cuente desde la primera prueba. Contar desde la tarea volvería a abrir el breaker, y rechazaría
  la llamada, en la primera llamada después de un período sin tráfico más largo que `maxWaitInHalfOpen`.
- **Referencia débil.** La tarea guarda el breaker con una `WeakReference`, y la fase abierta, que no apunta al
  breaker. Un breaker descartado mientras está abierto se recolecta; su tarea se dispara después de `waitInOpen`, no
  hace nada, y no queda nada encolado.
- **Eventos.** `StateTransition(OPEN, HALF_OPEN)` se publica en el hilo de la tarea: un hilo virtual nuevo con el class
  loader del hilo que abrió el breaker, o el hilo que avanza un ticker manual. La apertura se publica antes de
  programar su tarea, así que una espera de cero no puede publicar half-open primero.
- **Costo:** nada en el camino de cada llamada: `acquire` y `onSuccess` no cambian, y el camino half-open lee un campo
  `final` más. Con la clave encendida, una tarea y tres objetos pequeños por apertura.
- **Tests:** los órdenes de la tarea y una llamada, reproducidos en un ticker que corre las tareas cuando se le dice,
  con un seam para una llamada que leyó la fase abierta antes de que la tarea la moviera; las mismas carreras con
  jcstress (`CircuitBreakerAutoHalfOpenStress`); un breaker recolectado mientras está abierto; y el temporizador real
  de punta a punta. Cada test de carrera pasó un chequeo de mutación.

## Espera creciente en el estado abierto (1.4.0) :id=open-backoff

Estado: **aprobado** por el dueño el 2026-12-05: atributos de la anotación y claves de configuración, un multiplicador
de `1` y sin límite por defecto ([hoja de ruta](roadmap.md#open-backoff)). Hecho en #214.

- **Dos valores,** como `multiplier` y `maxDelay` del retry: `waitInOpenMultiplier` (finito, al menos 1, `1` por
  defecto: la espera fija de antes) y `maxWaitInOpen` (`0` por defecto: sin límite; si no, no más corto que
  `waitInOpen`). Los dos son atributos de `@CircuitBreaker`, claves de configuración y setters del builder, como
  `waitInOpen`. El procesador valida el multiplicador ([R4C-ATR-004](errors.md#r4c-atr-004)); el builder valida los
  dos.
- **Cuándo crece la espera.** Abrir desde closed espera `waitInOpen`. Volver a abrir desde half-open, porque las
  pruebas fallaron o tardaron más que `maxWaitInHalfOpen`, espera la espera anterior por el multiplicador, con tope.
  Cerrarse, y `reset()`, la olvidan. Sin límite, una espera que desbordaría queda en `Long.MAX_VALUE` nanosegundos.
- **Sin jitter.** Muchas instancias que abren juntas prueban juntas, como hoy; el jitter se puede agregar después.
- **Dónde se guarda:** cada fase abierta lleva su propia espera, y la fase half-open siguiente la pasa adelante, así
  que el estado sigue siendo una fase inmutable que se cambia por compare-and-set: ningún campo más que mantener
  consistente. `autoHalfOpen` programa su tarea con la espera de la fase abierta.
- **Costo:** nada por llamada. Un breaker abierto compara con la espera de su fase en vez de la del breaker, y abrir
  desde closed pasó a un método propio, así que el `record` de cada llamada quedó más chico.
- **Tests:** el test de modelo ahora sortea un multiplicador y un límite, y su modelo le da a cada apertura su espera
  documentada (`wait grew`, `wait capped` y `wait back to waitInOpen` deben aparecer); tests unitarios de la secuencia,
  `reset`, un half-open que venció, el desborde y la validación; los atributos del procesador; jcstress del breaker de
  nuevo; cada test pasó un chequeo de mutación contra los lugares que llevan la espera.

## Manifiesto de los métodos protegidos (1.4.0) :id=manifest

Estado: **aprobado** por el dueño el 2026-12-06: apagado por defecto ([hoja de ruta](roadmap.md#manifest)). Hecho en #216.

- **Apagado por defecto,** se enciende con `-Ar4c.manifest=true`. Un archivo que nadie pidió es ruido en el jar, y su
  uso principal, revisar cambios de políticas, requiere de todos modos que el usuario lo commitee.
- **Escrito con el filer en la salida de clases,** `META-INF/resilience4cata/manifest/<tipo>.json`, uno por tipo
  protegido, con el tipo como único elemento de origen. El procesador sigue siendo isolating, y la compilación
  incremental de Gradle borra el manifiesto de un tipo eliminado. Se consideró un directorio elegido por el usuario:
  escrito fuera del filer, Gradle no lo rastrea ni lo restaura desde su caché de build, y en un daemon de Gradle el
  directorio de trabajo del compilador no es el del proyecto. En su lugar, la [guía](guides/configuration.md#manifest)
  copia los manifiestos al repositorio con el `Sync` de Gradle o el `copy-resources` de Maven.
- **Qué contiene:** los métodos protegidos en orden de declaración, sus políticas de la más externa a la más interna,
  y solo los atributos escritos en las anotaciones, ya combinados, en el orden en que la anotación los declara, uno
  por línea. Los valores como se escribieron (`"200ms"`), las clases por su nombre borrado y las constantes de enum
  por su nombre. Los valores por defecto no aparecen: si no, un cambio de un valor por defecto reescribiría todos los
  manifiestos, y el diff ya no mostraría lo que alguien cambió. La configuración externa no se refleja; `locked`
  muestra dónde no puede cambiar un valor.
- **Contrato:** `format` es `1` en toda la 1.x, y `contract/manifest.txt` lista las rutas, sus tipos JSON y los
  valores de `kind` (el `ContractTest` del procesador).
- **Costo:** ninguno en ejecución, porque nadie lo lee; el código generado es el mismo con o sin la opción.
- **Tests:** manifiestos exactos para cada política, `@PolicyOrder`, la combinación de atributos de clase, método y
  bundle, un tipo anidado, y la opción ausente, `false` o inválida ([R4C-APT-008](errors.md#r4c-apt-008)). El fuzz
  test del procesador compila con la opción y comprueba que cada manifiesto se puede parsear, nombra su clase generada
  y solo lista políticas que esa clase tiene (verificado con mutaciones). ECJ escribe los mismos manifiestos que javac.

## Presupuestos de tiempo (1.4.0) :id=time-budgets

Estado: **aprobado** por el dueño el 2026-12-06, con la comprobación estricta al compilar ([hoja de ruta](roadmap.md#time-budgets)).
Hecho en #218.

- **`@TimeBudget("3s")`** en un método, un tipo o un bundle, leído como `@PolicyOrder`: el del método gana al del
  tipo. En un tipo se aplica solo a los métodos protegidos. No tiene clave de configuración: declara un requisito, y
  los valores configurados son lo que comprueba.
- **El peor caso** se acumula desde el método hacia afuera sobre `model.layers()`, así que `@PolicyOrder` cuenta: el
  método no tiene cota; un timeout acota todo lo que tiene dentro; un bulkhead o un rate limiter suma su `maxWait`; un
  circuit breaker o un adaptive limit no suma nada; un retry suma `maxAttempts` intentos y las esperas de backoff
  entre ellos antes del jitter, con `maxDuration` más un intento como tope; un hedge suma `(maxAttempts - 1) × delay`.
  Una capa desactivada no suma nada. Las sumas que desbordan no tienen cota.
- **Una sola clase hace la aritmética,** `dev.resilience4cata.generated.WorstCase` en core, y el retry espera los
  delays que calcula esa misma clase. El procesador depende de core para ello (solo en el path del procesador), así
  que las dos comprobaciones no pueden discrepar.
- **Al compilar es estricta:** los valores de las anotaciones, con los valores por defecto para el resto. Una
  configuración con nombre o la configuración externa pueden fijar otros valores, que el procesador no ve; un
  presupuesto que solo se cumple con ellos no es uno que declare el código. Por encima del presupuesto es
  [R4C-BUD-001](errors.md#r4c-bud-001), sin cota es [R4C-BUD-002](errors.md#r4c-bud-002), un `Flux` es
  [R4C-BUD-003](errors.md#r4c-bud-003): su timeout se reinicia con cada elemento.
- **Al crear la instancia,** el constructor generado llama a `WorstCase.check` con las políticas del método, después
  de construirlas, y falla con [R4C-REG-010](errors.md#r4c-reg-010). Está en core y no en el módulo de configuración
  porque los valores también pueden venir del builder del registro. No se añade nada a una llamada. El nivel 3 del
  código generado, el de la 1.4.0, ya cubre la nueva llamada.
- **Lo que no se cuenta,** y se dice: el tiempo propio del fallback, el retraso del temporizador del timeout (como
  mucho unos dos ticks) y el código síncrono que ignora la interrupción.
- **Manifiesto:** `worstCase` para cada método (`null` sin cota), `timeBudget` para un método que lo tiene. Campos
  nuevos, `format` sigue siendo `1`.
- **Tests:** los errores del procesador y sus mensajes, casos de tipo, bundle, clase y `@PolicyOrder`; la aritmética
  capa por capa en core; código generado sobre un `ManualClock` con 400 retries y timeouts aleatorios, nunca más largo
  que el peor caso e igual a él cuando nada acorta las esperas (verificado con mutaciones); la comprobación al crear;
  y el fuzz test del procesador, que agrega presupuestos a métodos con timeout, tres casos inválidos, y compara el
  manifiesto con la comprobación generada (verificado con mutaciones).

## Historial de eventos (1.4.0) :id=event-history

Resilience4j guarda un buffer de eventos recientes por instancia y lo sirve desde endpoints de Actuator, encendido por
defecto. resilience4cata publica eventos solo cuando alguien escucha ([lo que cuestan los eventos](guides/observability.md#cost)),
así que un historial siempre encendido haría que cada rechazo, retry y fallback asignara memoria. Por eso
`EventHistory` es un listener común, y las integraciones lo registran solo cuando se fija un tamaño de buffer.

- **Los eventos se guardan tal como se publican**, records y sus fallas, no como strings: convertirlos en el camino de
  la llamada costaría más que guardarlos. `toMap` convierte cuando alguien lee, con una rama por tipo de record y sin
  reflexión, así que funciona en una imagen nativa. El precio es la memoria: una falla guardada conserva su stack
  trace, y cada guía lo dice.
- **Un anillo por id de instancia**, creado con su primer evento mediante `computeIfAbsent`, para que una instancia
  ruidosa no desplace los eventos de una tranquila. Un anillo es un `AtomicReferenceArray` y un contador: un escritor
  toma un slot con `getAndIncrement` y guarda su evento con una escritura release. Sin locks, sin asignaciones más allá
  del evento mismo, y dos escritores nunca comparten un slot hasta que el anillo da la vuelta.
- **Las lecturas son de mejor esfuerzo.** Un lector copia los slots y los ordena por `nanoTime`; un evento escrito
  durante la copia puede faltar, y un slot sobrescrito puede mostrar un evento más nuevo. Alcanza para una página que
  muestra lo que pasó hace poco, y nunca bloquea una llamada. jcstress comprueba los primeros eventos de un anillo,
  una sobrescritura y una lectura durante una escritura (`EventHistoryStress`).
- **Las integraciones comprueban que el registry llame al historial.** Una aplicación puede construir su propio
  registry, al que la integración no puede agregarle un listener: el endpoint (y Quarkus al arrancar) registra una
  advertencia cuando el registry en uso no lo llama, mediante `ResilienceRegistry.hasListener`, `@Internal`.
- **No se guarda la hora del día.** Los eventos llevan el `nanoTime` del reloj del registry; la hora se calcula al
  leer, así que un reloj manual la mueve en los tests.
- **Un endpoint aparte, `resilience4cataevents`,** no una ruta nueva de `resilience4cata`: existe solo con un
  historial, y su JSON tiene su propio contrato (`contract/event-json.txt`). Quarkus tampoco tiene endpoint HTTP para
  el snapshot, así que sus eventos son una página de la Dev UI.

## Deadlines (1.4.0) :id=deadlines

Estado: **aprobado** por el responsable el 2026-12-14 ([roadmap](roadmap.md#deadlines)), en dos pull requests: la
API `Deadline` (#293), y luego un deadline declarado en el método, `@Timeout(total = ...)` (R2-POLICY-1, #294).

- **`Deadline` en core**, un momento sobre su propio reloj: `after(Duration)` sobre `System.nanoTime()`,
  `after(Duration, Ticker)` para un `ManualClock`. Se abre con un callback, `run(Runnable)` o `call(Task)` (cuyo tipo
  de excepción es un parámetro, para que el `IOException` de un filtro pase), nunca con un `AutoCloseable` que un hilo
  virtual podría dejar abierto. Es la forma de `ScopedValue.where(...).run(...)`, preview en Java 21, así que una
  versión mayor posterior puede pasar a él sin cambiar la API. Anidados, se aplica el que vence primero; los deadlines
  sobre relojes distintos se comparan por el tiempo que le queda a cada uno.
- **Viaja en un thread-local** (`dev.resilience4cata.internal.Deadlines`, no exportado), y en las llamadas asíncronas
  dentro del contexto que las políticas ya capturan en el hilo de quien llama ([`CallContext`](#context-design)),
  restaurado alrededor del trabajo en el hilo nuevo y devuelto después (un reloj manual ejecuta ese trabajo en el hilo
  que lo avanza). No necesita un `ContextPropagator`. Un contexto sin propagador ni deadline sigue siendo solo el class
  loader, así que una llamada no asigna nada más.
- **No cuesta nada hasta que se usa.** Las políticas llaman a `Deadlines.current()`, que lee un campo estático y
  devuelve `null` sin tocar el thread-local mientras ningún hilo haya instalado nunca un deadline. El campo es plano:
  un hilo que instala un deadline lo escribe antes, en su propio orden de programa, y las políticas leen solo el
  thread-local del hilo en el que corren, así que ninguna escritura de otro hilo tiene que hacerse visible y no hay
  carrera que probar con jcstress. Nunca se borra. Un interruptor en el registro era la alternativa: nada que pagar
  sin él, pero un deadline abierto con el interruptor apagado se ignoraría sin aviso.
- **Quién lo respeta:** el timeout (el menor entre su valor y el tiempo que queda; sin tiempo,
  `DeadlineExceededException` antes de apilar o llamar nada), el retry (ningún intento si la espera agotaría el tiempo
  que queda: `Reason.DEADLINE`, se relanza el último fallo), el hedge (ningún hedge una vez pasado:
  `SkipReason.DEADLINE`), el rate limiter y el bulkhead (`maxWait` limitado por el tiempo que queda, solo cuando una
  llamada esperaría). Un retry o un hedge asíncrono decide con el deadline del contexto capturado de la llamada, nunca
  con el thread-local del hilo que completó un intento.
- **Sin cambios en el código generado ni nivel nuevo.** Todo está en métodos de core que el código generado de los
  niveles 1 a 3 ya llama. El retry no rechaza una llamada al empezar: el código generado llama a `start()` fuera del
  `try` cuyo `catch` ejecuta un fallback fusionado, así que un rechazo ahí se saltaría el fallback. Rechaza en cambio
  el timeout de dentro, y el retry abandona entonces por el deadline.
- **`DeadlineExceededException`** se suma a la jerarquía sellada `CallRejectedException`, preasignada por timeout y
  sin stack trace, y el breaker nunca la registra, como los rechazos de los límites locales. Un timeout que el
  deadline recortó sigue siendo una `CallTimeoutException`, con `cutByDeadline()` y el tiempo que tuvo como
  `timeout()`: las políticas que lo rodean lo tratan como cualquier timeout, lo que dice la guía.
- **El fallback se ejecuta con el deadline de quien llama**, así que una llamada protegida que hace después del
  deadline falla al instante: quien llama también está esperando ese tiempo. Lo dice la guía.
- **`@Timeout(total = ...)`** abre un deadline de `total` alrededor de cada llamada, en código generado y en `Pipeline`:
  dentro del fallback y fuera de cualquier otra capa, `TimeoutPolicy.openTotal()` y `closeTotal(...)` en un
  `finally` (`executeTotalAsync` para un stage). En un método así el fallback deja de estar fusionado con el retry, de
  modo que una llamada cuyo deadline de quien llama ya pasó se rechaza ahí y aun así llega al fallback, cosa que el
  primer pull request no podía hacer con un fallback fusionado. El fallback se ejecuta con el deadline de quien llama:
  el deadline que abrió guarda el de fuera, que el `Pipeline` síncrono y el fallback asíncrono restauran. Con `total`
  escrito y `value` no, `value` es `total`. Un método sin `total` se genera exactamente como antes. `total` también es
  una clave de configuración, que lee la política: cambia el valor de un total declarado; donde el código generado no
  abre uno, el registro hace fallar la instancia al crearla con [R4C-REG-011](errors.md#r4c-reg-011), también a
  través de configuraciones con nombre compartidas, así que no se comprueba nada por llamada (un `Pipeline` lo
  aplica tal cual). El peor caso de un presupuesto de tiempo queda acotado por `total`. No en métodos `Mono`
  y `Flux` ([R4C-ASY-005](errors.md#r4c-asy-005)). El nivel del código generado sigue en 3: 1.4.0 es la primera
  versión con el nivel 3, así que todo core que lo ejecuta tiene `openTotal`.
- **Todavía no:** `Mono` y `Flux` (el contexto de Reactor es su lugar), el timeout de streaming de un
  `Flux`, y un evento para una llamada rechazada por su deadline (todavía sin tipo de `r4c.calls.rejected` para ella).
- **Tests:** las líneas de tiempo de la guía sobre un `ManualClock` a través de código generado, síncronas y
  asíncronas; un retry en un hilo virtual nuevo que ve el deadline de quien llama; cada política sobre los
  temporizadores de producción; el contexto llevado con y sin propagador; el contrato de métricas lista los dos
  motivos nuevos.

## Preguntas abiertas

Ninguna abierta. Las preguntas nuevas se agregan aquí.

## Documentos de investigación

| # | Documento | Tema |
|---|---|---|
| 01 | [Panorama](research/01-landscape.md) | Resilience4j a fondo, competidores, oportunidades |
| 02 | [Mecanismos de anotaciones](research/02-annotation-mechanisms.md) | APT vs proxies vs ByteBuddy vs agentes, con un JMH propio |
| 03 | [Rendimiento interno](research/03-performance-internals.md) | Algoritmos y diseño sin locks por política, metodología de benchmarks |
| 04 | [API y configuración](research/04-api-and-configuration.md) | Niveles de features, anotaciones, modelo de configuración |
| 05 | [Arquitectura del proyecto](research/05-project-architecture.md) | Módulos, Gradle, JPMS, herramientas, docs, versionado |

**Sobre la evidencia.** Cada documento de investigación marca sus afirmaciones: verificadas en código o documentación, medidas, o inferidas. El documento 04 se escribió de memoria, sin revisar las fuentes en internet. Hay que verificar sus referencias antes de apoyarse en ellas, sobre todo los nombres de anotaciones de SmallRye y el orden de ejecución de MicroProfile. Una afirmación de rendimiento sobre resilience4cata vale solo si está medida; las mediciones están en [benchmarks](benchmarks.md).
