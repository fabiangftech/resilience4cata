# Hoja de ruta: lo que tiene Resilience4j :id=roadmap

Lo que Resilience4j ofrece y resilience4cata no, qué decidimos para cada cosa y en qué orden se hace el trabajo. La
[página de migración](migrate/from-resilience4j.md#when) apunta aquí. También planea lo que Resilience4j no puede hacer,
porque lo decide todo en ejecución: comprobaciones sobre el conjunto de políticas de un método al compilar
([más allá de Resilience4j](#beyond)).

Cada decisión es una propuesta hasta que empieza su pull request: el dueño la confirma o la cambia ahí. Un punto
construido se marca como hecho aquí, y en el [plan](plan-1.0.md#after-10), en el pull request que lo construye, con su
número.

## Las reglas que sigue cada punto :id=rules

- **Compatible dentro de 1.x.** Solo adiciones: atributos, claves de configuración, métricas y módulos nuevos. Los
  valores por defecto no cambian, así que una aplicación se comporta igual después de actualizar hasta que activa la
  función ([compatibilidad](reference/compatibility.md)).
- **La ruta crítica queda como está cuando una función está apagada.** Sin asignación de memoria en el éxito, sin
  locks, sin lecturas de reloj que la función no necesite. Un punto que toca una política trae números de JMH de antes
  y después, con uno y cuatro threads, y pasa el control de asignación.
- **Medido, no prometido.** Ningún punto afirma un costo o una velocidad hasta que se mide
  ([benchmarks](benchmarks.md)).
- **Documentado y probado como el resto:** todos los idiomas, snippets que compilan y corren, una fila en la
  [referencia de configuración](reference/configuration.md) por cada atributo nuevo.

## Resumen :id=summary

| Resilience4j | resilience4cata hoy | Decisión |
|---|---|---|
| Decoradores de Feign (`resilience4j-feign`) | `Resilient.of` envuelve el cliente de Feign | Cubierto ([Feign](guides/http-calls.md#feign)) |
| `TimeLimiter` para cualquier future | `Pipeline` con `timeout(...)` y `executeAsync` | Cubierto ([Pipeline](guides/pipeline.md)) |
| El `initialState` de un breaker | `enabled = false`, o `forceOpen()` / `disable()` del handle al arrancar | Cubierto ([handle](policies/circuit-breaker.md#handle)) |
| Spring Boot 3 | `resilience4cata-spring-boot3` (1.3.0) | Cubierto ([Spring Boot 3](guides/spring.md#spring-boot-3)) |
| Métricas de éxito y latencia de cada llamada | No se cuentan | [Fase 1](#phase-1): opcional |
| Propagadores de contexto (`ContextPropagator`) | `ContextPropagator` en el registro (1.4.0) | Cubierto ([métodos async](guides/async.md#context)) |
| Decoradores de Retrofit y Vert.x | `Resilient.of` envuelve el cliente | Cubierto ([Retrofit](guides/http-calls.md#retrofit), [Vert.x](guides/http-calls.md#vertx)) |
| Paso automático de open a half-open | Half-open en la siguiente llamada | [Fase 2](#phase-2): opcional |
| `waitIntervalFunctionInOpenState` | Un `waitInOpen` fijo | [Fase 2](#phase-2) |
| Endpoints de eventos (`/actuator/circuitbreakerevents`, …) | Eventos solo a través de listeners | [Fase 2](#phase-2): opcional |
| Hedging de llamadas bloqueantes | Un error de compilación (`R4C-HDG-001`) | [A pedido](#on-request) |
| Un delay de hedge a partir de la latencia medida | Un `delay` fijo | [A pedido](#on-request) |
| Operadores de RxJava 2 y 3 | Error de compilación para sus tipos | [A pedido](#on-request) |
| CDI (Jakarta EE, Helidon, Open Liberty) | Solo Quarkus | [A pedido](#on-request) |
| Implementación de Spring Cloud CircuitBreaker | Ninguna | [A pedido](#on-request) |
| Bulkhead justo, `drainPermissionsOnResult`, `transitionOnResult` | Ninguno | [A pedido](#on-request) |
| Bulkhead con pool de threads | Bulkhead de semáforo sobre virtual threads | [No planeado](#not-planned) |
| Caché (`resilience4j-cache`) | Ninguna | [No planeado](#not-planned) |
| Cambiar la configuración en tiempo de ejecución | Se resuelve una sola vez | [No planeado](#not-planned) |
| Corrutinas de Kotlin y `Flow` | Ninguno | [No planeado](#not-planned) |
| AspectJ, Java anterior a 21 | Ninguno | [No planeado](#not-planned) |

Fuera de Resilience4j:

| Función | Decisión |
|---|---|
| Un manifiesto de cada método protegido, escrito al compilar | [Fase 2](#manifest) |
| Presupuestos de tiempo comprobados al compilar y al arrancar | [Fase 2](#time-budgets) |
| Un deadline que pasa a las llamadas protegidas anidadas | [Fase 3](#deadlines) |

## Fase 1: lo que primero echa de menos quien migra (1.4.0) :id=phase-1

### Métricas de llamadas y de latencia, opcionales :id=call-metrics

Resilience4j cuenta cada llamada según su resultado y la cronometra; los dashboards construidos sobre él necesitan esas
series. resilience4cata cuenta solo lo que sale mal, porque un contador en cada llamada es una escritura en memoria
compartida en la ruta crítica ([por qué](faq.md#success-metrics)).

- **Qué:** una opción por instancia (una clave de configuración, y un switch de Micrometer y de OpenTelemetry) que
  cuenta las llamadas según su resultado (éxito, fallo, rechazo) y registra su duración.
- **Cómo:** apagada por defecto, cuesta una rama sobre un campo `final`. Encendida, los éxitos van a un contador por
  franjas por instancia, y el reloj se lee una vez al inicio y otra al final, solo en las instancias que cronometran
  llamadas.
- **Hecho cuando:** JMH con y sin ella, uno y cuatro threads, antes y después; el control de asignación sin cambios con
  ella apagada; líneas nuevas en `contract/metrics.txt`; las preguntas frecuentes y la página de migración dicen cómo
  encenderla.

### Contexto para los inicios asíncronos :id=context

**Hecho** en #204, #205 y #207, para la 1.4.0: [métodos async](guides/async.md#context).

Los retries async con espera, los hedges, las esperas del rate limiter y las llamadas encoladas del bulkhead empiezan
en un virtual thread nuevo, sin los `ThreadLocal` ni el MDC de quien llama ([métodos async](guides/async.md)).
Resilience4j tiene `ContextPropagator` para su bulkhead con pool de threads y su hedge.

- **Qué:** un propagador registrado en el builder del registry: captura un valor en el thread de quien llama, lo
  restaura alrededor del intento en el thread nuevo y lo limpia después.
- **Cómo:** en `core`, sin dependencias. Sin propagador no se captura nada, así que el costo es una comprobación. Un
  puente en `micrometer` hacia la biblioteca context-propagation de Micrometer llevaría el MDC, el tracing y todo lo
  demás que esa biblioteca conoce, sin un propagador por valor.
- **Hecho cuando:** tests deterministas para cada camino que arranca un virtual thread (retry, hedge, rate limiter,
  bulkhead), incluida una llamada cancelada, y una sección en la guía con un ejemplo de MDC.

### Retrofit y Vert.x :id=retrofit-vertx

**Hecho** en #208: [Retrofit](guides/http-calls.md#retrofit) y [Vert.x](guides/http-calls.md#vertx), cada uno con un tipo de retorno que no funciona y por qué.

Los dos son clientes de interfaz o tipos de future que la integración actual quizá ya cubra, como pasó con Feign en el
PR #199.

- **Retrofit:** envolver con `Resilient.of` un cliente cuyos métodos devuelven `CompletableFuture`. Un método que
  devuelve el `Call` de Retrofit quedaría protegido solo mientras construye el `Call`, así que la guía tiene que decir
  qué tipos de retorno funcionan.
- **Vert.x:** un `Future` se convierte con `toCompletionStage()`; comprobar las políticas sobre él, y si el event loop
  necesita algo.
- **Hecho cuando:** tests en `examples` contra un servidor HTTP real, y una sección en la
  [guía de llamadas HTTP](guides/http-calls.md) para cada uno, o una razón escrita de por qué uno no funciona.

## Fase 2: el breaker y los endpoints (1.5.0) :id=phase-2

### Paso automático a half-open :id=auto-half-open

Hoy la primera llamada después de `waitInOpen` pasa un breaker abierto a half-open, y un snapshot tomado antes de esa
llamada dice `OPEN` ([comportamiento](migrate/from-resilience4j.md#half-open)). Los dashboards y los health checks
muestran entonces un breaker abierto mucho después de que podría haberse recuperado.

- **Qué:** un atributo, apagado por defecto, que pasa el breaker a half-open cuando termina `waitInOpen`, sin ninguna
  llamada.
- **Cómo:** una tarea en el timer que la biblioteca ya tiene por cada paso a open, no una por llamada; la transición
  sigue siendo el mismo compare-and-set de hoy, así que el timer y una llamada no pueden ganar los dos.
- **Hecho cuando:** la carrera entre el timer y una llamada está probada de forma determinista y con jcstress, y un
  breaker abierto que se recolecta no deja ninguna tarea en el timer.

### Espera creciente en el estado abierto :id=open-backoff

Resilience4j puede alargar el estado abierto cada vez que el breaker vuelve a abrirse
(`waitIntervalFunctionInOpenState`).

- **Qué:** `waitInOpenMultiplier` y `maxWaitInOpen`, como el `multiplier` y el `maxDelay` del retry. La espera vuelve
  a `waitInOpen` cuando el breaker se cierra.
- **Hecho cuando:** tests de modelo sobre una secuencia de aperturas, y los atributos nuevos en la referencia de
  configuración.

### Endpoints con el historial de eventos :id=event-endpoints

Los endpoints de Actuator de Resilience4j listan los eventos recientes (`/actuator/circuitbreakerevents`,
`retryevents`, …).

- **Qué:** un buffer opcional con los últimos eventos de cada instancia, acotado, que muestran los endpoints de Spring
  Boot, Micronaut y Quarkus que ya listan las instancias.
- **Cómo:** el buffer es un listener: los eventos se crean solo cuando alguien escucha, así que esta opción es lo único
  que los hace asignar memoria. Apagado por defecto.
- **Hecho cuando:** los archivos de contrato de los endpoints tienen las rutas nuevas, y las guías dicen cuánto cuesta
  encenderlo.

## Más allá de Resilience4j :id=beyond

El procesador de anotaciones ve todas las políticas de un método, su orden y sus valores antes de que el código se
ejecute. Resilience4j configura cada política por separado, en ejecución, así que no puede sumarlas. Estos puntos
aprovechan eso.

### Un manifiesto de los métodos protegidos (fase 2, 1.5.0) :id=manifest

- **Qué:** el procesador escribe un recurso JSON por cada tipo protegido: cada método, sus políticas en su orden y los
  valores de los atributos de las anotaciones.
- **Por qué:** un pull request que sube un reintento de 3 intentos a 5 aparece en un archivo que se puede revisar, sin
  leer el código generado; las herramientas y los endpoints pueden listar las políticas sin ejecutar la aplicación.
- **Cómo:** lo escribe el procesador junto a las clases generadas, así que no cuesta nada en ejecución. Su formato
  entra en el [contrato](reference/compatibility.md): dentro de 1.x solo se añaden campos.
- **Hecho cuando:** los tests del procesador comparan el manifiesto de cada combinación de anotaciones, y una sección
  de una guía lo muestra.

### Presupuestos de tiempo (fase 2, 1.5.0) :id=time-budgets

Un reintento de 4 intentos con un timeout de 2 segundos y backoff exponencial puede tardar mucho más de lo que espera
quien llama, y nada lo dice hasta producción. Los valores de las políticas bastan para calcular lo máximo que puede
tardar una llamada.

- **Qué:** el procesador calcula el peor caso de cada método a partir de sus políticas: los intentos, las esperas de
  backoff más largas (limitadas por `maxDelay` y `maxDuration`), los hedges, las esperas del rate limiter y del
  bulkhead, y el timeout de cada intento. Un método sin timeout no tiene cota, y eso es lo que informa la
  comprobación. Una anotación (por ejemplo `@Budget("3s")`) en un método, o en su tipo, declara cuánto puede tardar
  una llamada; un peor caso por encima es un error de compilación con su propio código `R4C-`, que muestra la suma
  término a término.
- **Al arrancar:** la configuración externa puede cambiar los valores, así que la misma suma se comprueba al crear la
  instancia, con un error `R4C-CFG`.
- **Cómo:** el procesador y el runtime comparten la aritmética; no se añade nada a una llamada. El manifiesto lleva
  el peor caso de cada método.
- **Hecho cuando:** la suma se prueba contra los tests de modelo de las políticas (una ejecución con `ManualClock`
  nunca la supera), con un test de fuzzing sobre combinaciones de atributos, una sección en [errores](errors.md) para
  cada código nuevo, y el atributo en la referencia de configuración.

### Deadlines entre llamadas (fase 3, 1.6.0) :id=deadlines

Hoy un método protegido que llama a otro le da todo su propio presupuesto.

- **Qué:** una llamada con presupuesto inicia un deadline, y una llamada protegida dentro de ella recibe solo lo que
  queda: un reintento no empieza un intento que no puede terminar a tiempo, y un timeout toma el menor entre su valor
  y el tiempo que queda.
- **Cómo:** se transporta como el [contexto de los inicios asíncronos](#context), así que los intentos asíncronos lo
  conservan. Lee el reloj en las llamadas que tienen deadline, así que hay que medirlo en la ruta crítica antes y
  después, y no cuesta nada sin uno.
- **Hecho cuando:** tests deterministas de llamadas anidadas, síncronas y asíncronas, con un `ManualClock`, números de
  JMH con y sin deadline, y una guía que muestra cómo pasar un deadline que llega en una cabecera de la petición.

## A pedido :id=on-request

Se construyen cuando un usuario pide uno con un caso de uso, porque cada uno añade API o un módulo que mantener durante
toda la línea 1.x.

- **Hedging de llamadas bloqueantes.** Los intentos 2 y siguientes necesitan un thread propio y una forma de dejar de
  esperar a los perdedores; hoy un método síncrono con `@Hedge` es [`R4C-HDG-001`](errors.md#r4c-hdg-001).
- **Un delay de hedge a partir de la latencia medida**, como un percentil de las llamadas recientes. Primero necesita
  la medición de tiempos de las [métricas de llamadas](#call-metrics).
- **RxJava 3**, como un módulo `resilience4cata-rxjava3` construido como `resilience4cata-reactor`. RxJava 2 ya no se
  mantiene.
- **CDI**, como una extensión portable para runtimes de Jakarta EE. Quarkus está cubierto por su propia extensión de
  tiempo de build.
- **Una implementación de Spring Cloud CircuitBreaker**, para que el código escrito contra el `CircuitBreakerFactory`
  de Spring Cloud (y el switch de circuit breaker de Spring Cloud OpenFeign) use el breaker de resilience4cata. Hoy ese
  switch debe quedar apagado ([OpenFeign](guides/spring.md#openfeign)).
- **Opciones pequeñas de las políticas:** una espera justa en el bulkhead para quienes llaman de forma síncrona,
  `drainPermissionsOnResult` en el rate limiter, un resultado que pasa el breaker a un estado (`transitionOnResult`).

## No planeado :id=not-planned

- **Cambiar la configuración en tiempo de ejecución.** La configuración se resuelve una sola vez y se guarda en campos
  `final` en la ruta crítica; un cambio requiere reiniciar ([diseño](design.md)).
- **Bulkhead con pool de threads.** Su trabajo es acotar los threads de plataforma que ocupa el trabajo bloqueante.
  Aquí el trabajo asíncrono empieza en virtual threads, y `@Bulkhead` en un método que devuelve un `CompletableFuture`
  acota las llamadas y encola el resto ([bulkhead async](policies/bulkhead.md#async)). El trabajo que tiene que correr
  en un pool propio se puede seguir enviando a ese executor dentro del método protegido.
- **Caché.** La caché es un asunto aparte con bibliotecas maduras (Caffeine, JCache, las cachés de los frameworks);
  pon la caché delante de la llamada protegida.
- **Corrutinas de Kotlin y `Flow`.** El procesador de anotaciones es un procesador de Java, al que el código Kotlin
  llega solo a través de kapt, y el build no tiene Kotlin por regla. El código Kotlin puede usar interfaces envueltas y
  `Pipeline` para llamadas que no suspenden.
- **AspectJ y Java anterior a 21.** La biblioteca existe para prescindir del weaving, y sus políticas asíncronas
  arrancan virtual threads.
