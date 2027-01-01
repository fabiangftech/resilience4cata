# Preguntas frecuentes

Respuestas breves a las preguntas que la gente hace primero, con enlaces a los detalles.

## General :id=general

### ¿Qué es resilience4cata? :id=what

Una biblioteca de resiliencia basada en anotaciones para Java 21+ puro: retry, hedging, circuit breaker, rate limiter, límite de concurrencia adaptativo, timeout, bulkhead y fallback. Un procesador de anotaciones convierte las anotaciones en código fuente Java común en tiempo de compilación, así que no hay proxies, ni generación de bytecode, ni agentes en tiempo de ejecución. Consulta [Cómo funciona](start/how-it-works.md).

### ¿Qué versiones de Java se admiten? :id=java

Java 21 o posterior, al compilar y en tiempo de ejecución. La biblioteca se compila con `--release 21` y se prueba en Java 21 y 25.

### ¿Funciona con Spring, Quarkus, Micronaut o Jakarta CDI? :id=frameworks

| Framework | Integración |
|---|---|
| Spring Boot 4.1+ | `resilience4cata-spring` (desde 0.4.0): las clases anotadas se instancian como su subclase generada, los beans de interfaces anotadas se envuelven, el registry se configura desde `application.yml`, más salud, un endpoint de actuator y métricas. Sin AOP. [Guía de Spring Boot](guides/spring.md) |
| Spring Boot 3.5+ | `resilience4cata-spring-boot3` (desde 1.3.0): la autoconfiguración del módulo de Spring Boot 4 para Spring Boot 3. [Spring Boot 3](guides/spring.md#spring-boot-3) |
| Spring Boot 3 | no soportado |
| Micronaut 5.2+ (Java 25) | `resilience4cata-micronaut` (desde 0.5.0): los beans de interfaces anotadas marcados con `@ResilientBean` se envuelven, las clases anotadas compiladas con `-Ar4c.inject=micronaut` se crean como su subclase generada, el registry se configura desde `application.yml`, más salud, un endpoint de gestión y métricas. Sin AOP. [Guía de Micronaut](guides/micronaut.md) |
| Micronaut 4.10+ (Java 21) | `resilience4cata-micronaut4` (desde 1.3.0): la integración del módulo de Micronaut 5 para Micronaut 4. [Micronaut 4](guides/micronaut.md#micronaut-4) |
| Quarkus 3.40+ | `resilience4cata-quarkus` (desde 0.5.0), una extensión de Quarkus: las clases anotadas pasan a ser su subclase generada como bean, los beans de interfaces anotadas y los clientes REST se inyectan a través de su envoltorio, el registry se configura desde `application.properties`, más una comprobación de preparación, métricas y comprobaciones al construir (incluido un choque con SmallRye Fault Tolerance). Sin interceptores. [Guía de Quarkus](guides/quarkus.md), con [SmallRye Fault Tolerance frente a resilience4cata](guides/quarkus.md#smallrye) |
| Jakarta CDI | ninguna todavía, y no hace falta: las clases generadas son Java puro, así que crea tú el objeto (`Resilient.of(…)` o `new C$Resilient(registry, …)`) y regístralo como bean de la forma en que lo haga tu framework. Los constructores generados de las clases anotadas copian `@Inject` y los qualifiers, así que un contenedor también puede instanciar `C$Resilient` directamente |

En ningún caso hay proxies, AOP ni escaneo de anotaciones en tiempo de ejecución.

### ¿Es un fork de Resilience4j? :id=fork

No. Cubre políticas similares con un diseño distinto: código generado en tiempo de compilación en lugar de decoradores, un solo registry para todas las políticas y configuración resuelta una sola vez. Sus benchmarks se comparan con Resilience4j 2.4.0. Algunos valores por defecto difieren y sorprenden: un retry espera de forma exponencial con jitter desde 200 ms, un rate limiter rechaza al instante y un `Error` no se reintenta ([los valores por defecto](migrate/from-resilience4j.md#config-mapping), [las diferencias](migrate/from-resilience4j.md#differences)). Consulta [Migrar desde Resilience4j](migrate/from-resilience4j.md).

### ¿De qué depende? :id=dependencies

`core` y `annotations` solo dependen del JDK, más las anotaciones de [JSpecify](https://jspecify.dev/) (`org.jspecify:jspecify`) en el caso de `core`. El procesador solo está en el processor path, y las anotaciones son `compileOnly`: nada más termina en tu class path de ejecución.

## Uso :id=using

### ¿Tengo que usar el procesador de anotaciones? :id=processor

Sí, si usas anotaciones: el procesador es obligatorio y no hay alternativa por reflexión. Si no se ejecutó, `Resilient.of` falla con [R4C-RT-003](errors.md#r4c-rt-003), cuyo mensaje muestra la dependencia que debes agregar. En las integraciones con frameworks el mismo error se informa al arrancar: [R4C-SPR-006](errors.md#r4c-spr-006) en Spring Boot, [R4C-MN-007](errors.md#r4c-mn-007) para una clase anotada en Micronaut y [R4C-QK-008](errors.md#r4c-qk-008) en Quarkus, en tiempo de build. Sin anotaciones, la API [`Pipeline`](guides/pipeline.md) no necesita procesador.

### ¿Interfaz o clase anotada? :id=style

Anota una **interfaz** cuando es tuya y la implementación puede ser cualquier cosa (un cliente HTTP, una lambda, un stub de prueba). Anota una **clase** cuando no hay interfaz, o cuando las llamadas que la clase se hace a sí misma también deben pasar por las políticas. Consulta [Clases anotadas](guides/annotated-classes.md).

### ¿Puedo cambiar el orden de las políticas? :id=order

Sí, con `@PolicyOrder` en un método, un tipo o un bundle. Por defecto es Fallback → Retry → CircuitBreaker → RateLimiter → AdaptiveLimit → Timeout → Bulkhead → método, sin importar el orden de las anotaciones, así que el breaker registra cada intento de un retry, cada intento tiene su propio timeout y un breaker abierto detiene los retries. `@PolicyOrder({TIMEOUT, RETRY})`, por ejemplo, pone un único timeout alrededor de todo el bucle del retry. El fallback siempre es la capa más exterior, y el orden queda fijo al compilar. Consulta [Cambiar el orden](policies/README.md#changing-the-order).

### ¿Por qué no se reintenta mi método cuando la implementación lo llama? :id=self-invocation

En el estilo de interfaz, las políticas viven en el wrapper generado; una llamada de la implementación a sí misma no pasa por él. Consulta [Solución de problemas](guides/troubleshooting.md#self-invocation).

### ¿Admite tipos reactivos (`Mono`, `Flux`, `Single`)? :id=reactive

El `Mono` y el `Flux` de Reactor, sí, con `resilience4cata-reactor`: cada política se aplica una vez por suscripción, con el contexto del suscriptor, y se cancela con la suscripción; en un `Flux`, el retry y el fallback solo actúan antes del primer elemento, y el timeout se reinicia con cada elemento. Consulta [Project Reactor](guides/reactor.md). Los demás tipos reactivos (`Uni` y `Multi` de Mutiny, los tipos de RxJava) todavía no están soportados: con anotaciones de resiliencia son un error de compilación, [R4C-ASY-002](errors.md#r4c-asy-002), porque las políticas solo protegerían la construcción del pipeline, no el trabajo. Convierte a un `CompletionStage`, un `Mono` o un `Flux` en la implementación. Consulta [Métodos async](guides/async.md).

### ¿Funciona con virtual threads? :id=virtual-threads

Sí. Las rutas de llamada no toman locks ni usan `synchronized`, así que no fijan un virtual thread a su carrier. Los callbacks diferidos de la propia biblioteca (retries async, timeouts async) se ejecutan en virtual threads nuevos.

Las políticas síncronas están hechas para un hilo por request: un timeout interrumpe un virtual thread bloqueado y limpia esa interrupción antes de lanzar (una interrupción que el hilo ya tenía se conserva), la espera de un bulkhead o de un rate limiter y la pausa de un retry estacionan el virtual thread y liberan su carrier, y lo que el timeout guarda de un hilo desaparece con el hilo. La suite de tests pasa miles de virtual threads por cada política que bloquea mientras una grabación de JFR comprueba que ninguno queda fijado, y ejecuta las pruebas de carga de los frameworks con los requests en virtual threads: Spring Boot con `spring.threads.virtual.enabled=true`, el executor bloqueante de Micronaut (virtual threads desde Java 21) y endpoints de Quarkus con `@RunOnVirtualThread`.

### ¿Puedo cambiar una configuración en tiempo de ejecución? :id=reload

No, por diseño. Las anotaciones, las configs con nombre y la configuración externa se resuelven una sola vez, cuando se crea cada instancia. Para reajustar en producción, cambia la configuración externa (por ejemplo `instances.<id>.*`) y reinicia. Para forzar el estado de un breaker, usa su handle: `registry.circuitBreaker(id).forceOpen()`, `disable()`, `reset()`, o el endpoint de Spring Boot o de Micronaut ([Spring Boot](guides/spring-observability.md#actuator), [Micronaut](guides/micronaut-observability.md#management)).

### ¿Cómo lo configuro desde un archivo o variables de entorno? :id=external-config

Agrega `resilience4cata-config` y construye el registry a partir de `ResilienceConfig.load()`. Las claves tienen la forma `defaults.retry.maxAttempts=5` o `R4C_DEFAULTS_RETRY_MAXATTEMPTS=5`. Consulta [Configuración](guides/configuration.md) y la [referencia de claves](reference/configuration.md).

### ¿Qué es un id de instancia? :id=instance-id

Cada método anotado obtiene sus propias instancias de políticas, con el id `<type>#<method>(<parameter types>)`, por ejemplo `com.acme.CatalogClient#price(java.lang.String,int)`. Un atributo `name` lo reemplaza, y los métodos con el mismo `name` comparten una instancia. Los ids los usan los handles, los eventos, los snapshots y las claves `instances.<id>.*`.

## Operación :id=operations

### ¿Cómo obtengo métricas? :id=metrics

Con el [módulo de Micrometer](guides/micrometer.md) (`resilience4cata-micrometer`): tres líneas de configuración te dan counters a partir de los eventos y gauges para cada circuit breaker, bulkhead y rate limiter. Para otra librería de métricas, construye lo mismo sobre [eventos y handles](guides/observability.md#diy).

### ¿Cuenta las llamadas exitosas o mide la latencia? :id=success-metrics

Solo para las instancias que elijas. Desactivado por defecto, las llamadas exitosas no publican ningún evento ni actualizan ningún contador, ya que un contador en cada llamada sería una escritura en memoria compartida en la ruta crítica. Pon `recordCalls = true` en un circuit breaker, retry o timeout para contar sus llamadas por resultado, o `recordLatency = true` para además sumar su duración, lo que lee el reloj dos veces por llamada ([coste](benchmarks.md#call-metrics)). Los módulos de Micrometer y OpenTelemetry las exportan como `r4c.<policy>.calls` y `r4c.<policy>.calls.duration` ([Micrometer](guides/micrometer.md#call-metrics)). Los intentos de un retry, por número y resultado, tienen una clave propia, `recordAttempts`, exportada como `r4c.retry.attempts` ([intentos](guides/micrometer.md#attempt-metrics)).

### ¿Cómo pruebo código que espera segundos entre retries? :id=testing

Con `resilience4cata-testkit`: un `ManualClock` hace que las pausas, las esperas y los timeouts sigan un reloj que la prueba avanza, así que las demoras de segundos no consumen tiempo real. Consulta [Pruebas](guides/testing.md).

### ¿Por qué mi timeout no detiene la llamada? :id=timeout

Un timeout síncrono interrumpe el thread de quien llama; el código que ignora las interrupciones (E/S de sockets bloqueante clásica, bucles de espera activa) se ejecuta hasta que retorna. Configura también los timeouts de E/S del propio cliente. Consulta [Solución de problemas](guides/troubleshooting.md#timeout-not-interrupting).

### ¿Qué tan rápido es? :id=performance

En AWS Graviton3, un retry cuyo primer intento tiene éxito cuesta 1.3 ns y un circuit breaker 1.9 ns por llamada, con 0 bytes asignados, frente a 22.9 ns y 90.5 ns de Resilience4j 2.4.0 ([medido sobre el código de 1.4.0](benchmarks.md#release-1-4)). Los 1.9 ns del breaker valen mientras su ventana no tiene fallos; con una llamada de cada diez fallando y cuatro threads son 239 contra 881 ns en la misma corrida ([tasas de fallos realistas](benchmarks.md#failure-rates) explica el método). Las rutas con contención cuestan cientos de nanosegundos en ambas bibliotecas, y son medias medidas solo en ARM. En un servicio HTTP cuya llamada protegida no sale del proceso, la CPU por petición con resilience4cata quedó dentro del ruido entre corridas del mismo servicio sin resiliencia en los cuatro frameworks, mientras que Resilience4j costó entre un 54 y un 103 % más, y en Spring Boot sostuvo 30 000 peticiones por segundo frente al límite del generador de carga, 46 000, para los demás ([la llamada protegida barata](benchmarks.md#http-cheap-call)). Detrás de un downstream de 2 ms, resilience4cata usó entre un 26 y un 40 % menos de CPU por petición que la integración de Resilience4j para Spring Boot; la causa más probable, que la prueba no aisló, es su `@TimeLimiter`, que corre cada llamada en su propio future. Con la API core de Resilience4j, la diferencia por llamada queda dentro del ruido entre corridas ([prueba de carga HTTP](benchmarks.md#http-load-test)). Consulta [Rendimiento](performance.md).

## Proyecto :id=project

### ¿Está listo para producción? :id=production

Cada política tiene pruebas unitarias y de extremo a extremo, las lock-free también pruebas de concurrencia (jcstress, en x86 y ARM), la asignación de memoria se controla en CI, y una prueba de resistencia semanal de dos horas ejecuta todas las políticas bajo carga, igual que otra semanal de una hora en una aplicación Spring Boot, una Micronaut y una Quarkus. La API es estable desde 1.0.0: dentro de 1.x, la API, el código generado y la configuración se mantienen compatibles, y el build lo comprueba en cada cambio. Qué se mantiene exactamente está en [Compatibilidad](reference/compatibility.md), y lo que cambia cada versión en el [Registro de cambios](changelog.md).

### ¿Qué no se admite todavía? :id=not-supported

Caché y bulkheads con pool de threads; el algoritmo Vegas y la espera (`maxWait`) en los adaptive limits; hedging sincrónico (`@Hedge` funciona en métodos async); los tipos de Mutiny y de RxJava (el `Mono` y el `Flux` de Reactor están soportados); tipos async `? super`; reconfiguración en tiempo de ejecución; módulos de integración con frameworks distintos de Spring Boot, Micronaut y Quarkus. Consulta [Decisiones de diseño](design.md) para ver qué está planeado y qué está excluido por decisión.

### ¿Qué hay en la hoja de ruta? :id=roadmap

Planificado, no prometido; los nombres y el alcance pueden cambiar:

| Funcionalidad | Nivel | Notas |
|---|---|---|
| Hedging (`@Hedge`) | hecho en 0.4.0 | métodos async y `Pipeline.executeAsync` ([Hedge](policies/hedge.md)); el hedging sincrónico, más adelante. Resilience4j tiene `resilience4j-hedge` (async, solo programático) |
| Límite de concurrencia adaptativo (`@AdaptiveLimit`) | hecho en 0.6.0 | Gradient2 y AIMD, sync y async ([Adaptive limit](policies/adaptive-limit.md)); Vegas y la espera, más adelante. Resilience4j no tiene |
| Tracing de OpenTelemetry | más adelante | las métricas están en `resilience4cata-opentelemetry` desde 0.3.0 ([guía](guides/opentelemetry.md)) |
| Archivos YAML para Java puro | más adelante | el módulo `config` lee archivos properties; Spring Boot, Micronaut y Quarkus ya leen su propio YAML. Un módulo separado, para que `core` siga sin dependencias |
| Orden de ejecución configurable (`@PolicyOrder`) | hecho en 0.10.0 | anotaciones, y un `Pipeline` con `order(...)` ([Cambiar el orden](policies/README.md#changing-the-order)) |
| Atributo `locked` (valores de la anotación que la configuración externa no puede sobrescribir) | hecho en 0.7.0 | `locked = true` en la anotación, `Pipeline.Builder.locked()` ([Bloquear una instancia](guides/configuration.md#bloquear-una-instancia)) |
| `@Cached`, Mutiny y RxJava, corrutinas de Kotlin, inyección de fallos | más adelante | |

Mientras no haya inyección de fallos, provoca los fallos en las pruebas con un stub de la interfaz o la clase protegida, y controla esperas y timeouts con el `ManualClock` de [testkit](guides/testing.md).

### ¿Dónde reporto un bug? :id=bugs

En el [issue tracker de GitHub](https://github.com/fabiangftech/resilience4cata/issues). Incluye el código `R4C-…` si lo hay, la anotación y las versiones de Java y de resilience4cata.
