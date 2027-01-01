# Benchmarks

> Solo resultados medidos. Cada número de esta página viene de una corrida en este repositorio; lo demás es una hipótesis y va en los documentos de investigación.

## Retry, un solo thread (2026-10-23)

`./gradlew :benchmark:jmh -Pjmh="RetryBenchmark -prof gc"` — código: `benchmark/src/main/java/dev/resilience4cata/benchmark/RetryBenchmark.java`.

**Configuración:** JMH 1.37, JDK 21.0.10, notebook Apple M1, 3 forks × 5 × 1 s de warmup × 5 × 1 s de medición, `-Xms1g -Xmx1g`. Ambas librerías: 3 intentos, espera cero, sin jitter, se reintenta toda excepción, sin listeners de eventos. El fallo es una excepción preasignada y sin stack trace, así que ninguna librería paga por crearla.

| Escenario | Base (sin librería) | resilience4cata 0.1.0-SNAPSHOT | Resilience4j 2.4.0 |
|---|---:|---:|---:|
| El primer intento funciona | 1,14 ± 0,13 ns | **1,55 ± 0,08 ns**, 0 B/op | 12,61 ± 0,10 ns, 0 B/op |
| Falla una vez y después funciona | 3,03 ± 1,43 ns | **7,50 ± 0,75 ns**, 0 B/op | 411,6 ± 15,1 ns, 16 B/op |
| Igual, Resilience4j sin su `Thread.sleep(0)` | — | — | 38,8 ± 3,6 ns, 16 B/op |

**Overhead sobre la base:**
- Camino exitoso: unos **0,4 ns** para resilience4cata contra **11,5 ns** para Resilience4j.
- Un reintento: unos **4,5 ns** contra **36 ns** de la maquinaria de retry de Resilience4j sola, o **409 ns** con el comportamiento por defecto de Resilience4j.

**Cómo leer estos números:**
- Resilience4j 2.4.0 llama a `Thread.sleep` entre intentos aunque la espera sea cero (verificado en su bytecode). Eso explica la mayor parte de los 411 ns. La variante `NoSleep` lo quita con el propio `RetryImpl.setSleepFunction` de Resilience4j, para aislar el costo del resto.
- Es el mejor caso para Resilience4j: un solo supplier decorado, así el JIT ve un único tipo en cada llamada y el escape analysis elimina sus objetos por llamada en el camino exitoso. Las aplicaciones reales decoran muchos métodos. La investigación predice diferencias mayores con un perfil de JIT contaminado ([03 §7.4](research/03-performance-internals.md)); ese escenario todavía no está medido.
- Solo un thread. El retry no tiene estado mutable compartido, así que no se espera que la contención importe; sí importará para el circuit breaker y el rate limiter.
- Una notebook, un JDK. Pendiente: JDK 25, x86-64, perfil contaminado.

## Retry, cuatro servicios (2026-10-23)

`./gradlew :benchmark:jmh -Pjmh="MultiTypeRetryBenchmark -prof gc"` — código: `benchmark/src/main/java/dev/resilience4cata/benchmark/MultiTypeRetryBenchmark.java`.

Misma configuración que arriba, pero con cuatro servicios sin relación entre sí (interfaz propia, clase de implementación propia), cada uno llamado desde su propio punto del código, como en una aplicación real. **Una operación llama a los cuatro servicios**; las filas "por llamada" dividen por cuatro.

| Escenario | Base | resilience4cata | Resilience4j 2.4.0 | Resilience4j, sin `Thread.sleep(0)` |
|---|---:|---:|---:|---:|
| El primer intento funciona, por op | 1,87 ± 0,03 ns | **4,39 ± 0,11 ns**, 0 B | 87,1 ± 4,0 ns, 320 B | — |
| ↳ overhead por llamada | — | **0,6 ns**, 0 B | 21,3 ns, 80 B | — |
| Falla una vez y después funciona, por op | 3,57 ± 0,09 ns | **41,1 ± 0,9 ns**, 0 B | 2794 ± 128 ns, 64 B | 1094 ± 13 ns, 64 B |
| ↳ overhead por llamada | — | **9,4 ns**, 0 B | 698 ns, 16 B | 273 ns, 16 B |

**Qué cambió respecto de la corrida con un solo servicio:**
- **Resilience4j empieza a asignar memoria en el camino exitoso: 80 B por llamada**, donde con un solo servicio marcaba 0 B. Los cuatro suppliers decorados pasan por el mismo `supplier.get()` dentro de `Retry.decorateSupplier`. El JIT ya no puede hacer inlining a través de esa llamada, así que el escape analysis deja de eliminar los objetos que Resilience4j crea en cada llamada. Es el efecto que predecía [03 §7.4](research/03-performance-internals.md), ahora medido.
- **resilience4cata sigue en 0 B** y su overhead en el camino exitoso casi no cambia (de 0,4 a 0,6 ns por llamada): cada clase generada tiene su propia llamada, con un solo tipo de receptor.
- Su camino de reintento pasa de 4,5 a 9,4 ns por llamada. El de Resilience4j pasa de 36 a 273 ns por llamada sin el sleep: un fallo que atraviesa llamadas que el JIT no pudo inlinear es mucho más caro de desenrollar.

Pendiente: JDK 25, x86-64, más de un thread.

## Circuit breaker, 1 y 4 threads (2026-10-23)

`./gradlew :benchmark:jmh -Pjmh="CircuitBreakerBenchmark -t 4 -prof gc"` — código: `benchmark/src/main/java/dev/resilience4cata/benchmark/CircuitBreakerBenchmark.java`.

Misma máquina y configuración de JMH que arriba. Ambas librerías: ventana por cantidad de 100 llamadas, evaluada después de 100 llamadas, abre con 50% de fallos, sin listeners de eventos. Todos los threads comparten **un** breaker. Resilience4j se mide con sus dos estrategias de ventana: `SYNCHRONIZED` (la de por defecto) y `LOCK_FREE`. En el escenario mixto falla una de cada diez llamadas, así el breaker sigue cerrado mientras su ventana registra fallos. Diferencia en los valores por defecto: Resilience4j siempre mide el tiempo de las llamadas para detectar llamadas lentas; resilience4cata no lo hace salvo que se configure `slowCallDuration`.

| Escenario | Threads | Base | resilience4cata | R4j `SYNCHRONIZED` | R4j `LOCK_FREE` |
|---|---:|---:|---:|---:|---:|
| Todas funcionan | 1 | 1,10 ns | **2,03 ± 0,03 ns**, 0 B | 66,4 ± 1,7 ns, 16 B | 124 ± 16 ns, 224 B |
| Falla una de cada diez | 1 | 1,91 ns | **11,4 ± 0,3 ns**, 0 B | 95,0 ± 4,6 ns, 7 B | 135 ± 7 ns, 243 B |
| Todas funcionan | 4 | 1,44 ns | **3,16 ± 0,08 ns**, 0 B | 477 ± 41 ns, 1 B | 1074 ± 96 ns, 776 B |
| Falla una de cada diez | 4 | 2,82 ns | **202 ± 21 ns**, 0 B | 601 ± 13 ns, 1 B | 1103 ± 64 ns, 768 B |

(Tiempos por llamada; B son bytes asignados por llamada.)

**Overhead sobre la base:** unos **0,9 ns** por llamada exitosa con un thread (Resilience4j: 65 ns) y **1,7 ns** con cuatro threads compartiendo el breaker (Resilience4j: 476 ns).

**Cómo se llegó a ese camino exitoso.** La primera versión que funcionaba costaba 9,5 ns con un thread y 244 ns con cuatro. Cada paso se midió:

| Cambio | 1 thread, éxito | 4 threads, éxito | 4 threads, mixto |
|---|---:|---:|---:|
| Primera versión: contadores atómicos en objetos separados, lecturas acquire | 9,5 ns | 244 ns | 500 ns |
| No escribir cuando la ventana solo tiene éxitos rápidos | 9,5 ns | 10,2 ns | 259 ns |
| Lecturas opaque en vez de acquire (seguro: todo lo que se alcanza es `final`) | 5,7 ns | — | — |
| Contadores como campos de la ventana, sin saltos de punteros | 4,9 ns | — | — |
| Campo `quiet`: una sola lectura por llamada mientras está sano | 2,0 ns | 3,1 ns | 317–351 ns ⚠ |
| Escribir `quiet` solo cuando cambia; cursor en su propio objeto; sin contador `completed` mientras está cerrado | 2,0 ns | 3,2 ns | 202–230 ns |

- **Con contención, lo que domina son las escrituras compartidas, no los locks.** Escribir una línea de caché que otros núcleos leen cuesta más de lo que ahorra un diseño sin locks. La mayor ganancia vino de no escribir nada cuando nada cambia.
- **En ARM, las lecturas acquire no son gratis.** Cada una se compiló a `ldar`; cinco por llamada costaban unos 4 ns.
- **Cada cambio se verificó en los cuatro escenarios.** Dos de ellos empeoraron el caso mixto con cuatro threads antes de corregirse (fila ⚠): poner el cursor junto a los contadores, y reescribir `quiet` en cada fallo. Ambos ponían escrituras por llamada en una línea que todas las llamadas leen.
- **El caso mixto con cuatro threads sigue siendo el cuello de botella** (unos 200 ns): cada llamada avanza un cursor compartido para que la ventana guarde exactamente las últimas 100 llamadas. Relajar esa semántica (por ejemplo con ventanas por franjas) podría eliminarlo; es una decisión de diseño, no está hecha.
- La estrategia `LOCK_FREE` de Resilience4j es más lenta que su opción por defecto en todos estos escenarios y asigna entre 200 y 800 B por llamada.
- Una notebook (Apple M1: 4 núcleos de rendimiento + 4 de eficiencia), JDK 21. Pendiente: JDK 25, x86-64, 8 o más threads.

## Circuit breaker, ventana por tiempo (2026-10-23)

Misma clase de benchmark (métodos `*Time*`): ventana de 10 segundos, evaluada después de 100 llamadas, umbral de 50%; Resilience4j `TIME_BASED` con su estrategia por defecto `SYNCHRONIZED`.

| Escenario | Threads | resilience4cata | Resilience4j 2.4.0 |
|---|---:|---:|---:|
| Todas funcionan | 1 | **46,6 ± 0,3 ns**, 0 B | 111,4 ± 0,5 ns, 0 B |
| Falla una de cada diez | 1 | **69 ± 19 ns**, 0 B | 135,3 ± 0,8 ns, 0 B |
| Todas funcionan | 4 | **164 ± 28 ns**, 0 B | 703 ± 52 ns, 41 B |
| Falla una de cada diez | 4 | **191 ± 11 ns**, 0 B | 744 ± 53 ns, 41 B |

**El reloj domina.** Una ventana por tiempo tiene que leer el reloj en cada llamada, y en esta máquina `System.nanoTime()` cuesta por sí solo **21 ns con un thread y 163 ns con cuatro** (medido aparte). En macOS, HotSpot mantiene `nanoTime` monótono entre threads con un compare-and-set sobre un valor global, así que las llamadas concurrentes compiten por él; en Linux es una llamada vDSO sin estado compartido. Sin el reloj, la ventana por tiempo de resilience4cata cuesta unos 25 ns con un thread y unos pocos nanosegundos con cuatro. Todos los contadores están repartidos (`LongAdder`) para que los éxitos no compitan; la única asignación es un bucket por segundo.

Dos consecuencias:
- La ventana por cantidad, que no lee el reloj salvo que se configure `slowCallDuration`, es mucho más barata cuando sirven las dos. Es la opción por defecto.
- Un reloj aproximado en caché (actualizado por un thread de fondo cada milisegundo) eliminaría la mayor parte de este costo. No está hecho: implica un thread daemon por JVM y resolución de milisegundos.

## Timeout, 1 y 4 threads (2026-10-23)

`./gradlew :benchmark:jmh -Pjmh="TimeoutBenchmark -t 4 -prof gc"` — código: `benchmark/src/main/java/dev/resilience4cata/benchmark/TimeoutBenchmark.java`.

Llamadas que terminan a tiempo (trabajo trivial, timeout de 1 s). resilience4cata ejecuta la llamada en el thread del llamador y un watchdog compartido la interrumpiría si se atrasara. El `TimeLimiter` de Resilience4j necesita un `Future`, así que una llamada bloqueante tiene que pasarse a otro thread: así se usa con código síncrono, y eso es lo que se mide (un pool fijo de 4 platform threads).

| Threads | Base | resilience4cata | Resilience4j 2.4.0 (`TimeLimiter` + executor) |
|---:|---:|---:|---:|
| 1 | 1,10 ns | **15,6 ± 0,1 ns**, 0 B | 9 225 ± 1 353 ns, 189 B |
| 4 | 1,44 ns | **20,2 ± 2,4 ns**, 0 B | 19 194 ± 3 763 ns, 160 B |

- Unos **14,5 ns de overhead por llamada**, unas 600 veces menos que pasar la llamada a otro thread. Sin leer el reloj y sin escrituras compartidas por llamada: cada thread escribe solo en su propio scope reutilizable.
- Es más de lo que cuestan las otras políticas (retry 0,4 ns, circuit breaker 0,9 ns). Candidatos probables, todavía sin investigar: la búsqueda en el `ThreadLocal` de los scopes del thread y el compare-and-set al terminar la llamada.
- El precio de no leer el reloj es la precisión: el watchdog revisa cada `timeout / 16` del timeout más corto en uso (entre 1 y 50 ms) e interrumpe una llamada entre su timeout y unos dos ticks después, nunca antes.

## Bulkhead, 1 y 4 threads (2026-10-23)

`./gradlew :benchmark:jmh -Pjmh="BulkheadBenchmark -t 4 -prof gc"` — código: `benchmark/src/main/java/dev/resilience4cata/benchmark/BulkheadBenchmark.java`.

Todos los threads comparten un bulkhead. *Libre*: un límite de 1000 que nunca se alcanza, sin espera. *Modo con espera*: el mismo límite con `maxWait = 100ms`, así resilience4cata usa su modo `Semaphore`. *Lleno*: un límite de 1 ocupado por el setup, así se rechazan todas las llamadas. Resilience4j: `SemaphoreBulkhead`, mismos límites, stack traces desactivados en su excepción de rechazo.

| Escenario | Threads | resilience4cata | Resilience4j 2.4.0 |
|---|---:|---:|---:|
| Libre | 1 | **9,3 ± 0,2 ns**, 0 B | 22,9 ± 0,1 ns, 0 B |
| Libre | 4 | **324 ± 15 ns**, 0 B | 445 ± 4 ns, 0 B |
| Modo con espera, libre | 1 | 23,2 ± 0,3 ns, 0 B | 23,4 ± 1,2 ns, 0 B |
| Modo con espera, libre | 4 | 447 ± 6 ns, 0 B | 451 ± 12 ns, 0 B |
| Lleno (se rechaza todo) | 1 | **2,4 ± 0,6 ns**, 0 B | 143 ± 11 ns, 464 B |
| Lleno (se rechaza todo) | 4 | **3,3 ± 0,4 ns**, 0 B | 267 ± 41 ns, 464 B |

- **Los rechazos son entre 60 y 80 veces más baratos**: un bulkhead lleno solo lee su contador (sin escribir, así que sin contención) y lanza una excepción preasignada. Con sobrecarga, que es cuando un bulkhead importa, eso evita que el camino de rechazo se vuelva un cuello de botella.
- **Con espacio libre: 9,3 ns contra 22,9 ns con un thread.** La primera versión medía 23,2 ns, igual que Resilience4j: usaba atómicos con barrera completa (volatile). Tomar un slot solo necesita semántica *acquire* y liberarlo *release*, igual que un lock; en ARM eso convierte `casal`/`ldaddal` en instrucciones más baratas y lo bajó a 9,3 ns (de 421 a 324 ns con cuatro threads).
- **Con cuatro threads, ambas librerías pagan la contención** (300–450 ns): un límite global exacto necesita un contador compartido que se escribe dos veces por llamada. Repartir el límite en franjas podría reducirla, a cambio de un límite que solo se respeta por franja; no está hecho.
- El modo con espera usa el `Semaphore` del JDK, como Resilience4j, así que cuesta lo mismo.
- El mismo cambio a un orden más débil podría aplicarse al compare-and-set de fin de llamada del timeout y a las actualizaciones de la ventana del circuit breaker; todavía no se midió.

## Rate limiter, 1 y 4 threads (2026-10-24)

`./gradlew :benchmark:jmh -Pjmh="RateLimiterBenchmark -t 4 -prof gc"` — fuente: `benchmark/src/main/java/dev/resilience4cata/benchmark/RateLimiterBenchmark.java`.

Todos los threads comparten un limiter, y ninguna de las dos librerías espera un permiso. *Free*: mil millones de permisos por segundo, que nunca se alcanzan, así que pasan todas las llamadas. *Exhausted*: un permiso por hora, que toma el setup, así que todas las llamadas se rechazan. Resilience4j: su `AtomicRateLimiter` por defecto, con los mismos límites y sin stack trace en su excepción de rechazo. Las dos librerías leen `System.nanoTime()` una vez por llamada.

| Escenario | Threads | resilience4cata | Resilience4j 2.4.0 |
|---|---:|---:|---:|
| Free | 1 | **25,3 ± 0,4 ns**, 0 B | 57,5 ± 5,2 ns, 40 B |
| Free | 4 | **131 ± 1 ns**, 0 B | 206 ± 7 ns, 40 B |
| Exhausted (todo rechazado) | 1 | **22,9 ± 0,1 ns**, 0 B | 243 ± 12 ns, 560 B |
| Exhausted (todo rechazado) | 4 | **164 ± 1 ns**, 0 B | 1763 ± 60 ns, 524 B |

- **Casi todo el costo de resilience4cata es el reloj.** `System.nanoTime()` cuesta 21 ns con un thread y 163 ns con cuatro en esta máquina (ver la sección de la ventana por tiempo); el limiter agrega unos 2–4 ns con un thread. Un rechazo solo lee, así que con cuatro threads un limiter agotado cuesta exactamente lo que cuesta el reloj con contención. En Linux, donde `nanoTime` no tiene estado compartido, estos números deberían ser mucho menores; todavía no está medido.
- **Los rechazos son 10 veces más baratos y no asignan memoria**; Resilience4j crea un `State` nuevo por intento y ~520 B por llamada rechazada.
- **Contención: la primera versión perdía con cuatro threads, 658 ns contra 214 ns.** Cada llamada admitida escribe el único `tat` compartido, y quien perdía el compare-and-set reintentaba de inmediato, así que la línea de caché rebotaba entre núcleos. Cambiar la operación atómica (fuerte, débil, acquire) no cambió nada; esperar activamente con `onSpinWait` (una vez o con retroceso exponencial) y `Thread.yield()` casi no ayudó (565–665 ns y 414 ns). Estacionar el thread 1 ns después de perder el compare-and-set, como hace Resilience4j, lo bajó a **131 ns** (351 ns contra 523 ns de Resilience4j con ocho threads). El costo pasa a la llamada que perdió la carrera: en Linux, el estacionamiento más corto de un thread de plataforma dura unos 50 µs por el *timer slack*. Solo ocurre cuando las llamadas admitidas llegan más rápido de lo que la línea de caché puede moverse entre núcleos, muy por encima de cualquier tasa con la que normalmente se configura un limiter.

## Métodos async, 1 thread (2026-10-24)

`./gradlew :benchmark:jmh -Pjmh="AsyncBenchmark -prof gc"` — fuente: `benchmark/src/main/java/dev/resilience4cata/benchmark/AsyncBenchmark.java`.

Solo el camino exitoso: el delegado devuelve un `CompletableFuture` ya completado, y cada benchmark devuelve el stage que recibe el llamador. Resilience4j usa sus variantes `decorateCompletionStage` con la misma configuración; su retry y su time limiter reciben un `ScheduledExecutorService` de un thread. *Stack* anida retry, circuit breaker, timeout y bulkhead en el mismo orden en las dos librerías. Las filas de circuit breaker, rate limiter, timeout y stack se repitieron con 6 forks porque la primera corrida tuvo mucho ruido (±137 ns en el breaker de resilience4cata).

| Política | resilience4cata | Resilience4j 2.4.0 |
|---|---:|---:|
| Circuit breaker | **18,8 ± 0,5 ns**, 48 B | 85,8 ± 3,7 ns, 71 B |
| Retry | **19,3 ± 1,6 ns**, 48 B | 28,7 ± 1,4 ns, 48 B |
| Bulkhead | **28,1 ± 0,8 ns**, 48 B | 33,1 ± 9,5 ns, 48 B |
| Rate limiter | **48,0 ± 1,6 ns**, 48 B | 63,6 ± 1,3 ns, 88 B |
| Timeout | **213 ± 19 ns**, 200 B | 3551 ± 1772 ns, 184 B |
| Stack (retry, breaker, timeout, bulkhead) | **344 ± 21 ns**, 362 B | 3600 ± 2205 ns, 352 B |

- **La asignación de memoria es más o menos la misma que la de Resilience4j**: cada capa devuelve un future nuevo (48 B). Async no puede ser libre de asignaciones; el camino sincrónico no cambió con este trabajo.
- **El timeout domina en las dos librerías.** Cada llamada programa una tarea en un `ScheduledThreadPoolExecutor` y la cancela cuando el stage termina: un lock más una inserción y un borrado en un heap. resilience4cata saca las tareas canceladas de inmediato (`setRemoveOnCancelPolicy`). Los números de Resilience4j varían mucho entre forks (1,8–5,3 µs); no lo investigué. Un timer sin lock, como el watchdog sincrónico, debería bajar los 213 ns de resilience4cata; todavía no está hecho.
- La fila del rate limiter incluye un `System.nanoTime()` (≈21 ns, ver arriba); el breaker no lee el reloj salvo que se configure `slowCallDuration`.

## Timer nuevo y espera async del bulkhead (2026-10-24)

Misma máquina y configuración. Se corrió después de integrar el trabajo en paralelo sobre el timer async (`TimeoutTimer`), el protocolo del timeout sincrónico y la espera async del bulkhead, un benchmark a la vez con la máquina libre.

**Timeout async.** `*TimeoutPending` devuelve un future todavía pendiente, que el benchmark completa justo después de la llamada, así se miden la programación y la cancelación del timer; `baselinePending` es lo mismo sin ninguna librería (14,5 ns, 24 B). Ahí Resilience4j recibe un scheduler con remove-on-cancel. `*Timeout` devuelve un future ya completado: resilience4cata lo reconoce y no usa el timer (no puede vencer).

| Escenario | Threads | resilience4cata | Resilience4j 2.4.0 |
|---|---:|---:|---:|
| Stage pendiente | 1 | **127 ± 10 ns**, 192 B | 257 ± 11 ns, 234 B |
| Stage pendiente | 4 | **510 ± 35 ns**, 192 B | 928 ± 60 ns, 234 B |
| Stage completado | 1 | **7,1 ± 0,2 ns**, 24 B (antes 213 ns) | 3795 ± 3163 ns, 181 B |
| Stage completado | 4 | **11,2 ± 0,6 ns**, 24 B | 3173 ± 1003 ns, 180 B |

- El timer sin lock cuesta la mitad que el scheduler de Resilience4j en una llamada async con timeout, incluso dándole a Resilience4j remove-on-cancel. Con cuatro threads las dos librerías pagan estado compartido: las franjas de buzones por thread de resilience4cata y la completación del future del resultado.
- Cambio de comportamiento: los timeouts async ahora funcionan por ticks como los sincrónicos (nunca antes de tiempo, como mucho unos dos ticks tarde, tick = timeout async más corto / 16, entre 1 y 50 ms), mientras que el `ScheduledThreadPoolExecutor` tenía precisión de menos de un milisegundo.

**Timeout sincrónico** (`TimeoutBenchmark`), después de sacar una búsqueda de ThreadLocal por llamada y usar un CAS acquire al terminar la llamada:

| Threads | Antes | Después | Resilience4j 2.4.0 |
|---:|---:|---:|---:|
| 1 | 15,6 ns | **13,1 ± 0,1 ns** | 9039 ± 439 ns |
| 4 | 20,2 ns | **15,9 ± 0,7 ns** | 18423 ± 771 ns |

El costo sobre la línea base baja de unos 14,5 a 12 ns con un thread. Un CAS solo release sería todavía más barato, pero permite una interrupción antes de tiempo (ver el comentario en `TimeoutPolicy.end`), así que no se usa.

**Bulkhead, camino sincrónico después de la cola de espera async** (`BulkheadBenchmark`): `exit()` con `maxWait > 0` hace ahora una lectura volatile más, para ver si hay llamadas async en cola. Sin costo medible: *Waiting* 23,1 ± 0,05 ns (antes 23,2) con un thread y 442 ± 3 ns (antes 447) con cuatro; *Free* 9,2 ns y *Full* 2,2 ns, sin cambios.

## Corridas en paralelo en AWS (`infra/`)

`infra/bench.sh <rev-base> <rev-nueva> [regex-de-inclusión]` corre todos los benchmarks en máquinas EC2 temporales, en paralelo, y compara dos revisiones de git. Una corrida completa (150 unidades de benchmark por cantidad de threads, 283 ejecuciones de JMH) tarda unos 20 minutos de punta a punta, en lugar de unas 3 horas en una sola máquina, y cuesta bastante menos de US$1.

- **Preparación.** Cada revisión se compila en local en un clon limpio; el classpath de ejecución de sus benchmarks se empaqueta y se sube a un bucket S3 propio de la corrida, así las máquinas solo instalan un JDK (Amazon Corretto 21) y ejecutan `org.openjdk.jmh.Main`. Terraform (`infra/main.tf`) crea una VPC descartable, el bucket, un rol de instancia limitado a ese bucket, y las máquinas; `bench.sh` destruye todo al final, también si algo falla.
- **Comparación justa.** Una unidad es un método de benchmark con una cantidad de threads. Sus ejecuciones base y nueva corren seguidas en la misma máquina (alternando cuál va primero), así cada comparación base/nueva se hace sobre el mismo hardware. Las unidades se reparten de la más larga a la más corta, cada una a la máquina menos cargada (`infra/plan.py`).
- **Hardware.** `c7g.xlarge`: 4 cores Graviton3 sin SMT y con frecuencia fija (sin turbo), lo que hace intercambiables a las máquinas: cada una corre además un benchmark de calibración (`BulkheadBenchmark.resilience4cataFree`, 1 thread), y en 19 máquinas midió entre 20,45 y 20,47 ns (0,1 % de dispersión). La configuración de JMH es la de los propios benchmarks (3 forks × 5 × 1 s de calentamiento y de medición, `-prof gc`).
- **Límites de la cuenta.** Esta cuenta permite solo 3 instancias spot a la vez (aparte de su cuota de 96 vCPU spot) y 64 vCPU on-demand, así que una corrida usa 3 máquinas spot y 16 on-demand del mismo tipo (`MACHINES`, `SPOT_MACHINES`).
- Los números de Graviton no se comparan con los de Apple Silicon de las secciones anteriores; se compara base contra nueva dentro de una misma corrida.

La prueba de carga HTTP tiene su propio driver y su propio estado de Terraform: `infra/loadtest.sh [variante...]` compila los 14 servicios (`./gradlew :loadtest:bundles`), crea una celda de tres máquinas on-demand por servicio (`infra/loadtest/`, con su propio estado, VPC, bucket y rol), corre 10 minutos de carga k6 en todas las celdas en paralelo, en tan pocas tandas como permita la cuota de vCPU on-demand, y destruye todo al final, también si falla o con Ctrl+C; después lista con la AWS CLI lo que quede con la etiqueta de la corrida (`cleanup.txt`). `RATE`, `RAMP` y `SCALE` fijan la carga, y `PHASES=local,zero` con `RATES` corre en su lugar la [llamada protegida barata](#http-cheap-call); `infra/loadtest/local.sh` corre las mismas celdas en una sola máquina con etapas más cortas, como ensayo. Método y resultados: [Prueba de carga HTTP](#http-load-test).

## Cierre del MVP: classifier, pipeline, eventos, testkit (2026-10-24, AWS Graviton3)

Base: commit `3bc496f`. Nueva: el trabajo integrado del classifier, el `Pipeline` programático, eventos y snapshots, y el testkit (`PolicyEnvironment`). Medido con `infra/bench.sh` como se describe arriba. Dos regresiones que aparecieron en la primera corrida se corrigieron y se volvieron a medir; la tabla muestra los números finales.

**Chequeo de regresiones** (resilience4cata, ns/op; todo 0 B/op en los caminos sincrónicos):

| Benchmark | Threads | Base | Nueva | Cambio |
|---|---:|---:|---:|---:|
| Retry, éxito | 1 | 1.4 ± 0.0 | 1.2 ± 0.1 | −11% |
| Retry, éxito | 4 | 1.3 ± 0.0 | 1.4 ± 0.1 | +3% |
| Retry, un reintento | 1 | 7.3 ± 0.1 | 6.5 ± 0.1 | −11% |
| Retry, un reintento | 4 | 7.3 ± 0.1 | 6.6 ± 0.1 | −10% |
| Retry, cuatro servicios, un reintento | 1 | 38.4 ± 0.1 | 38.8 ± 0.1 | +1% |
| Retry, cuatro servicios, un reintento | 4 | 39.2 ± 0.6 | 37.6 ± 1.2 | −4% |
| Circuit breaker, éxito | 1 | 1.9 ± 0.0 | 1.9 ± 0.0 | 0% |
| Circuit breaker, éxito | 4 | 1.9 ± 0.0 | 1.9 ± 0.0 | 0% |
| Circuit breaker, mixto | 1 | 17.5 ± 0.1 | 17.2 ± 0.0 | −2% |
| Circuit breaker, mixto | 4 | 282 ± 10 | 274 ± 29 | −3% |
| Circuit breaker (ventana por tiempo), mixto | 4 | 126 ± 9 | 130 ± 10 | +3% |
| Rate limiter, libre | 1 | 42.2 ± 0.1 | 41.8 ± 0.1 | −1% |
| Rate limiter, libre | 4 | 188 ± 2 | 187 ± 2 | 0% |
| Rate limiter, agotado | 4 | 35.0 ± 0.3 | 34.7 ± 0.2 | −1% |
| Bulkhead, libre | 1 | 20.5 ± 0.0 | 20.5 ± 0.0 | 0% |
| Bulkhead, lleno (rechazando) | 1 | 2.1 ± 0.1 | 2.3 ± 0.0 | **+12%** |
| Bulkhead, lleno (rechazando) | 4 | 2.0 ± 0.0 | 2.3 ± 0.0 | **+15%** |
| Bulkhead, modo con espera | 1 | 18.9 ± 0.0 | 18.9 ± 0.0 | 0% |
| Bulkhead, modo con espera | 4 | 359 ± 36 | 338 ± 38 | −6% |
| Timeout (sincrónico) | 1 | 22.4 ± 0.2 | 22.2 ± 0.2 | −1% |
| Timeout (sincrónico) | 4 | 23.5 ± 0.3 | 23.5 ± 0.5 | 0% |
| Circuit breaker async | 1 | 24.4 ± 0.1 | 24.4 ± 0.1 | 0% |
| Retry async | 1 | 24.1 ± 0.1 | 24.1 ± 0.1 | 0% |
| Rate limiter async | 4 | 275 ± 1 | 273 ± 6 | −1% |
| Timeout async, stage pendiente | 1 | 152 ± 17 | 152 ± 12 | 0% |
| Stack async (cinco políticas) | 1 | 122 ± 0.3 | 122 ± 0.2 | 0% |

- **Los rechazos del bulkhead cuestan 0,3 ns más** (medido también en Apple Silicon: 2,06 → 2,36 ns). Un bulkhead lleno ahora revisa el campo `final` del listener de eventos antes de devolver `false`: es el precio de los eventos de rechazo. Los caminos exitosos no tienen esa revisión.
- **Corregido: fallas de retry bajo contención.** La primera corrida mostró *cuatro servicios, un reintento* con 4 threads pasando de 37 a 57 ± 22 ns, con forks repartidos entre ~40 y 60–85 ns. `RetryPolicy` había sumado un segundo `ClassValue` (para el veredicto del classifier) que sin classifier nunca se consultaba. Todos los `ClassValue` comparten la pequeña caché de búsqueda de la clase de la excepción, y en algunas JVM el `ClassValue` extra hacía que las búsquedas chocaran y cayeran al camino lento de `ClassValue`, que escribe en esa caché compartida. Un solo `ClassValue` por política, que devuelve un veredicto de tres valores, devolvió forks parejos (39,2 → 37,6 ns).
- **Corregido: timeout sincrónico, un thread** (22,4 → 23,8 ns, reproducido dos veces). La rama de timeout de `TimeoutPolicy.end` había crecido con la llamada del evento, lo que afecta cómo el JIT inlinea el método que corre en cada llamada. Mover esa rama a su propio método la dejó otra vez en 22,2 ns.
- En la primera corrida, *Bulkhead, modo con espera* con 4 threads dio 366 → 452 ns; una repetición dio 359 → 338 ns, así que esa diferencia era ruido entre ejecuciones de la JVM, no una regresión.

**Contra Resilience4j 2.4.0 en Graviton3** (revisión nueva, ns/op y B/op):

| Benchmark | Threads | resilience4cata | Resilience4j |
|---|---:|---:|---:|
| Retry, éxito | 1 | **1.2 ns**, 0 B | 22.9 ns, 0 B |
| Retry, un reintento (Resilience4j sin su `sleep(0)`) | 1 | **6.5 ns**, 0 B | 61.6 ns, 16 B |
| Circuit breaker, éxito (Resilience4j: ventana por cantidad, estrategia `SYNCHRONIZED` por defecto) | 1 | **1.9 ns**, 0 B | 89.2 ns, 0 B |
| Circuit breaker, éxito | 4 | **1.9 ns**, 0 B | 832 ns, 2 B |
| Circuit breaker, mixto | 4 | **274 ns**, 0 B | 910 ns, 2 B |
| Rate limiter, libre | 4 | **187 ns**, 0 B | 275 ns, 40 B |
| Rate limiter, agotado | 4 | **34.7 ns**, 0 B | 1599 ns, 505 B |
| Bulkhead, libre | 1 | 20.5 ns, 0 B | 20.4 ns, 0 B |
| Bulkhead, libre | 4 | **264 ns**, 0 B | 432 ns, 0 B |
| Bulkhead, lleno | 1 | **2.3 ns**, 0 B | 139 ns, 416 B |
| Timeout (sincrónico) | 1 | **22.2 ns**, 0 B | 8842 ns, 176 B |
| Timeout async, stage pendiente | 1 | **152 ns**, 192 B | 598 ns, 240 B |
| Timeout async, stage pendiente | 4 | **369 ns**, 192 B | 1563 ns, 234 B |

**Classifier** (`ClassifierBenchmark`: un classifier por resultado sobre la llamada protegida; todas las llamadas son exitosas):

| Benchmark | Threads | resilience4cata | Resilience4j |
|---|---:|---:|---:|
| Circuit breaker, sin classifier | 1 | 2.1 ns, 0 B | — |
| Circuit breaker + classifier | 1 | **2.4 ns**, 0 B | 102 ns, 24 B (`recordResult`) |
| Circuit breaker + classifier | 4 | **2.4 ns**, 0 B | 902 ns, 18 B |
| Retry + circuit breaker + classifier | 1 | **2.7 ns**, 0 B | 148 ns, 104 B (`retryOnResult` + `recordResult`) |
| Retry + circuit breaker + classifier | 4 | **2.8 ns**, 0 B | 1274 ns, 90 B |

Un classifier cuesta unos 0,3 ns por política en una llamada exitosa: una llamada directa y monomórfica a `classify`.

**`Pipeline` programático** (`PipelineBenchmark`, ns/op; el código generado y el pipeline asignan 0 B):

| Políticas | Threads | Generado (anotaciones) | `Pipeline` | Resilience4j |
|---|---:|---:|---:|---:|
| Retry + circuit breaker | 1 | 2.3 | 2.9 | 175, 288 B |
| Retry + circuit breaker | 4 | 2.4 | 3.0 | 1647, 830 B |
| Retry, breaker, rate limiter, bulkhead | 1 | 61.6 | 62.3 | 261, 328 B |
| Retry, breaker, rate limiter, bulkhead | 4 | 318 | 294 | 1234, 350 B |
| Las seis políticas | 1 | 76.3 | 80.3 | — |
| Lambda que captura (retry + breaker) | 1 | 2.4 | 2.8 | 190, 336 B |

- El pipeline agrega unos 0,5 ns sobre el código generado en estos stacks y sigue sin asignar memoria, también con una lambda que captura un argumento en cada llamada (el escape analysis la elimina).
- `pipelinePolluted` (el mismo pipeline después de que otros cinco pipelines pasaron por `Pipeline.execute`) mide 7,9 ns con un thread contra 2,9 ns sin contaminar: el único punto de llamada `call.call()` dentro de `Pipeline` se vuelve megamórfico en una aplicación con muchos pipelines. El código generado tiene un punto de llamada por método y no paga ese costo.
- Resilience4j no tiene un timeout sincrónico en el thread del llamador, así que no hay columna de Resilience4j para seis políticas.

## Clases anotadas, genéricos, overrides de config, bulkhead con ticker (2026-10-24, AWS Graviton3)

Base: commit `53a6651`. Nueva: clases anotadas (estilo subclase), `@Fallback` en métodos genéricos y stages async con comodín, `onExhaustedResult` / `GaveUp` cuando falla el classifier / `Pipeline.run` y fallbacks async del pipeline, overrides por instancia en `config`, y el `maxWait` del bulkhead sincrónico con un ticker manual. Mismo método que la sección anterior (`infra/bench.sh`, 19 `c7g.xlarge`, 160 unidades, 329 ejecuciones; calibración 20,51–20,54 ns, 0,1 % de dispersión).

**Chequeo de regresiones** (resilience4cata, ns/op, 1 thread salvo que se indique; todo 0 B/op en los caminos sincrónicos):

| Benchmark | Base | Nueva | Cambio |
|---|---:|---:|---:|
| Retry, éxito | 1.3 ± 0.0 | 1.3 ± 0.0 | +2% |
| Retry, un reintento | 6.5 ± 0.0 | 6.5 ± 0.0 | +1% |
| Retry, cuatro servicios, un reintento (4 threads) | 37.8 ± 0.9 | 37.7 ± 0.5 | 0% |
| Circuit breaker, éxito | 1.8 ± 0.0 | 1.9 ± 0.0 | +1% |
| Circuit breaker, mixto | 17.2 ± 0.0 | 17.2 ± 0.0 | 0% |
| Rate limiter, libre | 41.7 ± 0.1 | 41.7 ± 0.1 | 0% |
| Rate limiter, agotado | 34.2 ± 0.1 | 34.6 ± 0.1 | +1% |
| Bulkhead, libre | 20.5 ± 0.0 | 20.5 ± 0.0 | 0% |
| Bulkhead, lleno | 2.3 ± 0.0 | 2.3 ± 0.0 | −1% |
| Bulkhead, modo con espera | 18.9 ± 0.0 | 18.9 ± 0.0 | 0% |
| Classifier en retry + breaker | 2.8 ± 0.0 | 2.7 ± 0.0 | −3% |
| Circuit breaker async | 24.4 ± 0.1 | 24.4 ± 0.1 | 0% |
| Timeout async, stage pendiente | 149 ± 12 | 149 ± 12 | 0% |
| Stack async (cinco políticas) | 122 ± 0.2 | 122 ± 0.2 | 0% |
| Timeout (sincrónico) | 22.1 ± 0.2 | 23.7 ± 0.1 | **+7%** |
| Timeout (sincrónico), 4 threads | 23.6 ± 0.2 | 23.4 ± 0.3 | −1% |

- Con un thread todo queda dentro de ±2 %, salvo el timeout sincrónico. Con cuatro threads las diferencias van en las dos direcciones dentro de su margen de error (por ejemplo *Bulkhead, libre* 258 → 228 ± 32 ns, *Circuit breaker, mixto* 257 → 271 ± 22 ns).
- **Pendiente: timeout sincrónico +1,5 ns con un thread.** Es estable (6 forks: 22,1–22,4 contra 23,6–23,8 ns, también con `-XX:-TieredCompilation`: 22,3–22,5 contra 23,6–23,8 ns), pero el código que ejecuta no cambió: el `TimedService$Resilient` generado, `TimeoutPolicy` y `Watchdog` son idénticos, el estado resuelto de la política es idéntico, y el `ThreadLocal` del watchdog cae en su slot directo en los dos builds. Con cuatro threads no hay diferencia. La "corrección" de la sección anterior para el mismo número (sacar la rama de timeout de `end`) puede haber sido el mismo efecto de layout en sentido contrario. Paso siguiente: `-prof perfasm` en las máquinas (necesita `perf` y `hsdis`) para comparar el código compilado.
- La capa de retry con classifier ganó un `try`/`catch` alrededor de `classify` (para el `GaveUp` cuando el classifier lanza una excepción); los benchmarks del classifier no muestran costo.

**Nuevo en esta ronda** (ns/op, 0 B/op):

| Benchmark | Threads | Resultado |
|---|---:|---:|
| Retry, éxito: clase anotada (subclase) vs wrapper de interfaz | 1 | **1.0** vs 1.2 |
| Retry, un reintento: clase anotada vs wrapper de interfaz | 1 | **5.6** vs 6.5 |
| Retry, un reintento: clase anotada vs wrapper de interfaz | 4 | **5.5** vs 6.6 |
| `Pipeline.run` (llamada void), retry + circuit breaker | 1 | 3.0 (`execute`: 2.9) |

- El estilo subclase es un poco más rápido que el wrapper: el override llama directo a `super.metodo()` en vez de pasar por un campo `delegate`, una carga y una llamada de interfaz menos.
- `Pipeline.run` cuesta lo mismo que `execute` y no asigna memoria.
- Sin medir, a propósito: los overrides por instancia de config (se resuelven una vez al crear la instancia) y el modo ticker del bulkhead (solo relojes de test; el camino por defecto suma la lectura de un `boolean` `final` después de un `tryAcquire` fallido, y *Bulkhead, modo con espera* no cambia).

## Presupuesto de reintentos, 0.3.0 (2026-10-25, AWS Graviton3)

Base: `6d82305` (0.2.0). Nueva: la integración de 0.3.0 (presupuesto de reintentos, módulos de Micrometer, OpenTelemetry y JUnit, `onInstanceCreated`). Mismo método que arriba (`infra/bench.sh`, `c7g.xlarge`; calibración 20,48–20,53 ns, 0,2 % de dispersión). Todos los caminos sincrónicos siguen en 0 B/op.

**Sin regresión cuando no hay presupuesto** (ns/op, 1 / 4 threads):

| Benchmark | Base | Nueva |
|---|---:|---:|
| `RetryBenchmark.resilience4cataSuccess` | 1,4 / 1,3 | 1,2 / 1,3 |
| `MultiTypeRetryBenchmark.resilience4cataSuccess` | 4,3 / 4,3 | 3,9 / 4,0 |
| `PipelineBenchmark.pipelineRetryCircuitBreaker` | 2,9 / 2,9 | 2,9 / 2,9 |
| `RetryBenchmark.resilience4cataRetryOnce` | 6,7 / 6,5 | 6,8 / 6,7 |
| `SubclassBenchmark.wrapperRetryOnce` | 6,6 / 6,5 | 6,8 / 6,8 |

Una llamada reintentada cuesta 0,1–0,3 ns más (la comprobación de si hay presupuesto, en el camino de falla); los éxitos no cambian.

**Cómo el presupuesto cuenta cada llamada** (`RetryBudgetBenchmark`, `budgetPercent = 1000` para que todo reintento se conceda; ns/op, 1 / 4 threads; sin presupuesto: 1,3 / 1,3 con éxito, 6,9 / 7,1 reintentada):

| Cómo se cuenta una llamada | Éxito | Reintentada una vez |
|---|---:|---:|
| Bucle de compare-and-set sobre la parte del thread (`threadId & mask`) | 9,7 / 9,8 | 64 / 380 |
| Una suma atómica (`getAndAddRelease`, LDADD) sobre una parte elegida por hash | 12,0 / 12,0 | 73 / 400 |
| **Lectura y escritura simples sobre una parte elegida por hash (la publicada)** | **3,5 / 3,6** | **62 / 301** |

Dos lecciones. Un compare-and-set, aun sin contención sobre una línea que ningún otro thread escribe, costó unos 8 ns por llamada en Graviton3, y la suma atómica de una instrucción más; el contador publicado es en cambio aproximado (dos threads que comparten parte y compiten pueden perder una llamada, lo que solo reduce el presupuesto). Y elegir la parte con los bits bajos del id del thread puso a todos los workers de JMH en una sola parte (sus ids eran múltiplos de la cantidad de partes): la versión con compare-and-set lo pagó en contención (380 ns), y la aproximada perdió tantas llamadas que el presupuesto rechazaba reintentos aun con diez veces el margen necesario. Mezclar el id primero (hash de Fibonacci) arregló ambas cosas. Con 4 threads, una llamada reintentada está dominada por el contador compartido de reintentos y la lectura del reloj, solo en el camino de falla.

## Hedge y cancelación async, 0.4.0 (2026-10-25, AWS Graviton3)

Base: `4fc079a` (0.3.0 más docs). Nueva: la integración de 0.4.0 (cancelación hacia adentro en toda política async, `@Hedge`, subclases generadas que ya no son `final`). Mismo método que arriba (`infra/bench.sh`, `c7g.xlarge`; calibración 20,51–20,54 ns).

**Cancelación async.** La primera versión enlazaba el future de cada política con su stage interno mediante un store con release en el constructor. En Graviton3, C2 lo compiló como dos barreras completas extra (`dmb ish`) por capa de política, unos 5 ns cada una (circuit breaker async 24,4 → 29,1 ns); en Apple Silicon esas mismas barreras quedaban dentro del ruido. Un store plano alcanza (el future siempre se entrega con una relación happens-before) y baja el costo a unos 0,5 ns por capa (ns/op, 1 / 4 threads; asignaciones sin cambios):

| Benchmark | Base | Store con release | Store plano (publicado) |
|---|---:|---:|---:|
| `AsyncBenchmark.resilience4cataCircuitBreaker` | 24,4 / 24,9 | 29,1 / 29,9 | 24,9 / 25,6 |
| `AsyncBenchmark.resilience4cataRetry` | 24,1 / 24,6 | 28,9 / 29,5 | 24,7 / 25,3 |
| `AsyncBenchmark.resilience4cataBulkhead` | 41,8 / 392 | 46,2 / 503 | 42,8 / 418 |
| `AsyncBenchmark.resilience4cataRateLimiter` | 66,0 / 275 | 71,2 / 294 | 66,9 / 278 |
| `AsyncBenchmark.resilience4cataStack` | 121,5 / 573 | 139,3 / 554 | 123,5 / 558 |

Un refactor del mismo cambio también movió el callback async del bulkhead a un helper compartido; el nivel extra de llamada impidió que C2 inlineara el camino apilado, y el escape analysis dejó de eliminar un objeto (la pila de cuatro políticas pasó de 200 a 224 B/op). El gate de allocations lo detectó; el callback volvió a un solo método.

**Hedge** (nuevo, sin base; ns/op y B/op, 1 / 4 threads). `resilience4j-hedge` de Resilience4j 2.4.0 con la misma configuración (los ajustes están en el Javadoc de `HedgeBenchmark`):

| Benchmark | resilience4cata | Resilience4j 2.4.0 | Hedge a mano con `CompletableFuture` |
|---|---:|---:|---:|
| primer intento ya completado | 9,4 / 9,7 ns, 24 B | — | — |
| el primer intento gana antes de la espera | 154 / 267 ns, 216 B | 3601 / 5577 ns, 1561 B | 649 / 1968 ns, 297 B |
| igual, sin presupuesto de hedges | 150 / 268 ns, 216 B | | |
| el hedge salta (espera de 1 ms; µs) | 2114 / 2116 µs | 1067 / 1070 µs | |

Cuando el hedge salta, el tiempo es la espera más la precisión del timer de cada librería: el nuestro trabaja en ticks de un dieciseisavo de la espera, al menos 1 ms, y salta hasta unos dos ticks tarde, así que una espera de 1 ms hace el hedge después de unos 2 ms; el executor programado de Resilience4j salta a tiempo pero deja encolada cada espera cancelada, que es donde se va la mayor parte de su costo en el camino común. Las subclases generadas sin `final` no cambiaron nada medible (`SubclassBenchmark` dentro del ruido).

## Adaptive limit, 0.6.0 (2026-10-26, AWS Graviton3)

Base: `67e1ebd` (0.5.0 más docs). Nueva: la integración de `@AdaptiveLimit`. Mismo método que arriba (`infra/bench.sh`, `c7g.xlarge`, 3 forks; calibración 20.47–20.50 ns en 19 máquinas). `AdaptiveLimitBenchmark` es nuevo, así que no tiene base; ns/op y B/op, 1 / 4 hilos, todos los hilos sobre el mismo limitador (ajustes de equidad en el Javadoc del benchmark: los mismos límites, la tolerancia y las ventanas por defecto de Netflix, y `minRttThreshold(0)` para que Netflix registre cada muestra, como hace `@AdaptiveLimit`):

| Benchmark | ns/op, 1 / 4 hilos | B/op, 1 / 4 hilos |
|---|---:|---:|
| `@AdaptiveLimit` (Gradient2, límite nunca alcanzado) | 86.3 / 380 | 0 / 0 |
| ídem, async sobre un stage ya completo | 108.7 / 565 | 48 / 48 |
| ídem, cada llamada rechazada (límite lleno) | 2.1 / 2.1 | 0 / 0 |
| `@Bulkhead` fijo con el mismo límite | 20.5 / 284 | 0 / 0 |
| concurrency-limits 0.5.4 de Netflix, `SimpleLimiter` + `Gradient2Limit` con ventanas | 118.0 / 1087 | 40 / 95 |
| Netflix, cada llamada rechazada | 3.0 / 2.9 | 0 / 0 |

- **La diferencia con el bulkhead fijo es el reloj.** Un límite adaptativo tiene que medir cada llamada, así que lee `System.nanoTime()` dos veces. En esta máquina una lectura cuesta unos 33 ns (el rate limiter agotado, que la lee una vez y hace poco más, tarda 34.6 ns), así que las dos lecturas explican los 66 ns entre `@AdaptiveLimit` y `@Bulkhead` con un hilo; el trabajo propio del limitador (el lugar, la muestra en la franja del hilo, el chequeo de la ventana) queda dentro del ruido de eso.
- **Contra el limitador de Netflix:** 27 % más rápido con un hilo y 2.9 veces más rápido con cuatro, sin asignar memoria. Netflix asigna el `Optional` y el listener de cada llamada, y su muestra por ventana la comparten todos los hilos, mientras que `@AdaptiveLimit` escribe cada muestra en la franja del hilo que llama y solo el hilo que cierra la ventana las lee todas.
- **Los rechazos solo leen:** 2.1 ns sea cual sea el número de hilos.

El resto de la suite no se movió, salvo `Pipeline`: un pipeline construido sin `adaptiveLimit` ahora revisa un campo nulo más por llamada, +0.2 ns (`pipelineRetryCircuitBreaker` 3.0 → 3.2 ns; el código generado no cambia). Cuatro benchmarks de 4 hilos se movieron entre 15 y 48 % en la primera corrida (`CircuitBreakerBenchmark.resilience4cataMixed`, `PipelineBenchmark.pipelineFour`, `BulkheadBenchmark.resilience4cataWaiting`, `HedgeBenchmark.resilience4cataPending`) aunque su código no cambió; con 6 forks cada uno, los rangos de base y nueva se superponen por completo (−7 % a +5 %), así que era ruido.

## Soporte de Reactor y el rate limiter async, 0.11.0 (2026-10-27, AWS Graviton3)

Base: `9a26494` (0.10.0 más docs). Nuevo: `resilience4cata-reactor` y el rate limiter asíncrono que ya no estaciona hilos. Mismo método que arriba (`infra/bench.sh`, `c7g.xlarge`, 3 forks; calibración 20.45–20.48 ns en 19 máquinas).

**Métodos `Mono` contra resilience4j-reactor 2.4.0.** `ReactorBenchmark` es nuevo, así que no tiene base. Cada benchmark construye el `Mono` protegido y se suscribe; Resilience4j usa sus operadores de Reactor con `transformDeferred` y la configuración de `AsyncBenchmark` (notas de equidad en el Javadoc del benchmark). La fuente es `Mono.just` (el valor ya está al suscribirse) o, en `*Pending`, un `Sinks.One` que se llena justo después de suscribirse, para que cada capa espere. ns/op y B/op, 1 / 4 hilos; los bytes son los del fork típico (ver la nota más abajo):

| Benchmark | resilience4cata, ns/op | Resilience4j, ns/op | resilience4cata, B/op | Resilience4j, B/op |
|---|---:|---:|---:|---:|
| sin política (`baseline`) | 52.4 / 53.1 | — | 88 | — |
| circuit breaker | **130.2 / 118.8** | 246.4 / 1378.7 | 200 | 248 |
| retry, el primer intento funciona | **127.8 / 139.0** | 726.2 / 734.1 | 200 | 1000 |
| timeout | **105.2 / 105.3** | 3165.5 / 6229.7 | 176 | 1344 |
| bulkhead | **144.1 / 621.7** | 157.5 / 683.7 | 200 | 200 |
| rate limiter | **166.5 / 351.6** | 184.2 / 659.3 | 200 | 240 / 195 |
| retry + breaker + timeout + bulkhead | **227.3 / 587.7** | 4337.8 / 5598.1 | 368 | 2624 |
| el mismo stack, `MonoPipelineOperator` | 251.0 / 606.2 | (el mismo stack de Resilience4j) | 448 | — |
| sin política, pendiente (`baselinePending`) | 152.7 / 154.3 | — | 168 | — |
| timeout, pendiente | **441.0 / 560.5** | 3725.1 / 6332.8 | 480 | 1787 |
| stack, pendiente | **703.1 / 935.5** | 4394.8 / 6513.9 | 912 | 2704 |

- **Cada par es más rápido, con uno y con cuatro hilos.** Las diferencias: de 1,9× (breaker, un hilo) a 11,6× (breaker, cuatro hilos), 5,7× en el retry, 19× en el stack con un hilo. El bulkhead es el más ajustado: 9% con un hilo, y dentro del error con cuatro (621.7 ± 107.6 contra 683.7 ± 38.0), donde los dos pagan un contador compartido.
- **El timeout:** un valor que ya está al suscribirse no puede pasarse de su deadline, así que `@Timeout` no arma timer para él (105 ns); el `TimeLimiterOperator` de Resilience4j es `Mono.timeout`, que programa una tarea en el scheduler parallel de Reactor en cada suscripción. Con un valor pendiente los dos arman un timer, y resilience4cata sigue siendo 8,4× (un hilo) y 11,3× (cuatro) más rápido.
- **Bytes por llamada, además de los 88 B de suscribirse:** una política alrededor de un `Mono` constante cuesta 112 B (el `Mono` del método y su lambda, la suscripción que entrega el valor, la lambda de la llamada, el future de la política, el future completado de la constante); su valor se lee sin suscribirse, como hacen los propios operadores de Reactor. El JIT elimina estos objetos (scalar replacement) en algunos forks y en otros no: el mismo benchmark midió 200 B en un fork y 224–280 B en otro, así que los presupuestos del gate de allocations son los del peor fork, no estos valores típicos.

**El rate limiter asíncrono ya no estaciona hilos.** `RateLimiterPolicy.reserve` se estacionaba 1 ns tras perder el CAS de su `tat`, como el `tryAcquire` síncrono. Un llamador asíncrono puede ser un hilo de event loop, que nunca debe estacionarse, y BlockHound lo reportó (`MonoBlockHoundTest` en examples), así que ahora `reserve` reintenta el CAS de inmediato (BlockHound también reporta `Thread.onSpinWait()`). `AsyncBenchmark.resilience4cataRateLimiter`, base → nuevo: 67.1 → 66.9 ns con un hilo, 277.7 ± 0.6 → 297.2 ± 28.1 ns con cuatro (+7%); 48 B en ambos casos. Los demás métodos de `AsyncBenchmark` medidos no se movieron (circuit breaker 25.0 → 24.9 / 25.6 → 25.6, stack 123.6 → 123.4 / 589.0 → 558.0). En un Apple M1 (JDK 21, 4 forks) el mismo cambio costó mucho más con contención, 264.5 ± 52.2 → 661.0 ± 29.0 ns con cuatro hilos, donde estacionar también alejaba a los perdedores del `System.nanoTime()` con contención de macOS; un backoff exponencial con `onSpinWait` (hasta 64 spins) midió los mismos 659.9 ± 16.0 ns ahí y se descartó. El camino síncrono sigue estacionando.

## Métodos Flux y stages ya completos, 0.11.0 (2026-10-29, AWS Graviton3) :id=flux-and-done-stages

Base: `4649484` (el soporte de `Flux` antes de este ajuste). Nuevo: `53cba0a`: los elementos de un intento sin timeout van al suscriptor tal cual, un serializador más barato cuando escucha un timeout, sin frontera de intento cuando no hay retry ni fallback, los caminos rápidos del árbitro, y el atajo de stage ya completo del circuit breaker, el bulkhead, el rate limiter y el adaptive limit. El mismo método que arriba (`infra/bench.sh`, `c7g.xlarge`, 3 forks; calibración 20.51–20.54 ns en 19 máquinas).

**Métodos `Flux` contra resilience4j-reactor 2.4.0.** `FluxBenchmark` es nuevo, así que no tiene base. Cada benchmark construye el `Flux` protegido, se suscribe, y cada elemento llega a un `Blackhole`; una operación es un stream completo. Resilience4j usa sus operadores de Reactor con `transformDeferred` y la configuración de `ReactorBenchmark`; sobre un `Flux` su time limiter es `flux.timeout`, un plazo que reinicia cada elemento como `@Timeout` (notas de equidad en el Javadoc del benchmark). Diez elementos ya disponibles al suscribirse salvo que se indique; `pending`: diez elementos emitidos justo después de suscribirse, así que cada capa espera y los dos timeouts arman un timer; `1000 elements`: mil elementos ya disponibles al suscribirse. ns/op con 1 / 4 hilos, B/op del fork típico con un hilo:

| Benchmark | resilience4cata, ns/op | Resilience4j, ns/op | resilience4cata, B/op | Resilience4j, B/op |
|---|---:|---:|---:|---:|
| sin política (`baseline`) | 56.0 / 57.3 | — | 96 | — |
| circuit breaker | **195.1 / 189.3** | 272.3 / 1322.0 | 283 | 216 |
| retry, el primer intento funciona | **270.3 / 215.8** | 1196.8 / 1257.1 | 392 | 1024 |
| timeout | **680.5 / 688.4** | 28896.1 / 63439.9 | 384 | 3983 |
| bulkhead | **212.3** / 754.9 | 244.6 / **697.2** | 288 | 219 |
| rate limiter | 240.1 / **354.1** | **234.3** / 885.4 | 283 | 248 |
| retry + breaker + timeout + bulkhead | **788.8 / 984.3** | 30583.2 / 63403.4 | 616 | 5104 |
| la misma pila, `FluxPipelineOperator` | 824.4 / 1040.0 | (la misma pila de Resilience4j) | 752 | — |
| sin política, pendiente (`baselinePending`) | 1088.3 / 1004.5 | — | 1248 | — |
| timeout, pendiente | **1842.8 / 2135.3** | 30396.9 / 50648.3 | 1656 | 5390 |
| pila, pendiente | **2157.6 / 2703.1** | 31580.6 / 55194.6 | 2224 | 6264 |
| sin política, 1000 elementos (`baselineLong`) | 1043.2 / 1042.6 | — | 96 | — |
| timeout, 1000 elementos | **45057.8 / 45107.2** | 2632248.7 / 5172988.8 | 384 | 241529 |
| pila, 1000 elementos | **46189.5 / 46545.0** | 2822600.4 / 5586559.5 | 579 | 242903 |

- **La diferencia está en el timeout:** el `flux.timeout` de Reactor programa una tarea en el scheduler parallel por cada elemento (unos 2.6 µs y 240 B por elemento aquí); `@Timeout` lee el reloj y escribe un campo por elemento y no mueve ningún timer (unos 44 ns por elemento, 0 B), así que mil elementos tardan 45 µs contra 2.6 ms. Con diez elementos: 42× con un hilo, 92× con cuatro; la pila 39× y 64×.
- **El circuit breaker** es 1.4× más rápido con un hilo y 7× con cuatro, donde el breaker de Resilience4j tiene contención. **El retry** es 4.4× y 5.8× más rápido: el `RetryOperator` de Resilience4j arma un contexto de retry y la maquinaria de resuscripción por suscripción.
- **Dos casos quedan dentro del error:** el bulkhead con cuatro hilos (754.9 ± 36.7 contra 697.2 ± 41.8; los dos pagan un contador compartido, como en los métodos `Mono`) y el rate limiter con un hilo (240.1 ± 9.7 contra 234.3 ± 0.9). El bulkhead con un hilo y el rate limiter con cuatro son más rápidos (1.2× y 2.5×).
- **Bytes:** un stream protegido asigna su `Flux`, la suscripción de la llamada, el intento y su suscriptor, y las lambdas de las capas, unos 190 B además de suscribirse, una vez por stream; sus elementos no asignan nada. Resilience4j asigna menos para un breaker, un bulkhead o un rate limiter solos (un suscriptor cada uno) y muchísimo más en cuanto hay un retry o un timeout.

**El ajuste, medido en Apple M1 mientras se hacía (JDK 21, 2 forks, diez elementos):** la primera versión perdía en las políticas solas (circuit breaker 428 ns contra 148 ns). Dos CAS por elemento para serializar los elementos contra el final costaban unos 8.5 ns por elemento; el par store-buffering que los reemplazó, unos 7–11 ns (su lectura volátil después de una escritura volátil espera al buffer de escritura), así que los elementos de un intento sin timeout, cuyo final solo puede venir de su propio stream, no lo usan (circuit breaker 217 → 146 ns ahí). El atajo de stage ya completo y la frontera que se omite sin retry hicieron el resto.

**El atajo de stage ya completo en los benchmarks existentes**, base → nuevo, ns/op con 1 / 4 hilos (bytes con un hilo):

| Benchmark | Base | Nuevo |
|---|---:|---:|
| `AsyncBenchmark` circuit breaker | 24.9 / 25.5 (48 B) | **9.7 / 9.2** (24 B) |
| `AsyncBenchmark` bulkhead | 42.7 / 396.1 (48 B) | **28.4 / 312.1** (24 B) |
| `AsyncBenchmark` rate limiter | 67.1 / 283.8 (48 B) | **52.5** / 289.6 (24 B) |
| `AsyncBenchmark` pila | 123.4 / 586.2 (200 B) | **91.2 / 474.5** (152 B) |
| `AdaptiveLimitBenchmark` async | 108.6 / 505.1 (48 B) | **94.7** / 499.8 (24 B) |
| `ReactorBenchmark` circuit breaker | 129.3 / 121.7 | **105.7 / 105.3** (176 B) |
| `ReactorBenchmark` bulkhead | 140.8 / 514.5 | **126.4** / 525.3 (176 B) |
| `ReactorBenchmark` rate limiter | 166.7 / 360.7 | **146.5** / 377.6 (176 B) |
| `ReactorBenchmark` pila | 228.5 / 567.4 | **201.4 / 540.8** (376 B) |

Un stage que ya está completo cuando la llamada vuelve (un valor en caché, `Mono.just`, un stream que terminó durante su suscripción) ahora se registra al momento y se responde con una copia completada, como ya hacía el timeout, en vez de un future enlazado, una lambda y el future dependiente de `whenComplete`. El retry, el timeout, el hedge, los stages pendientes y todos los caminos síncronos no se movieron más allá del error (`PipelineBenchmark`, `HedgeBenchmark`, `AsyncBenchmark.resilience4cataRetry`/`Timeout*`, `ReactorBenchmark.*Pending`: dentro de ±9%, todos dentro de sus barras de error). Los números de Resilience4j en `ReactorBenchmark` tampoco se movieron (circuit breaker 243.3 / 1290.7, pila 4318.7 / 6671.2), así que contra resilience4j-reactor el circuit breaker de un método `Mono` ahora es 2.3× más rápido con un hilo y 12.3× con cuatro.

## Beans de framework y una comparación completa, 0.13.0 (2026-11-01, AWS Graviton3) :id=frameworks

Todos los benchmarks contra todos los rivales, más tres nuevos que llaman a los beans que un framework entrega a una aplicación: `SpringBenchmark` (Spring Boot 4.1.2, los aspectos de resilience4j-spring-boot4 2.4.0), `MicronautBenchmark` (Micronaut 5.2.2 sobre JDK 25, los interceptores de resilience4j-micronaut 2.4.0 y los `@Retryable`/`@CircuitBreaker` propios de Micronaut) y `QuarkusBenchmark` (Quarkus 3.40.1, las anotaciones de SmallRye Fault Tolerance y decoradores de Resilience4j construidos en un bean). Los beans de resilience4cata son las subclases generadas que crea cada integración. Nuevo: `f6e9097`. El mismo método que arriba (`infra/bench.sh`, `c7g.xlarge`, 3 forks; calibración 20.48–20.53 ns en 19 y 10 máquinas, dos ejecuciones). La configuración es la de los benchmarks de core (retry de 3 intentos sin espera, ventana del breaker de 100 llamadas, bulkhead de 1000 sin espera, rate limiter que nunca se agota, timeout de 1 s); cada setup comprueba que cada instancia de Resilience4j participa en su llamada, para que un interceptor ausente no parezca uno rápido (notas de equidad en el Javadoc de cada benchmark). El bean sin políticas cuesta 0.5–1.6 ns en todos los frameworks.

**Beans de framework**, ns/op con 1 / 4 hilos, contra el rival más rápido en ese framework (B/op con un hilo: resilience4cata asigna 0 B en todas las filas):

| Llamada | Spring: resilience4cata | Spring: Resilience4j | Micronaut: resilience4cata | Micronaut: rival más rápido | Quarkus: resilience4cata | Quarkus: rival más rápido |
|---|---:|---:|---:|---:|---:|---:|
| retry, el primer intento funciona | **1.1 / 1.1** | 1346.0 / 1530.9 | **1.1 / 1.0** | 104.8 / 100.4 (R4j) | **1.1 / 1.1** | 22.9 / 51.5 (R4j) |
| retry, un fallo | **6.1 / 6.7** | 5068.3 / 6007.2 | **10.2 / 9.3** | 959.5 / 1758.8 (R4j / Micronaut) | **6.2 / 6.3** | 471.3 / 568.4 (R4j) |
| circuit breaker | **1.5 / 1.4** | 1737.0 / 2142.5 | **1.5 / 1.5** | 304.5 / 1500.7 (R4j) | **1.5 / 1.5** | 101.6 / 897.6 (R4j) |
| circuit breaker abierto | **2.3 / 2.3** | 4174.2 / 4444.6 | **2.3 / 2.3** | 1127.4 / 1316.6 (R4j) | **2.3 / 2.3** | 355.9 / 452.7 (R4j) |
| bulkhead | **20.4 / 280.4** | 1687.7 / 4411.2 | **20.7 / 279.9** | 490.2 / 2797.8 (R4j) | 20.4 / **270.2** | 20.3 / 460.8 (R4j) |
| rate limiter | **42.0 / 184.4** | 1481.8 / 3956.2 | **42.0 / 181.7** | 141.9 / 629.8 (R4j) | **42.0 / 180.6** | 66.7 / 270.2 (R4j) |
| timeout, síncrono | — | — | — | — | **24.2 / 23.2** | 1510.2 / 2246.9 (FT) |
| timeout, future completado | **3.7 / 3.7** | 3632.2 / 8404.7 | **4.2 / 4.2** | 27816.7 / 17510.6 (R4j) | **3.7 / 3.7** | 444.1 / 1194.5 (R4j) |
| retry + breaker + rate limiter + bulkhead | **62.1 / 289.6** | 6104.4 / 8317.4 | **62.1 / 268.2** | 1117.9 / 3474.8 (R4j) | **62.0 / 329.3** | 217.2 / 1067.9 (R4j) |

- **Spring:** los aspectos de resilience4j-spring-boot4 cuestan 1.3–6 µs y 1.6–6.3 KB por llamada: su pointcut es dinámico, y evaluarlo carga una clase por nombre (`Class.forName`) en cada llamada. La subclase de resilience4cata es un override normal, así que un bean de Spring cuesta lo que cuesta la política en los benchmarks de core.
- **Micronaut:** los interceptores de resilience4j-micronaut cuestan 100 ns–1.1 µs; los `@Retryable` y `@CircuitBreaker` propios de Micronaut cuestan 1.0–1.8 µs y 2.3–3.6 KB (`micronautRetry`, `micronautCircuitBreaker`). El timeout de Resilience4j a través del interceptor varía entre forks (27.8 ± 23.1 µs).
- **Quarkus:** los interceptores de Fault Tolerance cuestan 0.3–1.9 µs y 0.6–2.2 KB por llamada; los decoradores de Resilience4j, llamados a mano desde un bean sin ningún interceptor, son el rival más rápido en todas las filas salvo el timeout síncrono (Resilience4j no tiene). Su bulkhead (dos atómicos, como el nuestro) empata con un hilo: 20.3 ± 0.0 contra 20.4 ± 0.1.

**Los demás benchmarks**, las mismas filas de las secciones de arriba, repetidas contra la variante más rápida de Resilience4j (`LockFree`, `Synchronized`, `NoSleep`) o el limitador de Netflix: 156 casos comparables entre esta ejecución y los benchmarks de framework, 150 ganados. Los otros seis son el bulkhead de Quarkus con un hilo (arriba) y los cinco de abajo; el bulkhead con espera permitida es una victoria por poco con un hilo y un empate con cuatro, así que también aparece:

| Benchmark | resilience4cata | Rival más rápido | Por qué |
|---|---:|---:|---|
| `HedgeBenchmark` el hedge se dispara (espera de 1 ms), 1 / 4 hilos | 2114.7 / 2116.6 | **1067.6 / 1069.4** | los ticks gruesos de `TimeoutTimer`: nunca antes, hasta ~2 ticks tarde, así que un hedge de 1 ms empieza tras ~2 ms |
| `BulkheadBenchmark` hueco libre, 1 hilo | 20.5 ± 0.0 | **20.4 ± 0.0** | los dos son dos atómicos: el suelo del hardware |
| `BulkheadBenchmark` con espera permitida, 1 / 4 hilos | **18.9** / 427.0 ± 85.1 | 20.4 / 445.6 ± 52.6 | empate con cuatro hilos |
| `FluxBenchmark` bulkhead, 4 hilos | 740.4 ± 83.9 | 688.2 ± 38.6 | dentro del error (309 B contra 203 B) |
| `FluxBenchmark` rate limiter, 1 hilo | 256.6 ± 22.9 | 234.2 ± 1.0 | dentro del error (296 B contra 248 B) |

## Esperas del hedge a su hora (2026-11-01, AWS Graviton3) :id=hedge-precision

Base: `04e045e` (main). Nuevo: `7c9f25f`: la espera de un hedge va a una lane precisa de `TimeoutTimer`; quien llama pasa su inicio (una lectura del reloj), el plazo es `inicio + delay`, y el thread del timer despierta en el plazo más cercano de esas lanes en vez de solo en el siguiente tick. El mismo método que arriba (`infra/bench.sh`, `c7g.xlarge`; tres ejecuciones, las dos últimas con 6 forks; calibración 20.49–20.54 ns). ns/op con 1 / 4 hilos (µs para el hedge que se dispara):

| Benchmark | Base | Nuevo | Resilience4j |
|---|---:|---:|---:|
| el hedge se dispara (espera de 1 ms), µs | 2113.5 / 2116.8 | **1059.6 / 1067.7** | 1067.3 / 1070.5 |
| el primer intento sigue en curso cuando la llamada vuelve | 149.9 / 280.3 | 179.4 / 259.1 | 3667.7 / 5441.8 |
| lo mismo, sin presupuesto | 152.4 / 256.7 | 180.1 / 268.7 | — |
| el primer intento ya terminó | 9.4 / 9.7 | 9.5 / 9.7 | — |

- **El hedge que se dispara** empezaba hasta dos ticks del timer tarde: con una espera de 1 ms el tick es de 1 ms, el timer tomaba la entrada hasta un tick después de la llamada y luego esperaba la espera entera, así que en este bucle cerrado cada llamada pagaba las dos cosas (2.1 ms). Ahora sale tras la espera más lo que tarda en despertar el thread, como el `ScheduledThreadPoolExecutor` de Resilience4j: 0.7% más rápido con un hilo, 0.3% con cuatro (ahí dentro del error). Ninguna de las dos librerías puede bajar más: las dos esperan la espera y lo que tarda el sistema operativo en despertar.
- **El precio es una lectura del reloj** cuando el primer intento sigue en curso al volver la llamada, unos 29 ns con un hilo (con cuatro el cambio queda dentro del error). Un intento ya terminado no lee el reloj. Sigue unas 20× más rápido que `resilience4j-hedge`.
- **Los timeouts async no se movieron** (`AsyncBenchmark.resilience4cataTimeout*`, `TimeoutBenchmark` y los timeouts de `ReactorBenchmark` y `FluxBenchmark`: dentro de ±5%). Una primera versión tomaba cada bandeja de la más vieja a la más nueva invirtiéndola, lo que hacía que el thread del timer recorriera cada bandeja dos veces: `AsyncBenchmark.resilience4cataTimeoutPending` con cuatro hilos pasó de 436 a 514 ns en dos ejecuciones, porque el thread del timer comparte los cuatro núcleos con los hilos del benchmark. Ahora solo se reordenan las entradas precisas, y las normales se toman en una sola pasada como antes (455.0 ± 61.1 → 437.1 ± 36.7).

## Streams Flux: un objeto menos por intento, sin copia por capa (2026-11-01, AWS Graviton3) :id=flux-ended

Base: `04e045e` (main). Nuevo: `b6d6ac4`: un intento de `Flux` es su propio suscriptor (un objeto en vez de dos), y un stream que terminó durante su suscripción pasa por todas las capas de políticas como un único stage compartido e inmutable (`Elements.ended()`) en vez de una copia completada por capa; el timeout, `Pipeline` y la frontera del intento lo reconocen. El mismo método que arriba (`infra/bench.sh`, `c7g.xlarge`, 3 forks en 19 máquinas; las filas del bulkhead, el rate limiter y resilience4j repetidas con 6 forks, que son las que se muestran para ellas; calibración 20.47–20.53 ns). ns/op con 1 / 4 hilos, B/op del fork típico con un hilo:

| `FluxBenchmark` | Base | Nuevo | Base B/op | Nuevo B/op | Resilience4j |
|---|---:|---:|---:|---:|---:|
| circuit breaker | 189.2 / 204.0 | **182.8 / 200.5** | 288 | 264 | 272.2 / 1401.7 |
| bulkhead | 211.1 / 762.2 | **194.6 / 702.8** | 288 | 264 | 267.7 / 721.0 |
| rate limiter | 239.8 / 376.7 | **222.5 / 348.2** | 283 | 264 | 229.2 / 843.0 |
| retry, el primer intento funciona | 249.7 / 232.3 | 252.8 / 222.7 | 392 | 392 | 1202.0 / 1277.3 |
| timeout | 676.9 / 683.9 | **665.7 / 666.2** | 384 | 360 | 29051.8 / 63827.3 |
| retry + breaker + timeout + bulkhead | 787.8 / 1023.1 | **751.3 / 928.8** | 616 | 512 | 31170.0 / 61439.4 |
| la misma pila, `FluxPipelineOperator` | 822.6 / 1047.2 | **778.6 / 975.3** | 752 | 648 | — |

- **Los dos casos de `Flux` que estaban dentro del error** en [la comparación completa](#frameworks) ahora van por delante: el rate limiter con un hilo por un 3% (los forks de Resilience4j midieron 234 ns salvo uno de 205 ns), y el bulkhead con cuatro hilos por un 2.5%, todavía dentro de las dos barras de error (nuestros forks 592–804 ns, los de Resilience4j 695–742 ns: los dos pagan un contador compartido bajo contención, como en los métodos `Mono`). El bulkhead con un hilo es 1.4× más rápido.
- **Bytes**: 24 B menos por stream para cada política sola, 104 B para las pilas. Un stream todavía asigna 27–48 B más que el operador de resilience4j-reactor para un breaker, un bulkhead o un rate limiter (su `Flux`, la suscripción de la llamada, el intento y las lambdas de las capas, contra un suscriptor de operador), y mucho menos en cuanto entra un retry o un timeout.
- **Sin cambios:** los streams pendientes y largos, el retry (su intento ya se saltaba la frontera para un stream que terminó), y todas las filas de `ReactorBenchmark` (`Mono`) y `AsyncBenchmark`, dentro del error. Una primera ejecución mostró el rate limiter de `Flux` con cuatro hilos un 10% más lento y el retry de `Mono` hasta un 10% más lento, cada uno por uno o dos forks lentos; con seis forks los dos fueron un 8% más rápidos y sin cambios. El adaptive limit síncrono con cuatro hilos (`AdaptiveLimitBenchmark.resilience4cata`, código que este cambio no toca) midió +40% en esa ejecución y +6% con seis forks (342.3 ± 43.6 → 364.2 ± 45.2), mientras el bulkhead normal de al lado se movió −12%: las filas con cuatro hilos ahí varían así de una ejecución a otra.

## Un bulkhead con espera con los atómicos del bulkhead sin espera (2026-11-01, AWS Graviton3) :id=bulkhead-semaphore

Base: `410a649` (main). Nuevo: `6395eb1`: con `maxWait > 0` el bulkhead usaba `java.util.concurrent.Semaphore`, cuyos `tryAcquire` y `release` son loops de compare-and-set con barrera completa sobre el estado de AQS; ahora usa `BulkheadSemaphore`, cuyos permisos son un contador con padding que se toma con una lectura opaca y un compare-and-set con acquire, como sin espera, mientras `AbstractQueuedSynchronizer` solo encola y estaciona a los threads que esperan. Liberar es una suma volátil seguida del aviso a la cola. El mismo método que arriba (`infra/bench.sh`, `c7g.xlarge`, 6 forks en 8 máquinas; calibración 20.48–20.51 ns). ns/op con 1 / 4 hilos:

| Benchmark | Base | Nuevo | Resilience4j |
|---|---:|---:|---:|
| `BulkheadBenchmark`, con espera | 18.9 / 385.1 | **18.6 / 209.7** | 20.1 / 475.4 |
| `BulkheadBenchmark`, sin espera (código sin cambios) | 20.5 / 263.9 | 20.5 / 257.4 | 20.0 / 430.4 |
| bulkhead de `AsyncBenchmark` (sin espera) | 28.4 / 321.2 | 28.5 / 329.2 | 40.9 / 590.3 |
| bulkhead de `QuarkusBenchmark` (sin espera) | 20.4 / 275.0 | 20.4 / 278.7 | 20.3 / 467.3 |

- **Con cuatro hilos el bulkhead con espera es 1.8× más rápido que antes**, y 2.3× más rápido que el `SemaphoreBulkhead` de Resilience4j, con el que empataba (los dos usaban los atómicos con barrera completa de AQS sobre un estado compartido).
- **El bulkhead con espera ahora es más rápido que el sin espera** (18.6 contra 20.5 ns, 210 contra 257 ns), aunque los dos toman un slot igual. La única diferencia que queda es cómo lo devuelven: un `getAndAdd` volátil con espera, un `getAndAddRelease` sin ella.
- Los bytes no cambian (0 B síncrono). Los bulkheads sin espera no cambian, dentro del error.

## Slots devueltos con una suma volátil (2026-11-01, AWS Graviton3) :id=release-counters

El bulkhead sin espera y el adaptive limit devolvían un slot con `getAndAddRelease`, el atómico más débil que es correcto ahí; ahora usan un `getAndAdd` volátil (`95aa67a`). El atómico más fuerte resultó más rápido. Salió del [bulkhead con espera](#bulkhead-semaphore), que devuelve con una suma volátil y se había vuelto más rápido que el bulkhead sin espera. Por qué la variante release es más lenta en Graviton3 no se verificó. Dos ejecuciones (`infra/bench.sh`, `c7g.xlarge`, 6 forks): las filas async, `Mono`, `Flux` y de framework contra `a0139b2` en 8 máquinas on-demand; las filas síncronas, del adaptive limit y de `Pipeline` de una ejecución cuya base fue `410a649`, cuyo código solo difiere de `a0139b2` en los atajos de `Flux` y async, que esas filas no usan. El benchmark de calibración es este bulkhead, así que ahora mide 17.3 ns en vez de 20.5. ns/op con 1 / 4 hilos:

| Benchmark | Base | Nuevo | Resilience4j |
|---|---:|---:|---:|
| `BulkheadBenchmark`, sin espera | 20.5 / 259.0 | **17.3 / 195.5** | 20.4 / 347.6–450.3 |
| bulkhead de `QuarkusBenchmark` | 20.4 / 264.1 | **17.2 / 198.6** | 20.3 / 381.4–467.5 |
| bulkhead de `SpringBenchmark` | 20.4 / 278.8 | **17.2 / 197.4** | 1696.8 / 3934.1 |
| bulkhead de `MicronautBenchmark` | 20.8 / 276.5 | **17.3 / 264.3** | 496.2 / 2760.2 |
| bulkhead de `FluxBenchmark` | 195.2 / 737.4 | **191.3 / 537.5** | 257.2 / 729.3 |
| bulkhead de `ReactorBenchmark` | 126.3 / 518.2 | **122.8 / 464.3** | 157.2 / 686.0 |
| bulkhead de `AsyncBenchmark` | 28.4 / 346.0 | **25.4** / 359.5 | 40.9 / 510.5 |
| pila de `AsyncBenchmark` | 91.8 / 410.6 | **87.8 / 343.5** | 990.9 / 1766.5 |
| `AdaptiveLimitBenchmark` síncrono | 86.1 / 345.3 | **83.2 / 289.8** | 118.0 / 1068.6 (Netflix) |
| `AdaptiveLimitBenchmark` async | 94.7 / 441.9 | **92.2 / 369.5** | — |
| `PipelineBenchmark` cuatro políticas, generado | 62.2 / 339.3 | **59.7 / 268.1** | 259.7 / 1253.0 |

- **Los dos últimos empates ahora son victorias**: el bulkhead con un slot libre con un hilo, llamado directamente (17.3 contra 20.4 ns) y en Quarkus (17.2 contra 20.3 ns), que [la comparación completa](#frameworks) contaba como empates en el suelo del hardware. El suelo no era el del hardware.
- **El bulkhead de `Flux` con cuatro hilos**, que solo iba por delante dentro del error tras [el cambio de Flux](#flux-ended), ahora es 1.4× más rápido (537.5 contra 729.3 ns).
- Filas dentro del error: el bulkhead async con cuatro hilos (+4%, ± 57 ns), y con cuatro hilos las filas de `Pipeline` que tienen un bulkhead (+6 a +8%, ± 12 a ± 38 ns, en la ejecución con la otra base). Las propias filas de Resilience4j se movieron hasta un 30% con cuatro hilos entre las dos revisiones, con el mismo código.

## Circuit breaker con tasas de fallos realistas (2026-11-02, AWS Graviton3) :id=failure-rates

Las cifras del breaker en el titular son los dos extremos: todas las llamadas salen bien (1.9 ns con cuatro threads) y una de cada diez falla (274 ns). La mayoría de los servicios sanos está en medio, así que `CircuitBreakerFailureRateBenchmark` hace fallar una llamada de cada 1 000 (0.1 %) o una de cada 100 (1 %), con la configuración de los benchmarks `*Mixed` (una ventana por conteo de 100 llamadas, evaluada tras 100, que abre al 50 %, la misma falla preasignada y sin stack trace en las dos librerías). Las filas sin fallos y de una de cada diez vienen de la misma corrida (`CircuitBreakerBenchmark`). Código posterior a 0.13.0 (`1ea4fc6`), ejecutado como las dos mitades de cada máquina (8 máquinas, `-f 6`; las mitades coinciden dentro del error, así que la tabla da su media), nanosegundos por llamada:

| Fallos | Threads | resilience4cata | Resilience4j `SYNCHRONIZED` | Resilience4j `LOCK_FREE` |
|---|---:|---:|---:|---:|
| ninguno | 1 | **1.9** | 89.9 | 134.6 |
| ninguno | 4 | **1.9** | 807.8 | 1708.3 |
| 0.1 % | 1 | **4.6** | 103.6 | 146.3 |
| 0.1 % | 4 | **11.2** | 1024.8 | 1596.8 |
| 1 % | 1 | **16.2** | 104.6 | 147.4 |
| 1 % | 4 | **65.4** | 1005.5 | 1592.0 |
| 10 % | 1 | **17.2** | 98.3 | 136.3 |
| 10 % | 4 | **278.0** | 939.6 | 1615.2 |

resilience4cata asigna 0 B en todas las filas; Resilience4j de 0 a 26 B (`SYNCHRONIZED`) y de 208 a 816 B (`LOCK_FREE`).

- **El costo sigue a cuántas veces la ventana contiene una falla** (deducido del código, no perfilado). Con una falla cada 1 000 llamadas, la ventana de 100 la contiene durante una décima parte de las llamadas; las otras nueve décimas son quiet, una lectura de campo cada una. Con una cada 100, la ventana siempre contiene una falla, así que cada llamada avanza el cursor compartido de la ventana; la mayoría encuentra su slot ya con un éxito y no escribe nada más. Con una cada diez, las fallas cambian de slot en casi cada vuelta, así que más llamadas reescriben un slot y los contadores compartidos.
- **La diferencia con Resilience4j con cuatro threads**: 91× al 0.1 %, 15× al 1 %, 3.4× al 10 %. El costo de Resilience4j casi no cambia con la tasa de fallos: registra cada llamada en cualquier caso.
- La única fila con dispersión: 1 % con cuatro threads, 63.1 y 67.6 ns en las dos mitades (forks de 57 a 74 ns), que es el cursor compartido con contención.

## Arreglos de la revisión previa a 1.0, y un timeout por virtual thread nuevo (2026-11-02, AWS Graviton3) :id=review-fixes

El [plan hacia 1.0](plan-1.0.md) (fase 3) arregló cuatro carreras encontradas en la revisión: un slot del bulkhead que quedaba libre mientras una llamada async esperaba, una ventana del adaptive limit leída como 1 ns cuando una franja retrocedía, el rate limiter que calculaba su espera con una lectura del reloj hecha antes de aparcar, y un timeout síncrono que borraba una interrupción que quien llama ya tenía. Base `9184cc5` contra `a307d4b`, 10 máquinas, `-f 6`, nanosegundos por llamada con uno y cuatro threads:

| Benchmark | Base | Nuevo |
|---|---:|---:|
| `RateLimiterBenchmark`, permisos libres | 41.7 / 187.0 | 41.7 / **183.6** |
| `RateLimiterBenchmark`, agotado | 34.6 / 34.8 | 34.6 / 34.8 |
| `BulkheadBenchmark`, modo con espera, libre | 18.7 / 204.8 | 18.6 / 209.9 |
| `BulkheadBenchmark`, libre | 17.3 / 205.9 | 17.3 / 208.1 |
| `AdaptiveLimitBenchmark` | 83.6 / 306.7 | 83.1 / 290.9 |
| `TimeoutBenchmark` | 23.8 / 23.6 | 23.8 / 23.5 |

- **El rate limiter vuelve a leer el reloj tras perder una carrera**, así que una llamada con contención ya no espera desde un tiempo viejo. La lectura extra solo está en el camino que ya aparcó: con cuatro threads, 183.6 contra 187.0 ns (forks 182.9–184.0 contra 185.5–188.8).
- Los demás arreglos están en caminos fríos (una espera síncrona que se rinde, una ventana que termina, un timeout que salta). Las filas del bulkhead con cuatro threads se movieron +1 % y +3 %, el tamaño del ruido en la misma corrida: el bulkhead de Resilience4j, sin cambios, se movió +3 % y +9 %.

**Un timeout síncrono con un virtual thread nuevo por llamada** (`VirtualThreadTimeoutBenchmark`, nuevo): cada llamada arranca un virtual thread, hace la llamada con timeout en él y lo espera, así que cada llamada es la primera de su thread y lo registra en el watchdog (un objeto `ThreadScopes` y una inserción en la cola compartida del watchdog; un thread muerto se olvida en el siguiente tick).

| Threads | Thread, llamada directa | Thread, llamada con `@Timeout` | Diferencia |
|---:|---:|---:|---:|
| 1 | 9291 ns, 487 B | 9254 ns, 760 B | ninguna medible, +273 B |
| 4 | 9274 ns, 443 B | 10069 ns, 711 B | +795 ns (+8.6 %), +268 B |

Arrancar un virtual thread domina. Con cuatro threads arrancando a la vez, el timeout añade unos 0.8 µs a cada uno, muy probablemente por la cola compartida por la que pasan los registros (deducido, no perfilado). En un thread que hace varias llamadas con timeout solo paga la primera.

## Las filas de la portada sobre la release candidate (2026-11-02, AWS Graviton3) :id=release-candidate

Las cuatro comparaciones de la portada, medidas otra vez sobre el código de 1.0.0-RC1 (`439ba5c`; el commit del release solo cambia la versión), para que salgan todas de una misma corrida. Cada benchmark se ejecutó como las dos mitades de cada máquina (8 máquinas, `-f 6`); la tabla da la media de las mitades, nanosegundos y bytes por llamada:

| Escenario | Threads | resilience4cata | Resilience4j 2.4.0 |
|---|---:|---:|---:|
| Retry, el primer intento sale bien | 1 | **1.4 ns**, 0 B | 22.9 ns, 0 B |
| Retry, el primer intento sale bien | 4 | **1.3 ns**, 0 B | 23.0 ns, 0 B |
| Circuit breaker, todas las llamadas salen bien (`SYNCHRONIZED` en Resilience4j) | 1 | **1.9 ns**, 0 B | 89.9 ns, 0 B |
| Circuit breaker, todas las llamadas salen bien | 4 | **1.9 ns**, 0 B | 849.5 ns, 2 B |
| Timeout síncrono (Resilience4j: `TimeLimiter` + executor) | 1 | **23.6 ns**, 0 B | 8907.6 ns, 183 B |
| Timeout síncrono | 4 | **23.6 ns**, 0 B | 9976.8 ns, 151 B |
| Bulkhead, slots libres | 1 | **17.3 ns**, 0 B | 20.1 ns, 0 B |
| Bulkhead, slots libres | 4 | **192.3 ns**, 0 B | 410.8 ns, 0 B |

- El retry en un thread difirió entre las dos mitades, con el mismo código: de 1.42 a 1.54 ns en una, de 1.25 a 1.28 ns en la otra, cada una estable en sus seis forks. Un efecto de layout entre ejecuciones de la JVM; la tabla da la media, 1.4 ns. El titular de 0.1.0 midió 1.2 ns.
- El timeout síncrono mide 23.6 ns, como en [la corrida posterior al MVP](#clases-anotadas-genéricos-overrides-de-config-bulkhead-con-ticker-2026-10-24-aws-graviton3) (23.7 ns); los 22.2 ns del titular de 0.1.0 no se han vuelto a ver.
- Con cuatro threads, el bulkhead (192.3 ns) y el de Resilience4j (forks de 361 a 528 ns) tienen la dispersión habitual de la contención.

## Las filas de la portada con 1, 4, 8 y 16 threads (2026-12-10, AWS Graviton3) :id=landing-threads

Las cuatro comparaciones de la portada con 1, 4, 8 y 16 threads, sobre el código de `main` antes de 1.4.0 (`3e20f0e`), contra Resilience4j 2.4.0. Corrieron en máquinas `c7g.4xlarge`: 16 núcleos Graviton3 sin SMT, con el mismo reloj fijo que las `c7g.xlarge` de las otras secciones, para que 16 threads tengan 16 núcleos reales (en 4 núcleos, 8 y 16 threads medirían el planificador del sistema operativo). Cada benchmark corrió como las dos mitades de su máquina (7 máquinas, `-f 6`, 5 × 1 s de calentamiento y de medición, `-prof gc`); la tabla da la media de las mitades, en nanosegundos y bytes por llamada. Calibración (`BulkheadBenchmark.resilience4cataFree`, 1 thread): de 17.30 a 17.34 ns en las 7 máquinas (0.2 % de dispersión).

```bash
TF_VAR_instance_type=c7g.4xlarge MACHINES=7 SPOT_MACHINES=3 THREADS=1,4,8,16 JMH_OPTIONS="-prof gc -f 6" \
  infra/bench.sh 3e20f0e 3e20f0e '^(RetryBenchmark[.]resilience4(cata|j)Success|CircuitBreakerBenchmark[.]resilience4(cataSuccess|jSynchronizedSuccess|jLockFreeSuccess)|TimeoutBenchmark[.]resilience4(cata|j)|BulkheadBenchmark[.]resilience4(cata|j)Free)$'
```

| Escenario | Threads | resilience4cata | Resilience4j 2.4.0 |
|---|---:|---:|---:|
| Retry, el primer intento sale bien | 1 | **1.3 ns**, 0 B | 22.9 ns, 0 B |
| Retry, el primer intento sale bien | 4 | **1.3 ns**, 0 B | 22.9 ns, 0 B |
| Retry, el primer intento sale bien | 8 | **1.3 ns**, 0 B | 22.9 ns, 0 B |
| Retry, el primer intento sale bien | 16 | **1.3 ns**, 0 B | 23.0 ns, 0 B |
| Circuit breaker, todas las llamadas salen bien (`SYNCHRONIZED` en Resilience4j) | 1 | **1.9 ns**, 0 B | 89.7 ns, 0 B |
| Circuit breaker, todas las llamadas salen bien (`SYNCHRONIZED` en Resilience4j) | 4 | **1.9 ns**, 0 B | 872.7 ns, 2 B |
| Circuit breaker, todas las llamadas salen bien (`SYNCHRONIZED` en Resilience4j) | 8 | **1.9 ns**, 0 B | 1768.0 ns, 2 B |
| Circuit breaker, todas las llamadas salen bien (`SYNCHRONIZED` en Resilience4j) | 16 | **1.9 ns**, 0 B | 3428.7 ns, 2 B |
| Timeout síncrono (Resilience4j: `TimeLimiter` + executor) | 1 | **22.5 ns**, 0 B | 9008.7 ns, 196 B |
| Timeout síncrono (Resilience4j: `TimeLimiter` + executor) | 4 | **22.7 ns**, 0 B | 6984.9 ns, 183 B |
| Timeout síncrono (Resilience4j: `TimeLimiter` + executor) | 8 | **22.7 ns**, 0 B | 7343.3 ns, 178 B |
| Timeout síncrono (Resilience4j: `TimeLimiter` + executor) | 16 | **22.7 ns**, 0 B | 15626.8 ns, 181 B |
| Bulkhead, lugares libres | 1 | **17.3 ns**, 0 B | 20.1 ns, 0 B |
| Bulkhead, lugares libres | 4 | **199.5 ns**, 0 B | 437.8 ns, 0 B |
| Bulkhead, lugares libres | 8 | **503.1 ns**, 0 B | 1672.5 ns, 0 B |
| Bulkhead, lugares libres | 16 | **1051.3 ns**, 0 B | 6365.0 ns, 0 B |

- El retry, el breaker y el timeout de resilience4cata tardan lo mismo de 1 a 16 threads: 1.3 ns, 1.9 ns y de 22.5 a 22.7 ns.
- Los dos bulkheads comparten un contador entre los threads, así que ambos crecen con ellos. Los forks de Resilience4j con 16 threads fueron de 1.9 a 8.3 µs (mitades de 5684.6 y 7045.5 ns): su media ahí es el número menos estable de la corrida.
- El breaker de Resilience4j en su modo lock-free por defecto, como referencia: 134.8 ns, 208 B con 1 thread; 1695.4 ns, 754 B con 4; 4412.3 ns, 958 B con 8; 18574.5 ns, 957 B con 16. La portada compara con `SYNCHRONIZED`, el modo más rápido de Resilience4j aquí con cualquier número de threads.
- Estos números no son comparables con las secciones de `c7g.xlarge`: con cuatro threads, el `TimeLimiter` de Resilience4j tarda 7.0 µs aquí y 10.0 µs en [la corrida de la release candidate](#release-candidate), probablemente porque ahí los threads de su executor compiten con los del benchmark por 4 núcleos (no medido).

## Percentiles con contención (2026-11-12, AWS Graviton3) :id=percentiles

Las demás secciones dan el tiempo medio por llamada, que esconde las colas. Aquí los mismos `RateLimiterBenchmark` y `BulkheadBenchmark` corrieron en el modo `SampleTime` de JMH, que mide llamadas individuales: `MACHINES=6 JMH_OPTIONS="-bm sample" infra/bench.sh HEAD HEAD '^(RateLimiterBenchmark|BulkheadBenchmark)[.]'` sobre `580a090`, 6 `c7g.xlarge`, 3 forks por benchmark y número de threads, cada corrida como las dos mitades de su máquina (la tabla da la media de las mitades; entre 1,2 y 2,2 millones de llamadas medidas por fila con cuatro threads).

Cómo leerla:

- **Cada valor incluye unos 34 ns de medición.** Cada llamada muestreada se mide con dos lecturas del reloj: la fila `baseline` (el servicio llamado directamente, sin política) tiene una mediana de 34 ns, donde el modo de tiempo medio mide alrededor de 1 ns. Compara las filas entre sí, no con las medias de las demás secciones.
- **Un p99.99 de 2 a 6 µs es la máquina**, no la librería: el baseline también lo tiene (una interrupción, un safepoint del JIT o del GC). Las muestras más grandes, unos 10 ms con cuatro threads, también están en el baseline, y quedan fuera.
- **Bucle cerrado**, como en todas las demás secciones: cada thread vuelve a llamar en cuanto vuelve su llamada, así que una llamada detenida retrasa las siguientes de ese thread en lugar de acumular más llamadores. Una corrida en bucle abierto (llamadas iniciadas a una tasa fija, latencia contada desde el inicio planeado) no se ha hecho todavía.

Cuatro threads, un limiter o bulkhead compartido:

| Escenario | Librería | p50 | p90 | p99 | p99.9 | p99.99 | Media |
|---|---|---:|---:|---:|---:|---:|---:|
| Sin política (`baseline`) | — | 34 ns | 35 ns | 46 ns | 52 ns | 3,5 µs | 54 ns |
| Rate limiter, permisos libres | resilience4cata | 78 ns | 81 ns | 160 ns | **110 µs** | 320 µs | 539 ns |
| | Resilience4j 2.4.0 | 100 ns | 102 ns | 167 ns | 910 µs | 8,4 ms | 4,4 µs |
| Rate limiter, agotado (todo rechazado) | resilience4cata | 74 ns | 76 ns | 78 ns | 81 ns | 3,9 µs | 96 ns |
| | Resilience4j 2.4.0 | 431 ns | 488 ns | 56,7 µs | 224 µs | 387 µs | 2,1 µs |
| Bulkhead, slots libres | resilience4cata | 348 ns | 410 ns | 526 ns | 555 ns | 5,9 µs | 373 ns |
| | Resilience4j 2.4.0 | 540 ns | 784 ns | 1,1 µs | 1,8 µs | 6,2 µs | 605 ns |
| Bulkhead, con espera, slots libres | resilience4cata | 354 ns | 477 ns | 544 ns | 716 ns | 5,4 µs | 407 ns |
| | Resilience4j 2.4.0 | 576 ns | 850 ns | 1,5 µs | 3,1 µs | 7,6 µs | 643 ns |
| Bulkhead, lleno (todo rechazado) | resilience4cata | 36 ns | 38 ns | 47 ns | 54 ns | 2,8 µs | 48 ns |
| | Resilience4j 2.4.0 | 297 ns | 316 ns | 348 ns | 1,9 µs | 15,3 µs | 347 ns |

- **El rate limiter con contención tiene la cola que las medias escondían.** Entre el 0,1 % y el 1 % de las llamadas pierden la carrera por el `tat` compartido, aparcan 1 ns y esperan 110 µs o más (p99.9), hasta 320 µs (p99.99); la media de 539 ns son sobre todo esas llamadas. Es más que los 50 µs de holgura del temporizador que esperaba [la sección del rate limiter](#rate-limiter-1-y-4-threads-2026-10-24). El `AtomicRateLimiter` de Resilience4j también aparca a los que pierden, y su cola es 8× más larga en p99.9 (910 µs) y 26× en p99.99 (8,4 ms). Solo pasa cuando las llamadas admitidas llegan más rápido de lo que la línea de caché compartida se mueve entre núcleos, aquí cuatro threads que no hacen otra cosa.
- **Un limiter agotado no tiene cola**: un rechazo solo lee, así que cada percentil hasta p99.9 está a menos de 30 ns de su mediana. Los rechazos de Resilience4j escriben su estado compartido y aparcan al perder una carrera: 56,7 µs en p99.
- **Los bulkheads no tienen cola de park**: un slot se toma con un compare-and-set y se devuelve con una suma, y nadie aparca mientras hay slots libres. El p99.9 de resilience4cata es 555 ns (716 ns con espera), el de Resilience4j 1,8 µs (3,1 µs).
- **Los rechazos de un bulkhead lleno se quedan en el baseline** en resilience4cata (mediana de 36 ns, una lectura y una excepción preasignada). El de Resilience4j llega a 1,9 µs en p99.9 (no investigado).

Con un thread nadie aparca. Las filas de resilience4cata se quedan a menos de 10 ns de su mediana hasta p99.9 (rate limiter 80 → 88 ns, bulkhead 54 → 62 ns). Las de Resilience4j hacen lo mismo mientras las llamadas pasan, y llegan a 1,5–1,9 µs en p99.9 en sus rechazos (su rate limiter asigna unos 550 B por rechazo, [arriba](#rate-limiter-1-y-4-threads-2026-10-24)).

## Servicios con límite de CPU (2026-11-15, AWS Graviton3) :id=cpu-limit

El piloto (`pilot/README.md`: servicios Spring Boot, Micronaut y Quarkus con 1.0.0-RC4 de Maven Central, 10 minutos de carga k6 a 1500 pedidos por segundo con el backend caído un minuto y lento otro, una `c7g.4xlarge`, JDK 25) corrió tres veces: sin límite, y con cada servicio limitado a 1 y a 0,5 núcleo (`CPU=<núcleos> pilot/run.sh aws`). El límite es una cuota de cgroup v2 con un periodo de 100 ms, lo que fija un `limits.cpu` de Kubernetes; los hilos del servicio corren en 4 núcleos, así que puede gastar pronto la cuota de un periodo y queda congelado hasta el siguiente. Con el límite la JVM ve 1 procesador. Los servicios usan 0,34–0,42 núcleos de media fuera del primer minuto, cuando compila el JIT.

| | Sin límite | 1 núcleo | 0,5 núcleo |
|---|---|---|---|
| Periodos con throttling, primer minuto | – | 16–22 % | 67–99 % (hilos esperando 1,6–2,2 s por segundo) |
| Periodos con throttling, estable | – | 0 % | Spring 8 %, Micronaut 0 %, Quarkus 2 % |
| Interrupt más tardío de un `@Timeout` de 200 ms, tiempo en el método | 221,6–225,1 ms | hasta 1629 ms | hasta 4802 ms, todos en el primer minuto |
| Interrupt más temprano | 188 ms | 188 ms | 188 ms |
| Pedidos del primer minuto respondidos por un breaker abierto | 0 % | Spring 2,5 % | 2,9–35,9 % |

- **Un timeout solo llega tarde mientras el proceso está congelado.** Sin límite, el interrupt más tardío llegó dentro de los dos ticks del watchdog (25 ms para un timeout de 200 ms). Con 0,5 núcleo, todos los interrupts de más de 250 ms llegaron en el primer minuto, con el servicio congelado casi todo el tiempo: el hilo del watchdog y el interrumpido estaban congelados a la vez. Ninguno pasó de 250 ms en la fase estable. Ningún timeout saltó antes de tiempo en ninguna corrida.
- **Un arranque sin CPU abre el breaker**: las llamadas de verdad tardaron más de 200 ms, y un timeout cuenta como falla de la dependencia. El breaker se volvió a cerrar tras `waitInOpen` (5 s).
- **Las políticas respetaron sus límites en todas las corridas**: como mucho 40 llamadas en el bulkhead, los permisos del rate limiter, el breaker cerrado al final, nada pendiente dentro, un solo hilo de la librería, el heap estable.
- **Spring necesita más de medio núcleo con esta carga**: con 0,5 núcleo sus llamadas se hicieron lo bastante lentas como para llenar el bulkhead en la fase estable (1,4 % de los pedidos respondidos por el fallback del bulkhead, p99 de 318 ms). Micronaut y Quarkus pasaron todos los chequeos.

## Huella en una imagen nativa (2026-11-17, runner de GitHub) :id=native-footprint

Lo que resilience4cata añade a una imagen nativa: `./gradlew :native:footprint:footprint` (job `native (footprint)` del workflow `native`) construye las aplicaciones Spring Boot y Micronaut de los tests nativos (`native/spring`, `native/micronaut`: una clase anotada, una interfaz envuelta con fallback, métodos `Mono` y `Flux` de los dos estilos, configuración YAML, health, métricas de Micrometer, el endpoint) y las mismas fuentes sin la librería (`native/spring-plain`, `native/micronaut-plain`: compiladas sin el procesador, sin ningún módulo de resilience4cata en el class path, así que los mismos beans sin proteger). Las cuatro imágenes arrancan por turnos, 10 veces cada una. El arranque es el tiempo desde que se lanza el proceso hasta la primera respuesta a `GET /stock/abc`, una llamada que pasa por un retry y un circuit breaker en las aplicaciones con la librería. El RSS se mide con `ps` justo después de esa llamada, y otra vez después de 2000 peticiones desde 8 hilos a cinco endpoints. GraalVM CE para JDK 25.0.2, runner `ubuntu-24.04` (x86, 4 CPUs), Spring Boot 4.1.2, plataforma Micronaut 5.2.4. Medianas, con el rango de las 10 ejecuciones:

| Imagen | Tamaño | Arranque | RSS tras arrancar | RSS tras la carga |
|---|---:|---:|---:|---:|
| Spring Boot | 91,6 MB | 78 ms (73–129) | 122,5 MB | 149,8 MB (145,2–149,9) |
| Spring Boot sin resilience4cata | 89,7 MB | 67 ms (64–81) | 113,4 MB | 139,2 MB (139,1–139,3) |
| Micronaut | 79,3 MB | 32 ms (28–37) | 86,9 MB | 134,2 MB (133,6–134,7) |
| Micronaut sin resilience4cata | 77,3 MB | 27 ms (25–34) | 82,5 MB | 131,1 MB (130,9–131,6) |

La diferencia, con menos sin: **+1,9 MB de imagen** en las dos; **+11 ms (Spring Boot) y +5 ms (Micronaut) de arranque**; **+9,1 y +4,4 MB de RSS tras arrancar, +10,6 y +3,1 MB tras la carga**. La diferencia cubre todo lo que tienen las aplicaciones con la librería: core, config, la integración con el framework, el binding de Micrometer, el módulo reactor, las clases generadas y el estado de las políticas, y el trabajo de la primera llamada (las instancias del registry, la configuración leída del YAML). No se analizó en qué se va el RSS extra. Las cifras son de estas aplicaciones pequeñas; una aplicación más grande suma sus propias clases a los dos lados, así que la parte de la librería es menor. El RSS apenas varía entre ejecuciones, y el arranque unos pocos milisegundos.

## Cuentas y latencia de llamadas, 1.4.0 (2026-12-05, AWS Graviton3) :id=call-metrics

`recordCalls` y `recordLatency` ([diseño](design.md#call-metrics)), medidos con `infra/bench.sh` en 8 máquinas `c7g.xlarge` (JDK 21; el benchmark de calibración varió un 0.3 % entre ellas), `main` (`cda7ee0`) contra el cambio (`f4ec1da`). `CallStatsBenchmark` hace la misma llamada con éxito a través de un circuit breaker, un retry (el primer intento tiene éxito) y un timeout, con las dos claves desactivadas, con `recordCalls` y con `recordLatency`. ns/op:

| | Desactivado | `recordCalls` | `recordLatency` |
|---|---:|---:|---:|
| Circuit breaker, 1 / 4 hilos | 1.9 / 1.9 | 12.3 / 12.9 | 89.1 / 95.0 |
| Retry, 1 / 4 hilos | 1.3 / 1.3 | 12.2 / 13.0 | 89.0 / 98.1 |
| Timeout, 1 / 4 hilos | 22.6 / 22.7 | 30.9 / 34.7 | 106.0 / 111.9 |

- **Desactivado, nada cambia**: frente a `main`, éxito del breaker 1.8 → 1.8 ns, éxito del retry 1.4 → 1.3 ns, una llamada reintentada 6.8 → 6.6 ns, cuatro servicios con retry 3.9 → 3.9 ns, timeout 21.9 → 22.4 ns, y el breaker, el retry y el timeout asíncronos dentro de un 4 %, con 1 y 4 hilos; los mismos B/op (0 en síncrono, 24 y 48 en asíncrono).
- **Contar cuesta unos 11 ns por llamada**, con 1 o 4 hilos: una suma repartida, sin leer el reloj ni asignar nada. Un breaker que cuenta sigue saltándose su ventana en los éxitos mientras no tiene fallos (su estado quiet).
- **La latencia cuesta unos 87 ns más**: dos lecturas del reloj por llamada. Como escala, el breaker con ventana de tiempo, que lee el reloj una vez por llamada, cuesta 60 ns en estas máquinas. De ahí las dos claves: contar nunca paga el reloj.
- Como comparación, en las mismas máquinas: el circuit breaker de Resilience4j, que mide cada llamada, 135 ns (1 hilo) y 1613 ns (4 hilos); su retry, que cuenta cada llamada, 22.9 ns.
- En local, en un Apple M1, el reloj es más caro con contención: `recordLatency` costó unos 340 ns por llamada con 4 hilos (retry y timeout).

## Cuentas de intentos, 1.4.0 (2026-12-16, AWS Graviton3) :id=attempt-metrics

`recordAttempts` ([diseño](design.md#attempt-metrics)), medido con `infra/bench.sh` en 14 máquinas `c7g.xlarge` (JDK 21, 6 forks; el benchmark de calibración varió un 0.3 % entre ellas), `main` (`e496dbc`) contra el cambio (`90c6795`). `CallStatsBenchmark` ejecuta un retry (3 intentos, sin espera) con todas las claves desactivadas, con `recordCalls`, con `recordLatency`, con `recordAttempts` solo, y con `recordAttempts` y `recordLatency`: una llamada cuyo primer intento tiene éxito, en código generado y en un `Pipeline`, y una llamada cuyo primer intento falla (`retryOnce`). ns/op con 1 / 4 hilos, 0 B/op en todos los casos:

| | Desactivado | `recordCalls` | `recordLatency` | `recordAttempts` | `recordAttempts` + `recordLatency` |
|---|---:|---:|---:|---:|---:|
| El primer intento tiene éxito | 1.3 / 1.3 | 12.3 / 13.9 | 87.2 / 93.2 | 12.5 / 14.0 | 108.4 / 112.8 |
| Lo mismo, `Pipeline` | 2.1 / 2.1 | 12.7 / 13.8 | 87.5 / 93.7 | 13.1 / 16.6 | 108.8 / 113.2 |
| El segundo intento tiene éxito | 7.1 / 7.0 | 20.8 / 28.1 | 94.0 / 103.1 | 40.5 / 47.0 ± 6.1 | 203.0 / 228.5 |

- **Contar intentos cuesta lo mismo que contar llamadas:** una suma repartida por intento, unos 11 ns, sin leer el reloj. Una llamada que reintenta una vez hace dos sumas.
- **Medir su duración comparte las lecturas del reloj de la llamada** cuando el primer intento tiene éxito (unos 21 ns más que `recordLatency`, por las dos sumas del intento), y añade dos lecturas del reloj por cada intento reintentado, el final de uno y el inicio del siguiente: unos 109 ns más en estas máquinas para una llamada que reintenta una vez.
- **Desactivado, frente a `main`:** un retry cuyo primer intento tiene éxito 1.3 → 1.3 ns, en un pipeline con un circuit breaker 3.3 → 3.4 ns, generado 2.2 → 2.3 ns, cuatro políticas 59.5 → 59.5 ns, el retry asíncrono 8.8 → 8.5 ns, el stack asíncrono 68.5 → 67.9 ns, con los mismos bytes por llamada (0 en síncrono, 24 B y 128 B en asíncrono). Una llamada que reintenta una vez, que ahora lleva el inicio del intento a lo largo del bucle, 7.0 → 7.3 ns con un hilo y 7.1 → 7.7 ns con cuatro (el estilo subclase 6.0 → 6.2 y 6.4 ns).
- **Los stacks de seis políticas** (`PipelineBenchmark.*All`, un hilo) midieron 74 ns en `main` en todos los forks, y con el cambio 74 ns en algunos forks y 80 ns en la mayoría. El código compilado de `Pipeline.execute` y `Pipeline.retrying` tiene el mismo tamaño en los dos (3032 y 2904 bytes, Apple M1): está por encima del `InlineSmallCode` de C2, así que el que el bucle del benchmark les haga inline depende de si se compila antes que ellos, y en estas máquinas los forks del cambio perdieron esa carrera casi siempre. Con cuatro hilos, y con las políticas en otro orden, los dos quedan dentro del error.

## El atajo del retry asíncrono para etapas ya terminadas, 1.4.0 (2026-12-06 Apple M1, 2026-12-07 AWS Graviton3) :id=async-retry-done

El gate de allocations de CI a veces fallaba en `AsyncBenchmark.resilience4cataStack`: 208 B en todos los forks en vez de 152, en pull requests que no tocaban el runtime. Los 56 B eran el estado por llamada del retry asíncrono (`AsyncAttempts`), que se creaba aunque el primer intento ya hubiera terminado bien; solo quedaba fuera del heap cuando el JIT hacía inline del `whenComplete` de la etapa, y algunos forks en los runners x86 de dos núcleos de GitHub no lo hacían. Las demás políticas ya respondían a una etapa terminada con una copia completada ([0.11.0](#flux-and-done-stages)); desde la 1.4.0 el retry también, cuando no tiene classifier, así que nada queda en manos del JIT. Con el escape analysis apagado, el stack mide 160 B en vez de 240.

Medido en un Apple M1 (JDK 21), base → nuevo, ns/op con 1 / 4 hilos (3 forks; 5 para el stack con 4 hilos), o con 1 hilo y un fork para Reactor (bytes con un hilo):

| Benchmark | Base | New |
|---|---:|---:|
| `AsyncBenchmark` retry | 19.1 / 24.5 (48 B) | **9.7 / 16.0** (24 B) |
| `AsyncBenchmark` stack | 77.7 / 346.8 ± 2.8 (152 B) | 75.0 / 348.8 ± 2.9 (**112 B**) |
| `ReactorBenchmark` retry | 80.1 ± 2.3 (224 B) | 70.0 ± 15.6 (**176 B**) |
| `ReactorBenchmark` stack | 144.6 ± 4.5 (376 B) | **131.7 ± 6.9** (296 B) |
| `FluxBenchmark` retry | 154.2 ± 6.5 (392 B) | 158.9 ± 8.5 (**288 B**) |
| `FluxBenchmark` stack | 473.9 ± 130.8 (512 B) | 448.9 ± 7.4 (**408 B**) |

Medido de nuevo con `infra/bench.sh` en 12 máquinas `c7g.xlarge` (AWS Graviton3, JDK 21; el benchmark de calibración tuvo 0,3 % de dispersión entre ellas), `f481e81` (`main` antes del cambio) contra `d283054` (`main` con el cambio; también tiene los doce pull requests fusionados después, del #218 al #228; de ellos solo el #218 cambió `RetryPolicy`, al mover el cálculo del backoff a un método compartido que no ejecuta una llamada cuyo primer intento sale bien, y ninguno cambió el módulo `reactor`), 3 forks, ns/op con 1 / 4 hilos (bytes por llamada):

| Benchmark | Base | New |
|---|---:|---:|
| `AsyncBenchmark` retry | 25.2 / 26.0 (48 B) | **8.8 / 9.2** (24 B) |
| `AsyncBenchmark` stack | 88.9 / 384.4 ± 63.5 (152 B) | **68.2** / 351.2 ± 40.6 (**128 B**) |
| `ReactorBenchmark` retry | 129.4 / 126.2 ± 6.4 (200 B) | **112.1 / 113.1** (**176 B**) |
| `ReactorBenchmark` stack | 199.1 / 503.5 ± 49.5 (339–376 B) | **172.4 ± 5.9** / 529.1 ± 13.0 (280–296 B) |
| `FluxBenchmark` retry | 260.3 ± 15.5 / 226.8 ± 42.1 (328–392 B) | **222.4 / 190.2 ± 9.9** (275–288 B) |
| `FluxBenchmark` stack | 758.6 ± 9.1 / 872.9 ± 23.5 (483–512 B) | **703.8** / 851.2 ± 17.7 (395–408 B) |

- **El retry es unas tres veces más rápido** en Graviton3 (el doble en el M1) cuando el primer intento ya terminó bien, y asigna un future en vez de dos.
- **El stack y los métodos `Mono` y `Flux`** asignan 24-104 B menos por llamada, y en Graviton3 tardan 7-15 % menos con un hilo. Con cuatro hilos los stacks quedan dentro del error.
- **Los presupuestos de allocations** del retry y el stack de `Mono` y `Flux` bajaron al fork más alto medido en Graviton3, en el M1 y en 12 ejecuciones del gate de CI (36 forks): `ReactorBenchmark` retry 280 → 200 B y stack 424 → 296 B, `FluxBenchmark` retry 392 → 312 B y stack 512 → 432 B.
- Un primer intento todavía pendiente, o un retry con classifier, sigue el camino de antes.

## Historial de eventos, 1.4.0 (2026-12-06 Apple M1, 2026-12-07 AWS Graviton3) :id=event-history

`EventHistoryBenchmark`: un retry cuyo primer intento falla, que publica un evento `Retry.Retrying` por llamada, sin
listener, con un listener que no hace nada, y con un [`EventHistory`](guides/observability.md#history) de 100
eventos por instancia. El registry es compartido, así que todos los hilos escriben en el anillo de la misma instancia:
con 4 hilos compiten por su contador, el peor caso. Resilience4j 2.4.0 corre el mismo retry (3 intentos, sin espera,
compartido por todos los hilos) sin consumer y con un `CircularEventConsumer` de 100 eventos, el buffer que su starter
de Spring Boot asocia a cada instancia para los endpoints de eventos del actuator; aquí publica dos eventos por llamada
(el retry y el éxito que le sigue), y su `Thread.sleep(0)` entre intentos se reemplaza por una operación vacía, como en
la sección de [retry](#retry-un-solo-thread-2026-10-23). 3 forks, `-prof gc`, ns/op. AWS Graviton3: 10 máquinas
`c7g.xlarge` (Linux, JDK 21, `infra/bench.sh`, `c5ffd55`; el benchmark de calibración varió un 0.6 % entre ellas).
Apple M1: macOS, JDK 21, solo resilience4cata:

| Listener | Graviton3, 1 hilo | Graviton3, 4 hilos | M1, 1 hilo | M1, 4 hilos | Asignado |
|---|---:|---:|---:|---:|---:|
| resilience4cata, ninguno | 6.9 ± 0.3 | 6.8 ± 0.2 | 7.0 ± 0.4 | 13.1 ± 2.4 | 0 B |
| resilience4cata, vacío | 40.0 ± 0.1 | 40.8 ± 1.0 | 27.6 ± 0.6 | 174.9 ± 4.2 | 0 B |
| resilience4cata, `EventHistory` | **79.6 ± 0.4** | **217.4 ± 26.2** | 43.0 ± 2.3 | 250.9 ± 5.2 | **40 B** |
| Resilience4j, ninguno | 62.5 ± 0.4 | 100.4 ± 39.1 | — | — | 16 B |
| Resilience4j, `CircularEventConsumer` | 422.9 ± 8.1 | 2,479.8 ± 214.6 | — | — | 408–447 B |

- **Cualquier listener** cuesta el evento y una lectura del reloj, solo en los caminos de fallo; con un listener vacío
  el JIT elimina el evento en sí. En Linux ese costo es el mismo con cuatro hilos que con uno. En macOS no, porque
  allí `System.nanoTime()` serializa a quienes lo llaman
  ([ventana por tiempo](#circuit-breaker-ventana-por-tiempo-2026-10-23)): un bucle simple de llamadas a `nanoTime`
  midió 21 ns con un hilo y 161 ns con cuatro en este M1, y 32 y 34 ns en Linux sobre la misma máquina (Docker,
  Temurin 21, 4 CPUs).
- **El historial agrega**, en Graviton3, 40 ns con un hilo y de 155 a 177 ns con cuatro hilos fallando a la vez sobre
  la misma instancia, donde compiten por el contador de su anillo (tres ejecuciones midieron la llamada completa en
  196.2, 207.9 y 217.4 ns); y el evento que guarda (40 B para un `Retrying`). Los hilos que fallan en instancias
  distintas escriben en anillos distintos. Una llamada exitosa no publica nada y no paga nada.
- **Frente al buffer de Resilience4j**, una llamada fallida y reintentada con el historial cuesta alrededor de una
  quinta parte del tiempo con un hilo (79.6 contra 422.9 ns), alrededor de una décima parte con cuatro hilos sobre una
  instancia (217.4 contra 2,479.8 ns), y una décima parte de los bytes. Los eventos de Resilience4j llevan un
  `ZonedDateTime`, y su buffer es una cola detrás de un `StampedLock`.

## 1.4.0 frente a 1.3.0 y Resilience4j 2.4.0 (2026-12-07, AWS Graviton3) :id=release-1-4

Todos los benchmarks, ejecutados con `infra/bench.sh v1.3.0 1a27ffe` en 19 máquinas `c7g.xlarge` (JDK 21; el benchmark de calibración varió un 0.5 % entre ellas): 488 unidades de benchmark y número de threads, 3 forks cada una, las dos versiones en la misma máquina. `1a27ffe` es `main` tras #229 más `ContextPropagationBenchmark`. Las dos regresiones que encontró se corrigieron antes de la release y se midieron de nuevo (abajo).

**Frente a 1.3.0**, lo que cambió más allá del error y en un 5 % o más:

| | Threads | 1.3.0 | 1.4.0 |
|---|---:|---:|---:|
| Retry async, primer intento ya terminado | 1 | 24.9 ns, 48 B | **8.8 ns**, 24 B |
| Retry async + breaker + timeout + bulkhead | 1 | 88.0 ns, 152 B | **68.0 ns**, 128 B |
| Retry de `Mono` | 1 | 128.9 ns, 216 B | **111.8 ns**, 176 B |
| `Mono` con retry + breaker + timeout + bulkhead | 1 | 197.6 ns, 357 B | **172.3 ns**, 280 B |
| Retry de `Flux` | 1 | 259.1 ns, 392 B | **226.5 ns**, 288 B |
| `Flux` con retry + breaker + timeout + bulkhead | 1 | 756.2 ns, 512 B | **703.7 ns**, 408 B |
| Bulkhead de `Flux` | 4 | 605.8 ns | **487.2 ns** |

- **Un retry con budget, 3.5 → 4.0 ns** con uno y cuatro threads: desde los contadores de llamadas, su inicio leía dos campos más. Corregido en #230 (4.1 → 3.5 ns frente a `main`, 8 máquinas).
- **El rate limiter con cuatro threads, más lento desde 1.1.0** (1.3.0 también lo tenía): corregido y medido en [el rate limiter con contención](#rate-limiter-clock-first).
- **El breaker que falla una llamada de cada 100, cuatro threads, 62.5 → 71.7 ns**: medido de nuevo con 10 forks cada uno, 67.4 ± 1.8 frente a 69.4 ± 2.0 ns, dentro del error; el cursor compartido de la ventana hace ruidosa esta fila (forks de 63 a 79 ns).
- Los cambios de menos de 0.2 ns (`Pipeline` con una lambda que captura, el breaker abierto de Micronaut, +6 %) son ruido: los métodos `baseline`, que no tocan la librería, se movieron entre −12 % y +19 % a esa escala.

**Frente a Resilience4j 2.4.0**: de 152 pares (el mismo escenario y número de threads en ambas librerías), resilience4cata fue más rápido en 147. Los otros cinco eran el rate limiter con cuatro threads (síncrono, async, `Mono`, `Flux`, Quarkus), la regresión de arriba; medidos de nuevo tras su corrección, síncrono 184 frente a 268 ns, async 275 frente a 352 ns, `Mono` 398 frente a 689 ns. `Flux` y Quarkus no se midieron de nuevo. Algunas filas, ns y bytes por llamada:

| Escenario | Threads | resilience4cata | Resilience4j 2.4.0 |
|---|---:|---:|---:|
| Retry, el primer intento funciona | 1 | **1.3 ns**, 0 B | 22.9 ns, 0 B |
| Retry, falla una vez (Resilience4j sin su `sleep(0)`) | 1 | **6.7 ns**, 0 B | 62.7 ns, 16 B |
| Circuit breaker, todas las llamadas funcionan (`SYNCHRONIZED`) | 1 | **1.9 ns**, 0 B | 90.5 ns, 0 B |
| Circuit breaker, todas las llamadas funcionan (`SYNCHRONIZED`) | 4 | **1.9 ns**, 0 B | 840.9 ns, 2 B |
| Circuit breaker, falla una llamada de cada diez (`SYNCHRONIZED`) | 4 | **238.5 ns**, 0 B | 881.2 ns, 2 B |
| Circuit breaker, abierto | 1 | **2.2 ns**, 0 B | 299.2 ns, 568 B |
| Bulkhead, lleno | 1 | **2.3 ns**, 0 B | 136.4 ns, 416 B |
| Timeout síncrono (Resilience4j: `TimeLimiter` + executor) | 1 | **22.6 ns**, 0 B | 8463.1 ns, 176 B |
| Timeout async, stage ya terminado | 1 | **8.7 ns**, 24 B | 589.9 ns, 163 B |
| Hedge, el primer intento llega a tiempo | 1 | **183.3 ns**, 224 B | 3573.6 ns, 1537 B |
| Bean de Spring, retry + breaker + rate limiter + bulkhead | 1 | **59.3 ns**, 0 B | 6086.9 ns, 6270 B |
| Bean de Micronaut, las mismas cuatro | 1 | **59.5 ns**, 0 B | 1079.2 ns, 1243 B |

- Lo más ajustado: un bulkhead con slots libres en un thread (17.3 frente a 20.0 ns), un rate limiter alrededor de un `Flux` en un thread (228.2 frente a 232.9 ns) y un hedge que se dispara (1059.6 frente a 1066.9 µs, donde la espera del hedge es casi todo el tiempo).
- Los caminos reactivos y async asignan memoria en ambas librerías; alrededor de un `Flux`, el bulkhead, el breaker y el rate limiter de resilience4cata asignan entre 16 y 77 B más por stream que los de Resilience4j.

**Propagación de contexto** (`ContextPropagationBenchmark`): un valor thread-local llevado a otro thread, sin y con un context propagator. Cada librería mueve el trabajo donde lo hace: resilience4cata empieza el segundo intento de un retry async en un virtual thread nuevo, Resilience4j ejecuta el supplier en un `ThreadPoolBulkhead` de cuatro threads, la política a la que se aplica su `ContextPropagator`. Los totales no son comparables; lo que añade el propagator sí.

| | Threads | resilience4cata | Resilience4j 2.4.0 |
|---|---:|---:|---:|
| Sin propagator | 1 | 6846 ± 526 ns, 1531 B | 8896 ± 123 ns, 472 B |
| Con un propagator | 1 | 7184 ± 613 ns, 1614 B | 8917 ± 160 ns, 632 B |
| Sin propagator | 4 | 8423 ± 240 ns, 1501 B | 10069 ± 118 ns, 449 B |
| Con un propagator | 4 | 8813 ± 224 ns, 1581 B | 10683 ± 88 ns, 617 B |

- **Lo que añade el propagator**: con un thread, dentro del error en ambas (+338 ± 1139 ns, +21 ± 283 ns); con cuatro, 390 ns en resilience4cata y 614 ns en Resilience4j. En bytes, 80 a 83 B frente a 160 a 168 B.
- El paso a otro thread domina en ambas librerías: el propagator no es donde se va el tiempo.

## El rate limiter con contención, 1.4.0 (2026-12-07, AWS Graviton3) :id=rate-limiter-clock-first

La ejecución completa 1.3.0 → 1.4 midió el rate limiter con cuatro threads entre 470 y 550 ns por llamada, con forks dispersos, donde [las correcciones de la revisión](#review-fixes) habían medido 183.6 ns. Dos ejecuciones con `infra/bench.sh` en 4 máquinas `c7g.xlarge` (dispersión de la calibración 0.2 % y 0.4 %), 10 forks, cuatro threads, ns/op.

Antes y después de `80945d9` (1.1.0), que hizo que el rate limiter leyera su estado (`tat`) antes que el reloj:

| | `189ddfe` | `80945d9` |
|---|---:|---:|
| Permisos libres | 183.9 (forks de 183 a 184) | 592.4 (forks de 261 a 1240) |
| Async, permisos libres | 284.5 | 1456.1 |
| Agotado, todas las llamadas rechazadas | 34.9 | 34.0 |
| Resilience4j 2.4.0, permisos libres | 275.7 | 267.5 |

`main` (`341f4d6`) frente a la corrección (`a08af38`):

| | `main` | corrección | Resilience4j 2.4.0 (ejecución de `main` / de la corrección) |
|---|---:|---:|---:|
| Permisos libres | 513.3 (forks de 195 a 2243) | **184.1** (forks de 183 a 186) | 269.9 / 268.3 |
| Async, permisos libres | 1207.7 | **274.8** | 355.1 / 352.2 |
| `Mono`, permisos libres | 1024.2 | **397.5** | 634.9 / 689.1 |
| Agotado, todas las llamadas rechazadas | 34.0 | 68.1 | — |

- **La causa.** `80945d9` leía `tat` antes que el reloj, para que un permiso que otro thread tomaba después de la lectura del reloj no se juzgara con esa hora más antigua, que daba una espera demasiado larga y un rechazo innecesario con `maxWait = 0` (lo encontró `RateLimiterLincheckTest`). La lectura del reloj, unos 34 ns aquí, quedaba entonces entre la lectura de `tat` y el compare-and-set, así que cuatro threads lo perdían mucho más a menudo, y cada pérdida aparca. El camino async, que reintenta enseguida, además volvía a leer el reloj tras cada carrera perdida.
- **La corrección.** El reloj se lee primero otra vez. Un permiso libre se toma con esa hora, porque una hora más antigua solo puede hacer que una espera parezca más larga. Antes de una espera o un rechazo se vuelve a leer el reloj, después de `tat`, así que `RateLimiterLincheckTest` conserva su especificación exacta. Una llamada async que perdió la carrera vuelve a leer solo `tat`, como en 1.0.
- **Lo que cuesta: un rechazo lee el reloj dos veces**, 34 → 68 ns con uno y con cuatro threads. Resilience4j rechaza en 274 ns con un thread y 1623 ns con cuatro (`RateLimiterBenchmark.resilience4jExhausted` en la ejecución completa 1.3.0 → 1.4 del mismo día, en 19 máquinas).
- **Probado y descartado:** leer `tat` dos veces alrededor de una sola lectura del reloj (el rechazo se queda en 34 ns): 354 ns con cuatro threads y permisos libres, y el camino async todavía en unos 1270 ns.
- **Por qué nadie lo vio:** la puerta de asignación comprueba bytes, no tiempo, y ninguna ejecución entre 1.1.0 y 1.4 midió el rate limiter con cuatro threads.
- Con un thread, todas las demás filas quedan dentro del 3 %.

## Los propagadores de contexto de las integraciones, 1.4.0 (2026-12-12, AWS Graviton3) :id=context-defaults

Si Spring Boot, Micronaut y Quarkus deberían registrar un propagador de contexto por su cuenta (`ContextPropagationBenchmark`). Dos casos: un retry asíncrono cuyo primer intento falla, así que el segundo arranca en otro hilo, y uno cuyo primer intento sale bien. El retry captura al empezar la llamada, antes de saber cuál de los dos será, así que el segundo caso es lo que un propagador cuesta en cada llamada asíncrona. El propagador de Micrometer lleva un valor a través de un `ContextRegistry` que solo conoce ese; el de Micronaut lleva un elemento. AWS `c7g.xlarge` (Graviton3), JDK 21, 3 forks, con `infra/bench.sh` sobre un mismo commit: cada benchmark corrió dos veces seguidas en la misma máquina, y la tabla da la segunda; ns/op y B/op:

| Propagador | Reintentado en otro hilo, 1 / 4 hilos | Sale bien al primer intento, 1 / 4 hilos |
|---|---:|---:|
| Ninguno | 7153 ± 539 / 8509 ± 172 ns (1549 / 1501 B) | 13.1 ± 0.1 / 14.0 ± 0.5 ns (24 B) |
| Escrito a mano (un thread-local) | 7383 ± 496 / 8893 ± 211 ns (1642 / 1581 B) | 19.5 ± 1.4 / 20.5 ± 1.6 ns (24 B) |
| Micronaut `PropagatedContext` | 7147 ± 622 / 8724 ± 135 ns (1662 / 1595 B) | 19.0 ± 0.7 / 21.9 ± 1.5 ns (24 B) |
| `MicrometerContextPropagator` | 7935 ± 886 / 9219 ± 381 ns (1994 / 1934 B) | **82.9 ± 4.2 / 78.0 ± 8.4 ns** (**232 / 205 B**) |
| `OpenTelemetryContextPropagator` | 8719 ± 495 / 8960 ± 182 ns (1682 / 1614 B) | 22.2 ± 0.1 / 22.3 ± 2.0 ns (24 B) |

- **El de Micronaut** cuesta lo mismo que uno escrito a mano: de 6 a 8 ns y nada asignado, porque su snapshot no sale del stack. Está activo por defecto.
- **El de OpenTelemetry** cuesta unos 9 ns y tampoco asigna memoria: su snapshot no sale del stack. Quarkus lo registra por defecto.
- **El `captureAll()` de Micrometer** construye un snapshot en cada llamada: de 5,6 a 6,3 veces el tiempo y de 180 a 210 B más cuando el primer intento sale bien. Por eso Spring Boot lo registra solo con `resilience4cata.spring.context-propagation.enabled=true` ([métodos asíncronos](guides/async.md#context-frameworks)).
- Con el reintento en otro hilo domina el cambio de hilo: el propagador escrito a mano y el de Micronaut quedan dentro del error. Los de Micrometer y OpenTelemetry suman de 0,8 a 1,6 µs con un hilo y de un 5 a un 8 % con cuatro, en las dos ejecuciones; sus bytes también difieren.
- La primera ejecución de cada benchmark queda a menos de un 6 % de la segunda, salvo la de Micronaut cuando el primer intento sale bien con cuatro hilos (19,5 y 21,9 ns).

## Deadlines, 1.4.0 (2026-12-15, AWS Graviton3) :id=deadlines

Lo que los [deadlines](guides/deadlines.md) cuestan a las políticas que los respetan (`DeadlineBenchmark`): un retry alrededor de un timeout, llamado de forma síncrona y asíncrona, y un hedge, en llamadas que terminan bien al momento. *Ningún deadline en la JVM*: nunca se creó uno, que es lo que paga una aplicación que no los usa. *Un deadline usado en otra parte*: la preparación usó uno una vez, así que las políticas buscan uno en cada llamada y no encuentran ninguno. *Dentro de un deadline*: cada llamada corre en `Deadline.call`, de una hora. AWS `c7g.xlarge` (Graviton3), JDK 21, con `infra/bench.sh`: base `cc618c2` (la primera versión), nuevo `a310d06` (cada hilo guarda su deadline en una ranura propia, así que instalar y restaurar uno ya no escribe ni borra en el thread-local; un retry asíncrono lee el deadline solo cuando su primer intento no ha terminado bien). ns/op 1 / 4 hilos, B/op con un hilo; "antes" es la base:

| Caso | Retry + timeout síncronos | Retry + timeout asíncronos | Hedge |
|---|---:|---:|---:|
| ningún deadline en la JVM | 22.8 / 27.3 (0 B) | 25.1 / 26.1 (48 B) | 8.5 / 8.8 (24 B) |
| un deadline usado en otra parte | 23.3 / 26.0 (0 B), antes 34.1 / 31.0 | 31.9 / 33.2 (64 B), antes 32.1 / 32.5 | 8.6 / 8.9 (24 B) |
| dentro de un deadline | 68.1 / 84.1 (16 B), antes 131.2 / 191.3 (48 B) | 67.4 / 137.5 (64 B), antes 145.9 / 167.4 (120 B) | 22.5 / 26.1 (24 B), antes 77.2 / 83.1 (72 B) |
| solo `Deadline.call` | 7.7 / 8.6 (0 B), antes 57.9 / 71.3 (32 B) | | |

- **Sin deadlines, casi nada cambia.** `main` (`d22aaac`) contra `cc618c2`, los benchmarks existentes: dentro del error, salvo `RetryBenchmark.resilience4cataRetryOnce` 6.7 → 6.9 ns (1 hilo) y 6.7 → 7.1 ns (4), y los asíncronos `AsyncBenchmark.resilience4cataTimeout` 8.8 → 9.2 ns y `resilience4cataRetry` 8.8 → 9.0 ns, con un hilo. `cc618c2` contra `a310d06`: `RetryBenchmark`, `TimeoutBenchmark` y el retry, el timeout y la pila asíncronos dentro del error.
- **El fallback asíncrono, `6f29929`.** En `a310d06`, un `@Fallback` asíncrono alrededor de un timeout costaba 2.6 ns más que en `main` sin ningún deadline, y un `Pipeline` con las mismas políticas asignaba 72 B en unos forks y 96 B en otros incluso con un hilo: la lectura del deadline en el timeout hacía su método asíncrono demasiado grande para que el JIT lo hiciera inline donde antes lo hacía. Desde `6f29929`, mientras nunca se haya instalado un deadline, el timeout ejecuta su cuerpo de antes de los deadlines detrás de un despachador tan pequeño que siempre se hace inline. Ejecución `20261216-090030`, 6 forks, `main` con los dos benchmarks de fallback (`96da4c1`) contra `6f29929` con ellos (`338c7d1`), ns/op 1 / 4 hilos: `AsyncBenchmark.resilience4cataFallback` 34.2 → 35.0 (+0.8 ns) / 35.1 → 35.8, 72 B en todos los forks; `resilience4cataTimeout` 8.6 → 8.8 (+0.2 ns) / 8.9 → 9.2; `pipelineFallback` 34.8 → 35.0 / 38.8 → 39.0, a la par; `PipelineBenchmark.pipelineRetryCircuitBreaker` 3.2 / 3.3 en ambos. Con cuatro hilos `pipelineFallback` asigna 96 B en dos forks de seis y 72 B en los demás, también en `main`. La tabla de `DeadlineBenchmark` de arriba se midió en `a310d06` y no se ha vuelto a ejecutar en `6f29929`.
- **Un deadline usado en otra parte** ya no cuesta nada medible a una llamada síncrona (23.3 ns contra 22.8 ns). Un retry asíncrono alrededor de un timeout aún paga unos 7 ns y 16 B: el timeout tiene que leer el deadline del hilo antes de empezar la llamada, para rechazar una cuyo deadline ya pasó, y con esa lectura la ruta asíncrona compilada del retry pasa del límite de tamaño del JIT para hacer inline de un método compilado (`InlineSmallCode`), así que la lambda del método generado que llama al timeout se asigna (16 B) en vez de reemplazarse por escalares. En un portátil Apple M1, `-XX:InlineSmallCode=2700` la devolvió a 48 B. Un timeout o un retry asíncrono solo no se ve afectado (`AsyncBenchmark`, arriba).
- **Dentro de un deadline**, las políticas leen el reloj para calcular el tiempo que queda: 45 ns más que sin él en una llamada síncrona, 42 ns en una asíncrona, 14 ns en un hedge, con un hilo.

## Un orden de políticas para `Pipeline`, 1.4.0 (2026-12-15, AWS Graviton3) :id=pipeline-order

`Pipeline.Builder.order(...)` ([guía](guides/pipeline.md#changing-the-order)), medido con `infra/bench.sh` en 2 máquinas `c7g.xlarge` (JDK 21, `-prof gc`; el benchmark de calibración varió un 0,0 % entre ellas), `main` (`d22aaac`) contra el cambio (`e83779b`). `PipelineBenchmark`, camino de éxito; `*AllOrdered` tiene las mismas seis políticas que `*All` con el breaker fuera del retry. ns/op con 1 / 4 hilos; ninguna fila asigna memoria (0 B/op):

| Benchmark | Threads | `main` | `order(...)` change |
|---|---:|---:|---:|
| `pipelineRetryCircuitBreaker` | 1 / 4 | 3.2 / 3.4 | 3.4 / 3.4 |
| `pipelineFour` | 1 / 4 | 59.8 / 341.0 ± 42.0 | 60.5 / 304.2 ± 20.8 |
| `pipelineAll` | 1 / 4 | 74.4 / 347.2 ± 27.1 | 74.1 / 485.1 ± 69.3 |
| `pipelinePolluted` | 1 / 4 | 8.5 / 8.6 | 8.6 / 8.8 |
| `generatedAll` | 1 / 4 | 74.5 / 423.6 ± 24.2 | 73.4 / 459.3 ± 38.1 |
| `pipelineAllOrdered` | 1 / 4 | — | 89.6 / 406.1 ± 72.6 |
| `generatedAllOrdered` | 1 / 4 | — | 72.9 / 450.8 ± 27.4 |

- **El orden por defecto ejecuta el mismo código que antes**: con 1 hilo todas las filas de pipeline quedan a menos de 0,2 ns o un 2 %. Con 4 hilos `pipelineAll` midió 347 → 485 ns, con errores de ± 27 y ± 69 ns, mientras `pipelineFour` se movió en sentido contrario (341 → 304 ns) y `generatedAll`, cuyo código el cambio no toca, también subió un 8 %: ruido de contención, no un coste del cambio.
- **Un orden cambiado cuesta unos 15 ns por llamada en un `Pipeline`** con 1 hilo (89,6 ns frente a 74,1 ns para las mismas seis políticas en el orden por defecto). El camino ordenado pasa por un método de capa general por política en lugar de la cadena fija que compila el orden por defecto. El código generado no paga nada por el orden: `generatedAllOrdered` 72,9 ns, `generatedAll` 73,4 ns.
- No se asigna nada en ningún orden.

## Prueba de carga HTTP (2026-12-18, AWS Graviton3) :id=http-load-test

Las secciones anteriores miden una llamada a través de las políticas, en nanosegundos. Esta pregunta cuánto de eso se ve en un servicio HTTP, donde una petición cuesta además un viaje de red, un servidor HTTP, un cliente HTTP y un framework. Catorce servicios llaman a un stub remoto a través de un retry, un circuit breaker, un timeout y un bulkhead con la misma configuración, bajo la misma carga de k6, cada uno en sus propias máquinas.

**Servicios** (`loadtest/`, no se publica). Cuatro formas de escribir el servicio, cada una sin resiliencia (*baseline*), con resilience4cata y con Resilience4j 2.4.0, más la tolerancia a fallos propia del framework cuando la tiene:

| Framework | Servidor | resilience4cata | Resilience4j | Propia |
|---|---|---|---|---|
| Java sin framework | `HttpServer` del JDK, un virtual thread por petición | `Resilient.of` sobre una interfaz anotada | decoradores del core | – |
| Spring Boot 4.2.0 | MVC sobre Tomcat, virtual threads | `resilience4cata-spring`, clase anotada | `resilience4j-spring-boot4` (aspectos) | – |
| Micronaut 4.10.24 | Netty, `@ExecuteOn(VIRTUAL)` | `resilience4cata-micronaut4`, clase anotada | `resilience4j-micronaut` (interceptores) | `@CircuitBreaker` (micronaut-retry) |
| Quarkus 4.0.1 | Quarkus REST, `@RunOnVirtualThread` | la extensión, clase anotada | decoradores del core en un bean (no hay extensión) | SmallRye Fault Tolerance |

Spring Boot 4 es la línea más nueva que soportan las dos librerías. Micronaut 4.10 y no 5: `resilience4j-micronaut` está hecho para Micronaut 4, y Micronaut 5 necesita Java 25, mientras que todos los servicios corren aquí sobre el mismo JDK 21. Cada servicio atiende `GET /work` llamando al stub con el mismo código (`DownstreamClient`: el `HttpClient` del JDK, HTTP/1.1, un timeout de respaldo de 2 s) y responde 200, o 502 si la llamada falló, 503 si una política la rechazó y 504 si venció el timeout.

**Configuración** (`Settings.java`, las mismas constantes para todas las librerías; un test compara con ellas los archivos de propiedades de Resilience4j): retry de 3 intentos con espera fija de 5 ms, solo ante una llamada remota fallida o un timeout; circuit breaker con ventana de 50 llamadas, evaluada cuando está llena, que abre al 50 % de fallos, queda abierto 5 s y luego deja pasar 5 sondas; timeout de 100 ms por intento; bulkhead de 100 llamadas concurrentes sin espera. Todas las librerías las anidan en ese orden (retry, breaker, timeout, bulkhead), que es el suyo por defecto.

**Ajustes para comparar con justicia** (también en el Javadoc de cada servicio):

- El `TimeLimiter` de Resilience4j solo mide un future. Los servicios con la API del core envían cada intento a un executor de virtual threads y lo esperan (`decorateFutureSupplier`, como muestra su documentación); un timeout cancela el future, lo que interrumpe el intento y así cancela el intercambio HTTP, como la interrupción de resilience4cata. Las integraciones de Spring Boot y Micronaut aplican `@TimeLimiter` solo a un método que devuelve `CompletionStage` (la de Micronaut correría si no un método síncrono en el `ForkJoinPool` común), así que su método hace la llamada con `supplyAsync` en un virtual thread y el controlador espera; cancelar ese future no interrumpe la tarea, así que tras un timeout el intercambio sigue hasta que el stub responde.
- Resilience4j reintenta cualquier excepción por defecto y su breaker cuenta un rechazo del bulkhead como fallo: su retry lista las dos excepciones que reintenta, su breaker ignora `BulkheadFullException` y sus rechazos no llevan stack trace (`writableStackTraceEnabled(false)`), como los de resilience4cata.
- SmallRye Fault Tolerance: `skipOn = BulkheadException` por la misma razón; en semiabierto necesita 5 éxitos seguidos y vuelve a abrir con el primer fallo, donde los demás evalúan la tasa de sus 5 sondas.
- Micronaut solo tiene retry y circuit breaker, y su breaker no tiene ventana: una llamada que falla tras su último reintento lo abre por 5 s. No tiene política de timeout, así que en su lugar el timeout de petición de su cliente HTTP es de 100 ms, y no tiene bulkhead. Su `throwWrappedException = true` hace que un circuito abierto lance `CircuitOpenException`, para distinguir un rechazo de una llamada fallida.
- Observado, no ajustado: en `resilience4j-micronaut` un intento reintentado no vuelve a pasar por los interceptores internos. Con el stub respondiendo en 300 ms, el primer intento de una llamada venció a los 100 ms y el segundo respondió 200 tras unos 430 ms en total (prueba local). Así que en ese servicio solo el primer intento de cada llamada tiene timeout, cuenta para el breaker y ocupa el bulkhead.
- El servidor HTTP del JDK deja activo el algoritmo de Nagle, que Tomcat y Netty desactivan: el stub y los servicios Java sin framework corren con `-Dsun.net.httpserver.nodelay=true`. Sin eso, una primera corrida midió medianas de 46 a 91 ms en todos los servicios cuyo camino cruzaba un servidor del JDK, frente a 2,5 ms con él; esa corrida se descartó.

**Máquinas** (`infra/loadtest/`, que maneja `infra/loadtest.sh`). Una celda por servicio, tres máquinas on-demand: el servidor (`c7g.xlarge`, 4 núcleos Graviton3), el generador de carga (`c7g.2xlarge`, k6 2.4.0) y el stub (`c7g.xlarge`, un servidor HTTP del JDK que responde en 2 ms). Amazon Linux 2023, Amazon Corretto 21, los mismos flags de JVM para todos los servicios: `-Xms2g -Xmx2g -XX:+UseG1GC -XX:+AlwaysPreTouch` y una grabación de JFR con la configuración por defecto.

**Carga** (`infra/loadtest/loadtest.js`), 10 minutos por celda, a una tasa de llegada constante de RATE peticiones por segundo, cambiando el modo del stub en cada etapa: 1 min de calentamiento; 2 min *sano*; 2 min *degradado* (falla el 20 % de las llamadas remotas, así que los servicios reintentan); 1,5 min *incidente* (fallan todas: los breakers abren y rechazan); 1,5 min *lento* (el stub responde en 300 ms, más que el timeout); y 2 min de `ramping-arrival-rate`, 10 s a RATE (para que cierren los breakers que abrió la etapa lenta) y 8 escalones de 13 s, para la tasa más alta que sostiene cada servicio.

**Se mide** por etapa: la latencia de cada petición sea cual sea su estado (k6), la tasa lograda y los resultados; el tiempo de CPU del servicio (usuario + sistema, muestreado cada segundo) por petición; su tasa de asignación (la suma de las muestras de asignación de JFR, que cuenta también los virtual threads) y sus pausas de GC (JFR). La tasa sostenible más alta es el escalón más alto de la rampa servido al 95 % de su tasa o más, con a lo sumo 1 % de respuestas distintas de 200 y un p99 de a lo sumo 100 ms.

**Corridas.** La cuota On-Demand de la cuenta es de 64 vCPU, así que corren 4 celdas a la vez (16 vCPU cada una) y las 14 celdas llevan 4 lotes, unos 50 minutos, en vez de correr todas juntas: las celdas de una corrida quedan hasta 40 minutos y varias máquinas aparte. Dos corridas completas, sobre el mismo código (`f1cc31f0`), a RATE 2000 peticiones por segundo con escalones de rampa de 3 000 a 26 000: la corrida A en el orden de las tablas, la corrida B en el orden inverso, para que cada celda coincidiera con lotes distintos. Cada lote obtuvo su placement group de tipo cluster. Las tablas son de la corrida A; la última pone las dos corridas lado a lado. Una corrida de calibración y una primera corrida completa anteriores se descartaron: esa midió el algoritmo de Nagle del servidor del JDK (ver los ajustes arriba).

Stub sano (2 min, 240 000 peticiones):

| Servicio | p50 ms | p99 ms | p99.9 ms | 200 / 502 / 503 / 504 | CPU ms/pet. | MB/s | Pausas de GC ms |
|---|---:|---:|---:|---:|---:|---:|---:|
| java-baseline | 2.44 | 2.58 | 3.16 | 240000 / 0 / 0 / 0 | 0.247 | 54.3 | 8.6 |
| java-cata | 2.41 | 2.53 | 3.32 | 239957 / 0 / 0 / 0 | 0.223 | 55.9 | 8.2 |
| java-r4j | 2.43 | 2.56 | 2.99 | 240001 / 0 / 0 / 0 | 0.243 | 56.4 | 7.5 |
| spring-baseline | 2.44 | 2.59 | 4.02 | 240000 / 1 / 0 / 0 | 0.274 | 55.4 | 13.3 |
| spring-cata | 2.43 | 2.57 | 3.32 | 240001 / 0 / 0 / 0 | 0.263 | 57.8 | 11.5 |
| spring-r4j | 2.60 | 2.84 | 3.39 | 240002 / 0 / 0 / 0 | 0.438 | 73.0 | 12.9 |
| micronaut-baseline | 2.41 | 2.53 | 3.61 | 239999 / 0 / 0 / 0 | 0.211 | 41.3 | 14.7 |
| micronaut-cata | 2.43 | 2.55 | 3.49 | 240000 / 0 / 0 / 0 | 0.233 | 41.8 | 6.9 |
| micronaut-r4j | 2.48 | 2.65 | 3.37 | 240001 / 1 / 0 / 0 | 0.321 | 49.8 | 11.1 |
| micronaut-builtin | 2.41 | 2.53 | 3.47 | 240001 / 0 / 0 / 0 | 0.216 | 47.7 | 7.4 |
| quarkus-baseline | 2.43 | 2.56 | 3.06 | 240000 / 1 / 0 / 0 | 0.236 | 45.7 | 9.2 |
| quarkus-cata | 2.42 | 2.55 | 3.35 | 240000 / 0 / 0 / 0 | 0.229 | 46.8 | 17.8 |
| quarkus-r4j | 2.43 | 2.55 | 3.50 | 240000 / 0 / 0 / 0 | 0.244 | 48.8 | 13.5 |
| quarkus-smallrye | 2.44 | 2.57 | 3.59 | 240001 / 0 / 0 / 0 | 0.243 | 50.4 | 19.0 |

Stub degradado, falla el 20 % de las llamadas remotas:

| Servicio | p50 ms | p99 ms | p99.9 ms | 200 / 502 / 503 / 504 | CPU ms/pet. | MB/s | Pausas de GC ms |
|---|---:|---:|---:|---:|---:|---:|---:|
| java-baseline | 2.44 | 2.59 | 3.49 | 191840 / 48161 / 0 / 0 | 0.255 | 54.0 | 9.1 |
| java-cata | 2.40 | 17.09 | 17.22 | 218106 / 1866 / 20030 / 0 | 0.254 | 60.6 | 9.3 |
| java-r4j | 2.44 | 17.18 | 17.33 | 238110 / 1887 / 4 / 0 | 0.298 | 65.7 | 10.6 |
| spring-baseline | 2.44 | 2.59 | 3.42 | 192055 / 47946 / 0 / 0 | 0.274 | 55.6 | 15.8 |
| spring-cata | 2.44 | 17.16 | 17.31 | 237987 / 2009 / 6 / 0 | 0.305 | 65.6 | 10.9 |
| spring-r4j | 2.61 | 17.74 | 18.04 | 238009 / 1983 / 8 / 0 | 0.512 | 85.9 | 20.2 |
| micronaut-baseline | 2.41 | 2.53 | 3.15 | 191989 / 48012 / 0 / 0 | 0.215 | 41.4 | 15.4 |
| micronaut-cata | 2.44 | 17.16 | 17.29 | 238191 / 1803 / 7 / 0 | 0.283 | 49.7 | 7.1 |
| micronaut-r4j | 2.51 | 17.38 | 17.58 | 237937 / 2027 / 0 / 0 | 0.383 | 59.7 | 17.1 |
| micronaut-builtin | 0.13 | 2.43 | 9.89 | 3289 / 42 / 236670 / 0 | 0.064 | 14.4 | 1.9 |
| quarkus-baseline | 2.43 | 2.57 | 3.43 | 191898 / 48044 / 0 / 0 | 0.241 | 45.8 | 7.3 |
| quarkus-cata | 2.43 | 17.13 | 17.26 | 238068 / 1931 / 2 / 0 | 0.272 | 54.7 | 17.9 |
| quarkus-r4j | 2.45 | 17.23 | 17.39 | 238012 / 1984 / 5 / 0 | 0.307 | 57.5 | 21.2 |
| quarkus-smallrye | 2.48 | 17.29 | 17.46 | 238089 / 1908 / 5 / 0 | 0.319 | 59.7 | 23.5 |

Incidente, fallan todas las llamadas remotas:

| Servicio | p50 ms | p99 ms | p99.9 ms | 200 / 502 / 503 / 504 | CPU ms/pet. | MB/s | Pausas de GC ms |
|---|---:|---:|---:|---:|---:|---:|---:|
| java-baseline | 2.46 | 2.60 | 2.99 | 5 / 179996 / 0 / 0 | 0.257 | 54.1 | 6.5 |
| java-cata | 0.13 | 0.19 | 0.40 | 0 / 0 / 179999 / 0 | 0.052 | 20.9 | 1.4 |
| java-r4j | 0.14 | 0.23 | 0.46 | 0 / 0 / 180000 / 0 | 0.056 | 22.4 | 1.3 |
| spring-baseline | 2.45 | 2.60 | 3.50 | 6 / 179995 / 0 / 0 | 0.276 | 55.4 | 6.5 |
| spring-cata | 0.16 | 0.24 | 0.54 | 0 / 0 / 180001 / 0 | 0.104 | 22.0 | 1.6 |
| spring-r4j | 0.26 | 0.36 | 0.81 | 0 / 0 / 180000 / 0 | 0.204 | 37.7 | 3.3 |
| micronaut-baseline | 2.42 | 2.54 | 3.29 | 4 / 179998 / 0 / 0 | 0.222 | 41.6 | 11.6 |
| micronaut-cata | 0.13 | 0.19 | 0.50 | 0 / 0 / 179900 / 0 | 0.054 | 9.1 | 1.7 |
| micronaut-r4j | 0.15 | 0.22 | 0.87 | 0 / 106 / 179896 / 0 | 0.077 | 22.7 | 5.7 |
| micronaut-builtin | 0.13 | 0.20 | 0.61 | 0 / 122 / 179826 / 0 | 0.058 | 13.8 | 1.6 |
| quarkus-baseline | 2.45 | 2.59 | 3.25 | 5 / 179977 / 0 / 0 | 0.253 | 45.8 | 6.2 |
| quarkus-cata | 0.13 | 0.20 | 0.95 | 0 / 0 / 179981 / 0 | 0.054 | 12.9 | 3.4 |
| quarkus-r4j | 0.13 | 0.18 | 0.56 | 0 / 0 / 180001 / 0 | 0.057 | 14.6 | 1.8 |
| quarkus-smallrye | 0.14 | 0.21 | 0.54 | 0 / 0 / 180000 / 0 | 0.066 | 18.8 | 1.9 |

Stub lento, 300 ms por llamada:

| Servicio | p50 ms | p99 ms | p99.9 ms | 200 / 502 / 503 / 504 | CPU ms/pet. | MB/s | Pausas de GC ms |
|---|---:|---:|---:|---:|---:|---:|---:|
| java-baseline | 300.45 | 300.62 | 305.48 | 178898 / 0 / 0 / 0 | 0.264 | 54.5 | 23.6 |
| java-cata | 0.12 | 0.18 | 0.40 | 0 / 0 / 180000 / 0 | 0.053 | 20.8 | 2.7 |
| java-r4j | 0.14 | 0.22 | 0.44 | 0 / 0 / 180001 / 0 | 0.052 | 22.4 | 3.0 |
| spring-baseline | 300.45 | 300.61 | 304.88 | 178883 / 0 / 0 / 0 | 0.274 | 56.4 | 36.2 |
| spring-cata | 0.16 | 0.24 | 0.49 | 0 / 0 / 180001 / 0 | 0.104 | 22.0 | 3.1 |
| spring-r4j | 0.25 | 0.36 | 0.74 | 0 / 0 / 180001 / 0 | 0.200 | 37.7 | 5.2 |
| micronaut-baseline | 300.43 | 300.58 | 303.13 | 178773 / 0 / 0 / 0 | 0.239 | 41.9 | 17.3 |
| micronaut-cata | 0.13 | 0.18 | 0.39 | 0 / 0 / 180001 / 0 | 0.053 | 9.0 | 0 |
| micronaut-r4j | 0.15 | 0.22 | 0.42 | 90 / 0 / 179910 / 0 | 0.075 | 22.6 | 1.9 |
| micronaut-builtin | 0.14 | 99.77 | 100.37 | 0 / 0 / 176368 / 3229 | 0.070 | 14.6 | 2.0 |
| quarkus-baseline | 300.44 | 300.60 | 304.04 | 178864 / 0 / 0 / 0 | 0.243 | 46.8 | 28.4 |
| quarkus-cata | 0.13 | 0.20 | 0.42 | 0 / 0 / 180000 / 0 | 0.053 | 12.9 | 1.7 |
| quarkus-r4j | 0.13 | 0.18 | 0.37 | 0 / 0 / 179999 / 0 | 0.055 | 14.6 | 2.0 |
| quarkus-smallrye | 0.14 | 0.21 | 0.50 | 0 / 0 / 179999 / 0 | 0.067 | 18.8 | 1.8 |

Rampa, el escalón más alto servido al 95 % de su tasa o más, con a lo sumo 1 % de respuestas distintas de 200 y un p99 de a lo sumo 100 ms:

| Servicio | rps sostenibles | p99 ms en ese escalón |
|---|---:|---:|
| java-baseline | 18000 | 5.01 |
| java-cata | 22000 | 5.29 |
| java-r4j | 18000 | 4.69 |
| spring-baseline | 18000 | 6.06 |
| spring-cata | 18000 | 5.29 |
| spring-r4j | 12000 | 4.69 |
| micronaut-baseline | 18000 | 4.42 |
| micronaut-cata | 18000 | 4.13 |
| micronaut-r4j | 18000 | 6.90 |
| micronaut-builtin | 18000 | 3.80 |
| quarkus-baseline | 18000 | 5.71 |
| quarkus-cata | 22000 | 5.14 |
| quarkus-r4j | 18000 | 4.43 |
| quarkus-smallrye | 18000 | 5.58 |

Corrida A / corrida B, las cifras que más se mueven entre corridas:

| Servicio | CPU ms/pet. sano | CPU ms/pet. degradado | MB/s sano | MB/s degradado | rps sostenibles |
|---|---:|---:|---:|---:|---:|
| java-baseline | 0.247 / 0.223 | 0.255 / 0.230 | 54.3 / 53.9 | 54.0 / 53.7 | 18000 / 18000 |
| java-cata | 0.223 / 0.258 | 0.254 / 0.309 | 55.9 / 54.8 | 60.6 / 63.0 | 22000 / 18000 |
| java-r4j | 0.243 / 0.256 | 0.298 / 0.313 | 56.4 / 56.8 | 65.7 / 65.0 | 18000 / 18000 |
| spring-baseline | 0.274 / 0.315 | 0.274 / 0.331 | 55.4 / 57.9 | 55.6 / 57.9 | 18000 / 18000 |
| spring-cata | 0.263 / 0.275 | 0.305 / 0.319 | 57.8 / 57.5 | 65.6 / 65.7 | 18000 / 18000 |
| spring-r4j | 0.438 / 0.374 | 0.512 / 0.431 | 73.0 / 69.9 | 85.9 / 82.0 | 12000 / 15000 |
| micronaut-baseline | 0.211 / 0.217 | 0.215 / 0.235 | 41.3 / 41.2 | 41.4 / 41.6 | 18000 / 22000 |
| micronaut-cata | 0.233 / 0.233 | 0.283 / 0.281 | 41.8 / 42.3 | 49.7 / 50.3 | 18000 / 18000 |
| micronaut-r4j | 0.321 / 0.281 | 0.383 / 0.339 | 49.8 / 49.1 | 59.7 / 59.0 | 18000 / 18000 |
| micronaut-builtin | 0.216 / 0.248 | 0.064 / 0.064 | 47.7 / 49.3 | 14.4 / 14.8 | 18000 / 15000 |
| quarkus-baseline | 0.236 / 0.254 | 0.241 / 0.256 | 45.7 / 46.6 | 45.8 / 46.6 | 18000 / 18000 |
| quarkus-cata | 0.229 / 0.230 | 0.272 / 0.289 | 46.8 / 46.6 | 54.7 / 54.8 | 22000 / 22000 |
| quarkus-r4j | 0.244 / 0.246 | 0.307 / 0.303 | 48.8 / 48.9 | 57.5 / 55.9 | 18000 / 22000 |
| quarkus-smallrye | 0.243 / 0.244 | 0.319 / 0.270 | 50.4 / 50.8 | 59.7 / 53.0 | 18000 / 12000 |

**Corrida C** (2026-12-19), solo las tres celdas Java y `java-cata` una segunda vez en máquinas propias, mismo código y misma carga, un lote:

| Servicio | sano p50 / p99 ms | sano CPU ms/pet. | sano MB/s | degradado p99 ms | degradado 200 / 502 / 503 | degradado CPU ms/pet. | degradado MB/s |
|---|---:|---:|---:|---:|---:|---:|---:|
| java-baseline | 2.42 / 2.56 | 0.228 | 54.1 | 2.59 | 192244 / 47756 / 0 | 0.248 | 54.0 |
| java-cata | 2.42 / 2.56 | 0.234 | 55.1 | 17.15 | 238087 / 1907 / 7 | 0.282 | 63.2 |
| java-cata (2) | 2.41 / 2.54 | 0.228 | 54.6 | 17.15 | 238087 / 1901 / 13 | 0.291 | 62.3 |
| java-r4j | 2.45 / 2.59 | 0.266 | 57.1 | 17.27 | 238102 / 1895 / 2 | 0.318 | 66.4 |

Ningún breaker abrió en la etapa degradada; las dos celdas de `java-cata` difieren en 0,006 ms de CPU por petición con el stub sano y en 0,009 ms con el degradado, menos que entre las corridas A y B.

Lo que muestran las corridas:

- **Una petición sana cuesta lo mismo con o sin resilience4cata.** La mediana es de 2,4 a 2,5 ms y el p99 de 2,5 a 2,7 ms en todos los servicios menos uno, en las dos corridas; el stub solo responde en 2 ms. La CPU por petición se mueve hasta un 16 % entre las dos corridas del mismo servicio (`java-cata` 0,223 / 0,258 ms, `spring-baseline` 0,274 / 0,315 ms), tanto como cualquier diferencia entre un servicio con resilience4cata y su baseline; la asignación, más estable (unos 2,5 MB/s entre corridas), difiere de la del baseline entre −0,4 y +2,4 MB/s, a lo sumo 1 200 bytes por petición junto a los 21 000 a 29 000 del baseline. Las decenas de nanosegundos en que difieren las políticas en las secciones anteriores desaparecen junto a los 220 a 320 µs de CPU por petición del servidor HTTP, el cliente HTTP y el framework.
- **Lo que sí se ve es cómo llega una integración a la llamada.** `spring-r4j` y `micronaut-r4j` le dan a la llamada su propio future, la única forma en que se aplica su `@TimeLimiter`: en las dos corridas `spring-r4j` cuesta de 0,06 a 0,16 ms más de CPU por petición que `spring-baseline` (+19 a +60 %) y asigna de 12 a 18 MB/s más, con una mediana de 0,04 a 0,16 ms más alta, y `micronaut-r4j` de 0,06 a 0,11 ms más de CPU y 8 MB/s más. La API del core de Resilience4j (`java-r4j`, `quarkus-r4j`) y SmallRye Fault Tolerance quedan dentro del ruido de resilience4cata en CPU, con 0,5 a 4 MB/s más de asignación.
- **Con el stub fallando, todos los servicios con un breaker de ventana se comportan igual.** Degradado: cerca del 0,8 % de las llamadas fallan sus tres intentos (502) y el p99 pasa a 17 ms (dos reintentos). En la corrida A `java-cata` además respondió 20 030 peticiones con 503: su breaker abrió dos veces durante 5 s, lo que exige 25 fallos entre 50 intentos con una tasa de fallos del 20 %; la corrida B tuvo 7 rechazos, como todos los demás servicios en las dos corridas. Fue azar, no una pausa: ninguna petición de esa etapa tardó más de 23,5 ms, así que ningún intento venció, y la grabación de JFR no muestra pausas de GC ni caídas de CPU o de fallos por segundo antes de ninguna de las dos aperturas (a los 240 s y a los 277 s; cada una cerró tras sus 5 s). Con intentos que fallan de forma independiente al 20 %, una ventana de 50 llamadas a veces contiene 25 fallos: con la misma secuencia aleatoria, la ventana de resilience4cata y el breaker de Resilience4j 2.4.0 abren en los mismos intentos, 0,14 veces por etapa degradada en promedio (2 000 etapas simuladas de 300 000 intentos), así que en las 18 etapas degradadas de breakers con ventana de las corridas A y B cabía esperar unas 2,6 aperturas, y se vieron 2. La causa es la configuración, una ventana de 50 al 50 % frente a una tasa de fallos del 20 %, común a todas las librerías; una ventana más grande lo haría más raro. Una corrida solo de las celdas Java (corrida C, abajo) no lo repitió. Incidente y lento: los breakers abren en los primeros intentos y los rechazos tardan de 0,13 a 0,26 ms. Un rechazo cuesta de 0,05 a 0,08 ms de CPU en todas partes salvo en Spring Boot (0,10 a 0,12 ms con resilience4cata, 0,16 a 0,20 ms con Resilience4j), y asigna desde 9 MB/s (`micronaut-cata`) hasta 38 MB/s (`spring-r4j`).
- **El breaker propio de Micronaut se comporta distinto, por diseño.** Sin ventana, una llamada que falla tres intentos lo abre, y con el stub degradado eso pasa cada pocos milisegundos: rechazó el 98,6 % y el 99,1 % de las peticiones en las dos corridas, donde los demás sirvieron el 99,2 %. En la etapa lenta sus sondas esperan el timeout de 100 ms del cliente (3 200 respuestas 504, p99 de 100 ms), porque no tiene política de timeout que las haga fallar antes.
- **La rampa no ordena los servicios.** Todos sostienen de 12 000 a 22 000 peticiones por segundo, más o menos lo que dan 4 núcleos a 0,22 a 0,32 ms de CPU por petición; el mismo servicio se movió uno o dos escalones entre corridas (`quarkus-smallrye` 18 000 / 12 000, `micronaut-baseline` 18 000 / 22 000), y los escalones están a 3 000 o 4 000 de distancia. Pasado su límite, los servicios con bulkhead rechazan rápido el exceso (503) y los baselines se quedan atrás de la tasa de llegada; de ahí picos cerca de los 26 000 de la rampa para los primeros y cerca de 18 000 para los segundos. No se midió si 26 000 está también cerca de lo que puede enviar una máquina de k6.

### La llamada protegida barata (2026-12-20) :id=http-cheap-call

Detrás de un downstream de 2 ms las políticas desaparecen junto a 220 a 320 µs de CPU por petición. Esta corrida quita el downstream para ver si se notan cuando la llamada protegida es barata. Los 12 servicios de los cuatro frameworks (baseline, resilience4cata, Resilience4j; no los del propio framework) corrieron en dos fases, una tras otra en cada celda, cada una con una JVM nueva:

- **local**: sin downstream. Con `DOWNSTREAM_URL=local` el método protegido busca una de 1 024 cadenas preconstruidas en un `HashMap` con una clave al azar y no asigna nada, detrás del mismo retry, circuit breaker, timeout y bulkhead, así que una petición cuesta el servidor HTTP, el framework y las políticas. El stub queda ocioso.
- **zero**: el endpoint de siempre, con el stub respondiendo sin latencia añadida.

Las mismas máquinas, flags de la JVM, ajustes y código que arriba. Cada fase corre `PROFILE=cheap` de `loadtest.js`: 45 s de calentamiento, 90 s a una tasa fija (la etapa *healthy* de las tablas) y la rampa de 2 minutos (10 s a la tasa fija y luego 8 escalones de 13 s a 6 000, 10 000, 14 000, 18 000, 24 000, 30 000, 38 000 y 46 000 peticiones por segundo). La tasa fija es la misma para todos los servicios de un framework y una fase, por debajo de donde el más lento de los tres empezó a fallar en una calibración corta (cuatro celdas de Resilience4j, rampas de 39 s): local 20 000 (Java sin framework y Spring Boot) y 32 000 (Micronaut y Quarkus); zero 12 000 (Java sin framework y Micronaut), 8 000 (Spring Boot) y 14 000 (Quarkus). `java-cata`, `java-r4j`, `spring-cata` y `spring-r4j` corrieron dos veces en la misma corrida, en máquinas propias, para mostrar el ruido. La fase local de los servicios de Java sin framework corrió primero a 32 000, que con la duración completa resultó estar por encima de su límite (p50 de 5 a 174 ms, decenas de miles de llegadas descartadas, también en el baseline); esa fase se repitió a 20 000 en una corrida aparte, y esas son las cifras de abajo.

Fase local, sin downstream:

| Servicio | rps | p50 / p99 / p99.9 ms | CPU ms/pet. | MB/s | Pausas de GC ms | rps sostenibles |
|---|---:|---:|---:|---:|---:|---:|
| java-baseline | 19995 | 0.17 / 0.36 / 1.02 | 0.050 | 358.1 | 33.5 | 46000 |
| java-cata | 19997 | 0.16 / 0.33 / 0.75 | 0.051 | 377.9 | 36.0 | 46000 |
| java-cata (2) | 19997 | 0.16 / 0.35 / 1.01 | 0.052 | 380.8 | 37.8 | 46000 |
| java-r4j | 19986 | 0.18 / 0.48 / 1.87 | 0.077 | 410.1 | 35.9 | 46000 |
| spring-baseline | 19991 | 0.13 / 0.39 / 2.14 | 0.063 | 194.6 | 52.1 | 46000 |
| spring-cata | 19994 | 0.13 / 0.31 / 1.41 | 0.061 | 198.7 | 54.6 | 46000 |
| spring-cata (2) | 19994 | 0.12 / 0.29 / 1.19 | 0.058 | 200.3 | 49.2 | 46000 |
| spring-r4j | 19985 | 0.21 / 0.86 / 3.83 | 0.128 | 384.3 | 120.7 | 30000 |
| spring-r4j (2) | 19984 | 0.21 / 0.76 / 3.73 | 0.126 | 366.9 | 117.7 | 30000 |
| micronaut-baseline | 31986 | 0.12 / 0.28 / 2.29 | 0.040 | 143.2 | 38.2 | 46000 |
| micronaut-cata | 31987 | 0.12 / 0.28 / 1.98 | 0.041 | 148.3 | 18.5 | 46000 |
| micronaut-r4j | 31988 | 0.16 / 0.38 / 2.37 | 0.077 | 263.7 | 35.4 | 46000 |
| quarkus-baseline | 31987 | 0.13 / 0.34 / 1.86 | 0.041 | 205.4 | 30.5 | 46000 |
| quarkus-cata | 31991 | 0.13 / 0.31 / 2.28 | 0.044 | 212.7 | 31.8 | 46000 |
| quarkus-r4j | 31991 | 0.14 / 0.33 / 2.15 | 0.064 | 252.4 | 23.7 | 46000 |

Fase zero, el stub sin latencia añadida:

| Servicio | rps | p50 / p99 / p99.9 ms | CPU ms/pet. | MB/s | Pausas de GC ms | rps sostenibles |
|---|---:|---:|---:|---:|---:|---:|
| java-baseline | 11924 | 0.64 / 3.62 / 94.16 | 0.246 | 557.3 | 224.8 | 18000 |
| java-cata | 11998 | 0.48 / 1.55 / 3.53 | 0.223 | 437.3 | 57.9 | 18000 |
| java-cata (2) | 11997 | 0.44 / 1.29 / 3.70 | 0.220 | 426.9 | 63.5 | 18000 |
| java-r4j | 11995 | 0.49 / 1.99 / 7.18 | 0.232 | 462.2 | 68.0 | 18000 |
| java-r4j (2) | 11996 | 0.46 / 1.70 / 5.72 | 0.233 | 442.8 | 57.2 | 18000 |
| spring-baseline | 7997 | 0.48 / 1.51 / 5.31 | 0.286 | 229.0 | 70.3 | 18000 |
| spring-cata | 7997 | 0.41 / 0.66 / 2.35 | 0.257 | 223.8 | 38.7 | 18000 |
| spring-cata (2) | 7999 | 0.39 / 0.64 / 2.05 | 0.257 | 224.4 | 37.9 | 18000 |
| spring-r4j | 7998 | 0.56 / 1.18 / 4.30 | 0.342 | 281.3 | 73.0 | 14000 |
| spring-r4j (2) | 7998 | 0.52 / 1.02 / 3.61 | 0.333 | 293.7 | 61.0 | 14000 |
| micronaut-baseline | 11975 | 0.47 / 2.01 / 12.57 | 0.217 | 253.3 | 112.1 | 18000 |
| micronaut-cata | 11996 | 0.42 / 0.74 / 1.93 | 0.204 | 254.9 | 34.0 | 18000 |
| micronaut-r4j | 11999 | 0.50 / 1.01 / 2.61 | 0.242 | 290.1 | 43.1 | 18000 |
| quarkus-baseline | 13883 | 0.54 / 6.74 / 146.82 | 0.209 | 327.2 | 283.9 | 18000 |
| quarkus-cata | 13997 | 0.48 / 1.06 / 2.46 | 0.204 | 332.7 | 40.7 | 18000 |
| quarkus-r4j | 13995 | 0.45 / 0.92 / 2.51 | 0.203 | 346.2 | 45.1 | 24000 |

Todas las peticiones de ambas etapas fijas respondieron 200, salvo 16 y 64 rechazos (503) en las dos celdas de `spring-r4j` de la fase local y 94 en `java-r4j` de la fase zero.

Lo que muestra la llamada barata:

- **Sin downstream, resilience4cata sigue sin costar CPU que se distinga del ruido.** Una petición cuesta de 0.040 a 0.063 ms de CPU, cinco veces menos que detrás del stub de 2 ms, y el servicio con resilience4cata queda a entre −0.005 y +0.003 ms de su baseline; las dos celdas del mismo servicio difieren en 0.001 a 0.003 ms. La allocation sube de 0.15 a 0.3 KB por petición en los frameworks y de 1.0 a 1.1 KB en Java sin framework; p50 y p99 no se mueven.
- **Resilience4j ahora se nota, en todos los frameworks.** Cuesta de 0.023 a 0.027 ms más de CPU por petición que el baseline con su API core (`java-r4j`, `quarkus-r4j`, +54 a +56 %), 0.037 ms en Micronaut (+93 %) y de 0.063 a 0.065 ms en Spring Boot (+100 a +103 %, ambas celdas), frente a 0.003 ms entre dos celdas del mismo servicio, y por debajo del 16 % que la CPU se movió entre las corridas A y B de arriba (0.008 ms a este coste); detrás del stub de 2 ms la API core quedaba dentro del ruido. Asigna de 1.5 KB (Quarkus) a 8.6–9.5 KB (Spring Boot) más por petición, y su p99 es mayor en Java sin framework (0.48 frente a 0.33 a 0.36 ms), Spring Boot (0.76 a 0.86 frente a 0.29 a 0.39 ms) y Micronaut (0.38 frente a 0.28 ms), no en Quarkus. Decenas de microsegundos es mucho más que las decenas de nanosegundos en que difieren las políticas en las secciones de arriba: la causa más probable, que esta corrida no aisló, es cómo aplica Resilience4j un timeout, un future en otro hilo (virtual) por llamada, que resilience4cata no necesita.
- **El throughput solo separa a Spring Boot.** Todos los servicios locales salvo `spring-r4j` sostuvieron el último escalón de la rampa, 46 000 peticiones por segundo (con un pico logrado de unas 45 600): es el límite del generador de carga, no de los servicios. `spring-r4j` sostuvo 30 000 en ambas celdas; los demás, al menos 46 000.
- **Con una llamada al downstream, aunque sea a 0 ms, domina el cliente HTTP.** La CPU sube a 0.20 a 0.34 ms por petición. resilience4cata frente a Resilience4j: Java sin framework 0.220 a 0.223 frente a 0.232 a 0.233 ms (ambos repetidos, alrededor de un 5 %), Spring Boot 0.257 frente a 0.333 a 0.342 ms, Micronaut 0.204 frente a 0.242 ms, Quarkus 0.204 frente a 0.203 ms. Todos los servicios sostuvieron 18 000 peticiones por segundo salvo `spring-r4j` (14 000, ambas celdas) y `quarkus-r4j` (24 000, una celda; los escalones están separados por 4 000 a 6 000).
- **Los baselines de la fase zero tuvieron peores colas, sin explicar.** `java-baseline`, `micronaut-baseline` y `quarkus-baseline` tuvieron p99.9 de 13 a 147 ms y de 112 a 284 ms de pausas de GC, donde los servicios con resilience4cata tuvieron de 2 a 4 ms y de 34 a 64 ms; `java-baseline` además asignó unos 10 KB más por petición que `java-cata` y descartó 6 885 llegadas; `spring-baseline` fue más leve (p99 1.51 frente a 0.64 a 0.66 ms). Cada baseline corrió una vez y la causa no se investigó, así que esta corrida no muestra que los servicios con resiliencia sean más rápidos que sin ella; los 0.005 a 0.03 ms menos de CPU que tienen ahí caben en lo que esa diferencia podría explicar.

## 1.4.0 frente a 1.3.0, antes de la release (2026-12-21, AWS Graviton3) :id=release-1-4-final

Todos los benchmarks otra vez, ejecutados con `infra/bench.sh v1.3.0 636d2a41` en 19 máquinas `c7g.xlarge` (JDK 21; el benchmark de calibración varió un 0.6 % entre ellas): 536 unidades de benchmark y número de threads, 3 forks cada una, las dos versiones en la misma máquina. `636d2a41` es `main` con todo lo que la 1.4.0 añade desde [la primera ejecución completa](#release-1-4): deadlines, `@Timeout(total)`, el conteo de intentos y el orden de `Pipeline`.

**Más rápido que 1.3.0**, más allá del error y en un 5 % o más:

| | Threads | 1.3.0 | 1.4.0 |
|---|---:|---:|---:|
| Retry async, primer intento ya terminado | 1 | 24.8 ns | **8.6 ns** |
| Retry async + breaker + timeout + bulkhead | 1 | 87.9 ns | **68.3 ns** |
| Rate limiter async | 4 | 1093.8 ns | **267.6 ns** |
| Retry de `Mono` | 1 | 140.7 ns | **115.9 ns** |
| `Mono` con retry + breaker + timeout + bulkhead | 1 | 201.0 ns | **172.2 ns** |
| Rate limiter de `Mono` | 4 | 1128.2 ns | **381.9 ns** |
| `Flux` con retry + breaker + timeout + bulkhead | 1 | 755.3 ns | **704.9 ns** |
| Rate limiter de `Flux` | 4 | 896.6 ns | **409.9 ns** |

**Más lento que 1.3.0**, más allá del error:

- **Un rechazo de un rate limiter agotado, 34 → 68 ns**, con uno y cuatro threads: la segunda lectura del reloj de [su corrección](#rate-limiter-clock-first), como estaba previsto.
- **Una llamada que falla una vez y se reintenta, de 0.2 a 0.7 ns más**: 6.9 → 7.6 ns (`RetryBenchmark`, un thread), 6.0 → 6.3 ns en el estilo de subclase, 6.1 → 6.3 ns en Spring Boot, 10.2 → 10.7 ns en Micronaut. El bucle ahora lleva el inicio del intento, y `onFailure` y `pause` comprueban si se cuentan los intentos ([conteo de intentos](#attempt-metrics)). El primer intento que acierta cuesta lo mismo que antes. En un Apple M1, el bean de Quarkus midió 6.8 → 7.2 ns, los mismos 0.35 ns.
- **La llamada reintentada de Quarkus, 6.2 → 9.5 ns con un thread**: solo en estas máquinas. El mismo código generado cuesta 0.2 ns más en Spring Boot, y 0.35 ns más en Quarkus en un Apple M1 (dos ejecuciones de 2 forks, alternando las versiones). Quarkus además pasó de 4.0.0 a 4.0.2 entre las dos builds.
- **`Pipeline` con seis políticas (`pipelineAll`), 73.7 → 80.7 ns con un thread**: la carrera de inlining descrita en [conteo de intentos](#attempt-metrics), que empezó con ese cambio (74.2 → 81.3 ns entre `e496dbc` y `a73cb014` el 2026-12-16). El código generado con las mismas políticas queda dentro del error (73.6 → 75.7 ± 3.5 ns), y en un Apple M1 `pipelineAll` midió 50.4 ns antes de ese cambio y 50.3 ns después (dos ejecuciones de 2 forks cada una). No se corrige para la 1.4.0: sin una máquina que lo reproduzca, un cambio solo movería la carrera a otro sitio.
- **Un timeout async en los beans de los frameworks, 3.7 → 3.9 a 4.0 ns** (4.2 → 4.5 ns en Micronaut), y el timeout síncrono 22.2 → 23.0 ns con un thread. El timeout ahora también comprueba si hay un deadline, una lectura de un campo estático mientras nunca se abrió ninguno; esta ejecución no aísla si esa es la causa.
- Con cuatro threads, `pipelineFour`, `pipelineAll` y `generatedAll` subieron de un 26 a un 31 % con errores de hasta ± 95 ns, mientras las mismas filas con un thread no se movieron: el ruido de contención ya visto en [el orden del pipeline](#pipeline-order).

**Frente a Resilience4j 2.4.0**: todos los pares emparejados por nombre (la misma clase y número de threads, `resilience4cataX` frente a `resilience4jX`), 142, fueron más rápidos en resilience4cata. Los más ajustados: un bulkhead con espera y slots libres con un thread (18.6 frente a 20.1 ns), un rate limiter alrededor de un `Flux` con un thread (227.0 frente a 234.2 ns), y un hedge que se dispara (1060.3 frente a 1067.5 µs, donde el retardo del hedge es casi todo el tiempo).

## Gate de allocations

En los runners compartidos de CI los tiempos son ruido, pero los bytes asignados por operación no, así que CI decide con ellos. `./gradlew :benchmark:allocationCheck` corre cada benchmark listado en `benchmark/allocation-budgets.properties` con ajustes cortos en tres forks (`-f 3 -wi 3 -w 200ms -i 3 -r 200ms -t 1 -prof gc`) y falla si el fork que menos asigna llega a su presupuesto + 1 B/op, o si un benchmark falta en los resultados. Tres forks porque C2 decide una vez por JVM si elimina un objeto (scalar replacement): un fork mantiene los mismos bytes en todas sus iteraciones, y el siguiente puede asignar uno o dos objetos más. En el runner de CI (x86), 21 ejecuciones del gate con un fork midieron `FluxBenchmark.resilience4cataPipelineStack` en 696, 728, 752 y 776 B y `resilience4cataTimeout` entre 384 y 440 B, así que el gate fallaba de vez en cuando en cambios que no asignan nada; un calentamiento más largo llevó todos los forks al valor más alto (Apple M1). Una allocation nueva en el código aparece en todos los forks, así que el fork más bajo la sigue detectando. La tabla muestra los bytes de cada fork. Imprime una tabla y escribe `benchmark/build/jmh/allocation-report.md`; el workflow `alloc-gate` lo corre en cada PR. Agregar un benchmark es una línea: `<ClaseBenchmark>.<método> = <bytes por op>`. Un benchmark cuyas forks se reparten a menudo entre dos valores puede correr en más: una línea `extraForks.<ClaseBenchmark>.<método> = <forks>` lo vuelve a correr en esa cantidad de forks (`allocationExtraForks`), y su fork más baja se toma de todas ellas. `AsyncBenchmark.pipelineFallback` corre en cinco: mide 72 o 96 B, también con el código de la 1.3.0, y en el runner de CI cerca de cuatro forks de cada diez caen en 96 B, así que una vez las tres cayeron ahí.

Presupuestos: 0 B/op en todo camino sincrónico de éxito y de rechazo (retry, circuit breaker por cantidad/tiempo/abierto, rate limiter libre/agotado, bulkhead libre/lleno/con espera, timeout, classifiers, código generado y `Pipeline`, incluidos `run` y una lambda que captura, subclase y wrapper). Los caminos async asignan sus futures: 48 B para el retry; desde 0.11.0, 24 B (una copia completada) para el circuit breaker, el bulkhead, el rate limiter, el adaptive limit y el timeout sobre un stage ya completado ([arriba](#flux-and-done-stages)), y 152 B para el stack de cuatro políticas (200 B antes) y 200 B para un timeout sobre un stage pendiente (medido 191–192 B; el trabajo compartido del thread del timer varía unos pocos bytes, y 8 B de margen siguen siendo menos que un objeto por llamada). Medido en local con JDK 21 (Apple M1), 2026-10-24. `CircuitBreakerBenchmark.*Open` (breaker forzado a abierto, todas las llamadas rechazadas) se agregó para el gate; ahí Resilience4j usa `writableStackTraceEnabled(false)`, para que la comparación sea justa.

## Prueba de carga larga

Una fuga de unos pocos bytes por llamada, o de un objeto por cada hilo que alguna vez hizo una llamada, no se ve en una prueba de segundos. `./gradlew :examples:soakTest -Psoak.duration=2h` (por defecto 2 minutos) corre todas las políticas, sincrónicas, async, `Mono` y `Flux`, más un `Pipeline`, con relojes reales. La carga viene de hilos de plataforma y de hilos virtuales nuevos. Los backends responden, fallan, responden tarde o no responden nunca, y un segundo de cada cuatro es una tormenta de fallas, así que los breakers se abren y se cierran todo el tiempo. Algunos llamadores cancelan. El heap está fijo en 512 MB, y unas 60 veces durante la corrida la prueba mide:

- el heap después de un GC completo;
- los hilos de la librería;
- los hilos para los que el watchdog de timeouts guarda scopes;
- las tareas de timers;
- los meters de Micrometer, las series de OpenTelemetry (los dos módulos escuchan el registry; OpenTelemetry exporta cada segundo con un reader periódico) y las instancias del registry.

Falla si:

- el heap más bajo después de GC en el último cuarto de la corrida queda más de 16 MB (`-Psoak.heapBudgetMb`) sobre el más bajo entre el 20% y el 45%;
- después del calentamiento aparece un hilo de la librería o una instancia del registry, o hay un meter o una serie de OpenTelemetry que no pertenece a ninguna instancia;
- cuando la carga se detiene, OpenTelemetry y Micrometer no contaron los mismos eventos;
- cuando termina la carga queda una llamada, una tarea de timer, un slot de bulkhead o de adaptive limit, o el scope del watchdog de un hilo muerto;
- hay una falla inesperada o Reactor descarta un error. Un caso se cuenta pero se permite: que el propio operador `timeout` del llamador descarte un error que compitió con su cancelación, algo que las reglas de Reactive Streams permiten.

El informe queda en `examples/build/soak/report.md`, con un volcado de heap si el heap creció. El workflow `soak` corre la prueba cada semana durante 2 horas en JDK 21 y 25, o a mano con la duración que se elija, y copia el informe al resumen del job.

La prueba se verificó por mutación, en local con JDK 21 (Apple M1, 8 CPUs), el 2026-10-31:

- Con un watchdog que nunca olvida los hilos muertos, la prueba falló al minuto: falló el control del watchdog (89.576 hilos registrados) y también el del heap (22,7 → 46,5 MB).
- Guardando todas las tareas async con demora, el control del heap falló a los dos minutos (50,8 → 158,0 MB).

### En las aplicaciones de los frameworks :id=soak-frameworks

Un framework añade estado propio alrededor de las políticas: beans con scope de petición, su registro de métricas, su propagación de contexto y sus endpoints. `./gradlew :spring:soakTest`, `:micronaut:soakTest` y `:quarkus:it:soakTest` (`-Psoak.duration`, 2 minutos por defecto) ejecutan una aplicación Spring Boot (MVC sobre Tomcat, con hilos virtuales), una Micronaut (Netty) y una Quarkus (Quarkus REST) bajo carga HTTP desde 16 hilos. Cada una sirve las mismas operaciones: un retry alrededor de un breaker, un timeout dentro de un bulkhead, un retry async alrededor de un timeout, un rate limiter, y un bean con scope de petición con un retry sin nombre y un breaker con nombre, así que cada petición crea una instancia. Todas llaman a un backend que responde, falla o responde demasiado tarde, con una tormenta de fallos un segundo de cada cuatro.

Dos peticiones de cada tres llevan una marca, que la aplicación pone en su contexto: la propagación de contexto de Micrometer en Spring, el contexto propagado en Micronaut, el contexto de OpenTelemetry en Quarkus. El backend comprueba que cada intento encuentra la marca de su propia petición, también un reintento en el hilo de la librería, y que no encuentra ninguna cuando la petición no llevaba. Una vez por segundo la prueba también lee los endpoints de health, `resilience4cata` y eventos (en Quarkus, health y métricas). El heap está fijo en 512 MB, y la prueba falla si:

- el heap tras GC crece más de 32 MB (`-Psoak.heapBudgetMb`), comparado como en la prueba anterior;
- aparece un hilo de la librería o una instancia de política tras el calentamiento, los meters `r4c.*` del registro del framework crecen en más de 8 (un meter aparece con el primer evento de su tipo), o los hilos de plataforma crecen en más de 32;
- una llamada encuentra la marca de otra petición, o una llamada sigue en el backend cuando la carga para;
- una operación nunca respondió o nunca falló, ningún breaker se abrió, ningún timeout saltó, o un endpoint respondió algo distinto de 200 o 503.

Los informes van a `build/soak/report.md` en cada proyecto. El workflow `soak` ejecuta cada aplicación durante una hora, cada semana, junto a la prueba anterior. Diez minutos por aplicación, en local con JDK 21 (Micronaut con JDK 25), Apple M1 (8 CPUs), 2026-12-12:

| | Spring Boot 4.2.0 | Micronaut 5.2.25 | Quarkus 4.0.0 |
|---|---:|---:|---:|
| Llamadas | 3.739.880 | 3.635.082 | 3.609.919 |
| Marcas comparadas | 3.355.262 | 3.275.023 | 3.241.335 |
| Heap tras GC, 20–45 % → último cuarto | 29,4 → 26,5 MB | 19,7 → 19,3 MB | 83,3 → 81,7 MB |
| Meters `r4c.*`, como máximo | 48 | 47 | 46 |
| Instancias de política | 9 | 9 | 9 |
| Comprobaciones superadas | todas | todas | todas |

La prueba se verificó por mutación en la aplicación Spring Boot, dos minutos cada vez:

- Con un backend que guarda 100 bytes de cada llamada, falló el control del heap (44,4 → 90,5 MB).
- Con la propagación de contexto de Spring desactivada, falló el control de las marcas: 119.212 llamadas no encontraron ninguna.
