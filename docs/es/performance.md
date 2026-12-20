# Rendimiento

Lo que cuesta resilience4cata por llamada, medido contra Resilience4j 2.4.0 con configuración equivalente, y cómo reproducirlo.

El bajo overhead es la razón de ser de resilience4cata: el annotation processor genera código lineal para cada método, así que una llamada exitosa pasa por unas pocas lecturas de campos y, en la mayoría de las políticas, sin allocation, sin lock y sin lectura del reloj. Esta página resume las mediciones; [Benchmarks en detalle](benchmarks.md) tiene cada ejecución, su configuración y cómo se llegó a cada número.

## Qué se mide, y con qué justicia :id=method

- **JMH 1.37**, 3 forks × 5 × 1 s de calentamiento y 5 × 1 s de medición, con `-prof gc` para los bytes asignados por llamada. JMH a secas, sin plugin de Gradle.
- **Configuración equivalente en ambas librerías**: mismos intentos, delays, tamaños de ventana, umbrales y límites; sin event listeners; los fallos son excepciones preasignadas y sin stack trace, para que ninguna de las dos librerías pague por crearlas. Las excepciones de rechazo de Resilience4j llevan `writableStackTraceEnabled(false)`.
- **Los ajustes hechos por justicia están documentados** en el Javadoc de cada benchmark. El principal: Resilience4j 2.4.0 llama a `Thread.sleep` entre intentos incluso con un delay de cero, así que la comparación de retry usa una variante sin ese sleep (`resilience4jRetryOnceNoSleep`), que es el mejor caso de Resilience4j.
- **Diferencias de comportamiento que los números incluyen**: el breaker de Resilience4j siempre mide el tiempo de las llamadas (resilience4cata solo cuando se configura `slowCallDuration`); el `TimeLimiter` de Resilience4j necesita un `Future`, así que una llamada síncrona tiene que ir a otro thread (resilience4cata le aplica el timeout en el thread del llamador).
- **Dos máquinas, nunca mezcladas**: una AWS `c7g.xlarge` (4 núcleos Graviton3, sin SMT, reloj fijo, Amazon Corretto 21), y una laptop Apple M1 (JDK 21) para rondas anteriores. Los números de máquinas distintas no son comparables.
- Un benchmark con un solo método decorado es el mejor caso de Resilience4j: el JIT ve un solo tipo en cada call site. Las aplicaciones reales tienen muchos.
- **Tiempo medio por llamada, en un bucle cerrado** (JMH `AverageTime`): cada thread vuelve a llamar en cuanto termina la llamada anterior. Eso esconde las colas: con contención el rate limiter aparca los threads que pierden una carrera, y con cuatro threads saturando un limiter entre el 0,1 % y el 1 % de las llamadas esperan 110 µs o más (las de Resilience4j: 910 µs en p99.9). El bulkhead no tiene esa cola. Percentiles: [benchmarks](benchmarks.md#percentiles).
- **Solo ARM por ahora**: Graviton3 y Apple M1. x86-64 todavía no se ha medido; allí los atómicos son barreras completas y el reloj es barato, así que el orden de algunos resultados puede cambiar.

## Resultados principales :id=headline

> [!MEASURED]
> AWS `c7g.xlarge` (Graviton3), JDK 21, frente a Resilience4j 2.4.0, nanosegundos y bytes asignados por llamada, el código de 1.4.0, todas las filas de una sola ejecución: [1.4.0 frente a Resilience4j (2026-12-07)](benchmarks.md#release-1-4), salvo las filas del rate limiter, medidas de nuevo tras su corrección en [el rate limiter con contención (2026-12-07)](benchmarks.md#rate-limiter-clock-first). El breaker de Resilience4j en modo `SYNCHRONIZED`, el más rápido en estas ejecuciones.

| Escenario | Threads | resilience4cata | Resilience4j 2.4.0 |
|---|---:|---:|---:|
| Retry, el primer intento tiene éxito | 1 | **1.3 ns**, 0 B | 22.9 ns, 0 B |
| Retry, falla una vez y luego tiene éxito (Resilience4j sin su `sleep(0)`) | 1 | **6.7 ns**, 0 B | 62.7 ns, 16 B |
| Circuit breaker, todas las llamadas tienen éxito | 1 | **1.9 ns**, 0 B | 90.5 ns, 0 B |
| Circuit breaker, todas las llamadas tienen éxito | 4 | **1.9 ns**, 0 B | 841 ns, 2 B |
| Circuit breaker, una de cada 1 000 llamadas falla | 4 | **10.8 ns**, 0 B | 992 ns, 18 B |
| Circuit breaker, una de cada 100 llamadas falla | 4 | **71.7 ns**, 0 B | 1052 ns, 26 B |
| Circuit breaker, una de cada diez llamadas falla | 4 | **239 ns**, 0 B | 881 ns, 2 B |
| Rate limiter, permisos libres | 4 | **184 ns**, 0 B | 268 ns, 40 B |
| Rate limiter, agotado (todas las llamadas rechazadas) | 4 | **68.1 ns**, 0 B | 1623 ns, 497 B |
| Bulkhead, slots libres | 1 | **17.3 ns**, 0 B | 20.0 ns, 0 B |
| Bulkhead, slots libres | 4 | **194 ns**, 0 B | 379 ns, 0 B |
| Bulkhead, lleno (todas las llamadas rechazadas) | 1 | **2.3 ns**, 0 B | 136 ns, 416 B |
| Timeout, llamada síncrona que termina a tiempo (Resilience4j: `TimeLimiter` + executor) | 1 | **22.6 ns**, 0 B | 8463 ns, 176 B |
| Timeout async, stage todavía pendiente | 1 | **155 ns**, 176 B | 602 ns, 239 B |
| Timeout async, stage todavía pendiente | 4 | **461 ns**, 192 B | 1586 ns, 234 B |

Leyendo la tabla con honestidad:

- **Los 1.9 ns del circuit breaker valen mientras su ventana no tiene fallos.** Entonces una llamada solo lee un campo. En cuanto las últimas `windowSize` llamadas incluyen un fallo o una llamada lenta, cada llamada escribe el cursor compartido de la ventana. Con cuatro threads eso cuesta 10.8 ns con un 0.1 % de fallos, 71.7 ns con un 1 % y 239 ns con un 10 %, frente a unos 1 000 ns de Resilience4j con cualquier tasa: 92×, 15× y 3.7× en vez de 440× ([tasas de fallos realistas](benchmarks.md#failure-rates)).
- **Resilience4j hace trabajo por llamada que resilience4cata no hace**: su retry cuenta cada llamada en sus métricas internas (contadores `LongAdder`), y su breaker siempre mide el tiempo de las llamadas. resilience4cata no mantiene ningún contador por llamada fuera de la ventana del breaker ([por qué no hay métricas de éxito](faq.md#success-metrics)).
- **El bulkhead con slots libres en un thread era un empate** (20.5 contra 20.4 ns, ambos un atómico para tomar y otro para devolver) hasta que el slot se devolvió con una suma volátil, que resultó más rápida que una solo release en Graviton3: 17.3 ns.
- **Los caminos con contención cuestan cientos de nanosegundos en ambas librerías.** El caso mixto del breaker con cuatro threads (239 ns) está dominado por un único cursor de ventana compartido que cada llamada avanza; el bulkhead y el rate limiter con cuatro threads pagan por un contador compartido, y el rate limiter aparca los threads que pierden una carrera sobre él.
- **El timeout síncrono es la política síncrona más cara** (22.6 ns en un thread). La comparación con Resilience4j no es equivalente: su `TimeLimiter` pasa la llamada a otro thread, que es donde se van la mayoría de sus 8.5 µs.
- **Las llamadas async asignan memoria en ambas librerías**: cada capa devuelve un future nuevo. Los caminos async de resilience4cata no están libres de allocations; solo los síncronos.
- **El rate limiter lee el reloj una vez por llamada admitida**, en ambas librerías, y resilience4cata dos veces por rechazo; esa lectura es la mayor parte de su costo (en Apple Silicon, `System.nanoTime()` por sí solo cuesta unos 21 ns en un thread y 163 ns con cuatro; ver [Rate limiter, 1 y 4 threads](benchmarks.md#rate-limiter-1-y-4-threads-2026-10-24)).

### Classifiers, Pipeline y clases anotadas :id=more

> [!MEASURED]
> Misma máquina y ronda que arriba ([Cierre del MVP](benchmarks.md#cierre-del-mvp-classifier-pipeline-eventos-testkit-2026-10-24-aws-graviton3), [clases anotadas](benchmarks.md#clases-anotadas-genéricos-overrides-de-config-bulkhead-con-ticker-2026-10-24-aws-graviton3)), todas las llamadas tienen éxito, 0 B del lado de resilience4cata.

| Escenario | Threads | resilience4cata | Resilience4j 2.4.0 |
|---|---:|---:|---:|
| Circuit breaker + classifier de resultados | 1 | **2.4 ns** | 102 ns, 24 B (`recordResult`) |
| Circuit breaker + classifier de resultados | 4 | **2.4 ns** | 902 ns, 18 B |
| Retry + circuit breaker + classifier | 1 | **2.7 ns** | 148 ns, 104 B |
| Retry + circuit breaker, código generado | 1 | **2.3 ns** | 175 ns, 288 B |
| Retry + circuit breaker, `Pipeline` programático | 1 | **2.9 ns** | (el mismo stack de Resilience4j) |
| Retry, clase anotada (subclase) vs wrapper de interfaz | 1 | 1.0 vs 1.2 ns | — |

- Un `Pipeline` cuyo único call site `call.call()` ya vio otros cinco pipelines midió **7.9 ns** en lugar de 2.9 ns: con muchos pipelines en una aplicación, ese call site se vuelve megamórfico. El código generado tiene un call site por método y no paga esto.

### Métodos Mono y Flux (Project Reactor) :id=reactor

> [!MEASURED]
> AWS `c7g.xlarge` (Graviton3), JDK 21, contra los operadores de resilience4j-reactor 2.4.0 con la misma configuración, todas las llamadas funcionan. De [1.4.0 frente a Resilience4j (2026-12-07)](benchmarks.md#release-1-4).

Métodos `Mono`, con el valor ya disponible al suscribirse salvo que se indique:

| Escenario | Hilos | resilience4cata | Resilience4j 2.4.0 |
|---|---:|---:|---:|
| Circuit breaker | 1 | **106 ns**, 176 B | 244 ns, 248 B |
| Circuit breaker | 4 | **107 ns**, 176 B | 1399 ns, 234 B |
| Retry, el primer intento funciona | 1 | **112 ns**, 176 B | 726 ns, 1000 B |
| Timeout | 1 | **105 ns**, 176 B | 3154 ns, 1344 B |
| Timeout, el valor llega después | 1 | **442 ns**, 488 B | 3746 ns, 1800 B |
| Bulkhead | 1 | **124 ns**, 176 B | 158 ns, 200 B |
| Retry + breaker + timeout + bulkhead | 1 | **172 ns**, 280 B | 4339 ns, 2624 B |

Métodos `Flux`, un stream completo de diez elementos salvo que se indique:

| Escenario | Hilos | resilience4cata | Resilience4j 2.4.0 |
|---|---:|---:|---:|
| Circuit breaker | 1 | **188 ns**, 264 B | 272 ns, 216 B |
| Circuit breaker | 4 | **186 ns**, 272 B | 1356 ns, 218 B |
| Retry, el primer intento funciona | 1 | **227 ns**, 288 B | 1199 ns, 1024 B |
| Timeout (reiniciado por cada elemento) | 1 | **669 ns**, 360 B | 28988 ns, 3964 B |
| Timeout, mil elementos | 1 | **45 µs**, 360 B | 2656 µs, 241594 B |
| Retry + breaker + timeout + bulkhead | 1 | **704 ns**, 408 B | 31692 ns, 5104 B |

- Suscribirse sin políticas cuesta 52 ns y 88 B para un `Mono.just`, 56 ns y 96 B para diez elementos, en esta máquina; cada fila lo incluye.
- El caso más ajustado: un rate limiter alrededor de un `Flux` en un thread (228 contra 233 ns). Con cuatro threads, el rate limiter alrededor de un `Flux` midió 977 contra 869 ns antes de [su corrección](benchmarks.md#rate-limiter-clock-first) y no se midió de nuevo; alrededor de un `Mono`, 398 contra 689 ns después de ella. Un timeout de `Flux` cuesta unos 45 ns por elemento, sin un timer por elemento; el de Resilience4j programa uno por elemento. Los métodos reactivos asignan memoria, como todo camino async; la puerta de asignación vigila sus bytes.

### Muchos servicios en una aplicación :id=many-services

> [!MEASURED]
> Apple M1, JDK 21, cuatro servicios no relacionados, cada uno con su propio retry, una llamada a cada uno por operación. De [Retry, cuatro servicios](benchmarks.md#retry-cuatro-servicios-2026-10-23).

| Por llamada | resilience4cata | Resilience4j 2.4.0 |
|---|---:|---:|
| Overhead, el primer intento tiene éxito | **0.6 ns**, 0 B | 21.3 ns, 80 B |
| Overhead, falla una vez y luego tiene éxito | **9.4 ns**, 0 B | 273 ns, 16 B (sin su `sleep(0)`) |

Con cuatro suppliers decorados compartiendo el call site de Resilience4j, su camino de éxito empieza a asignar 80 B por llamada; las clases generadas de resilience4cata tienen cada una su propio call site y se mantienen en 0 B.

### En un servicio HTTP :id=http-service

> [!MEASURED]
> AWS Graviton3, JDK 21, 14 servicios (Java sin framework, Spring Boot, Micronaut y Quarkus; sin resiliencia, con resilience4cata, con Resilience4j 2.4.0 y con la del propio framework) que llaman a un stub a través de un retry, un circuit breaker, un timeout y un bulkhead, 2 000 peticiones por segundo desde k6, dos corridas. De [Prueba de carga HTTP](benchmarks.md#http-load-test).

Donde una petición cuesta 2,4 ms y de 220 a 320 µs de CPU, los nanosegundos de las políticas no se ven: con resilience4cata la mediana, el p99 y la CPU por petición quedan dentro del ruido entre corridas del mismo servicio sin resiliencia, y la asignación sube a lo sumo 1 200 bytes por petición. Lo que se ve es cómo llega una integración a la llamada: las integraciones de Resilience4j para Spring Boot y Micronaut la corren en su propio future para su time limiter, y cuestan de 0,06 a 0,16 ms más de CPU por petición que el servicio sin resiliencia. La API core de Resilience4j, en Java sin framework y en Quarkus, queda dentro del ruido de resilience4cata en CPU. La tasa sostenible más alta (de 12 000 a 22 000 peticiones por segundo con 4 núcleos) no separa a los servicios más allá de su ruido.

| Spring Boot, stub sano | p99, corrida A | CPU por petición, corrida A / B | Asignado, corrida A / B |
|---|---:|---:|---:|
| Sin resiliencia | 2.59 ms | 0.274 / 0.315 ms | 55.4 / 57.9 MB/s |
| resilience4cata | 2.57 ms | 0.263 / 0.275 ms | 57.8 / 57.5 MB/s |
| Resilience4j, `@TimeLimiter` sobre un future | 2.84 ms | 0.438 / 0.374 ms | 73.0 / 69.9 MB/s |

> [!MEASURED]
> Las mismas máquinas y servicios, sin el downstream: el método protegido es una búsqueda en memoria, o el stub responde sin latencia añadida, a una tasa fija por debajo del límite del servicio más lento, con cuatro celdas corridas dos veces. De [La llamada protegida barata](benchmarks.md#http-cheap-call).

Cuando la llamada protegida es barata, una petición cuesta de 0.04 a 0.06 ms de CPU, y la diferencia sí se nota, aunque no del lado de resilience4cata: los servicios con resilience4cata quedan a entre −0.005 y +0.003 ms de CPU por petición del servicio sin resiliencia, más o menos el ruido entre dos celdas del mismo servicio (0.001 a 0.003 ms), mientras que Resilience4j cuesta de 0.023 a 0.065 ms más (+54 a +103 %) en todos los frameworks, con un p99 mayor en tres de los cuatro. La causa más probable, que esta corrida no aisló, es cómo aplica Resilience4j un timeout, un future en otro hilo por llamada, más que los nanosegundos de las políticas. Solo `spring-r4j` sostuvo una tasa menor (30 000 peticiones por segundo, frente al límite del generador de carga, unas 45 600, en los demás). Con el stub a 0 ms el cliente HTTP lleva la CPU de vuelta a 0.20 a 0.34 ms por petición, y Resilience4j cuesta alrededor de un 5 % más en Java sin framework, de 0.04 a 0.09 ms más en Micronaut y Spring Boot, y lo mismo en Quarkus.

| Sin downstream, CPU por petición | Java sin framework | Spring Boot | Micronaut | Quarkus |
|---|---:|---:|---:|---:|
| Sin resiliencia | 0.050 ms | 0.063 ms | 0.040 ms | 0.041 ms |
| resilience4cata | 0.051 / 0.052 ms | 0.061 / 0.058 ms | 0.041 ms | 0.044 ms |
| Resilience4j | 0.077 ms | 0.128 / 0.126 ms | 0.077 ms | 0.064 ms |

## El gate de cero allocations :id=allocation-gate

Las allocations se comprueban en cada pull request. `./gradlew :benchmark:allocationCheck` ejecuta los benchmarks listados en `benchmark/allocation-budgets.properties` con `-prof gc` y falla si alguno asigna su presupuesto + 1 B por llamada. **Todo camino síncrono de éxito y de rechazo tiene un presupuesto de 0 B**: retry, circuit breaker (ventanas por conteo y por tiempo, abierto), rate limiter, bulkhead, timeout, classifiers, código generado y `Pipeline` (también con una lambda que captura). Los caminos async tienen presupuestos para sus futures (48 B para un retry, 24 B para otra política cuyo stage ya está completo). Una excepción que el gate no ve: la primera llamada con timeout en un thread nuevo registra ese thread en el watchdog del timeout, unos 270 B, lo que importa con un virtual thread nuevo por petición ([un timeout por virtual thread nuevo](benchmarks.md#review-fixes)). Detalles en [Gate de allocations](benchmarks.md#gate-de-allocations).

Los eventos asignan memoria solo cuando alguien escucha: un tipo de evento sin listeners cuesta un null check en el camino de fallo o de rechazo, que se midió en 0.3 ns en un bulkhead lleno.

## El contrato de rendimiento :id=contract

Los objetivos que el proyecto se impone, y cómo se comprueba cada uno:

| Objetivo | Cómo se comprueba |
|---|---|
| **0 B/op** en el camino de éxito de cada política y de una pila completa (la primera llamada con timeout de un thread: unos 270 B, una vez) | JMH `-prof gc` en CI: `./gradlew :benchmark:allocationCheck` hace fallar un pull request si un benchmark listado alcanza su presupuesto + 1 B/op (0 para todo camino síncrono; valores medidos para los futures async) |
| Sin locks ni `synchronized` en los caminos calientes | revisión de código, escenarios de contención en JMH |
| Código generado monomórfico y en línea recta por método; sin cadenas de lambdas compartidas | JMH con un perfil de JIT contaminado, `-XX:+PrintInlining` |
| Ninguna lectura del reloj en un camino de éxito salvo que una funcionalidad la necesite (rate limiting, detección de llamadas lentas, ventanas por tiempo, la latencia del adaptive limit, el `maxDuration` de un retry); cada una de esas políticas lee el reloj por su cuenta, así que una pila de ellas lo lee más de una vez | revisión de código |
| Excepciones de rechazo preasignadas y sin stack trace; eventos asignados solo si alguien escucha | escenarios de rechazo en JMH (breaker abierto, bulkhead lleno, rate limiter agotado), con gate de 0 B/op en CI |
| Estructuras lock-free correctas | jcstress, en CI en x86 y ARM después de cada push a main y cada noche, y cada semana en su modo por defecto, más largo, en ARM |
| Comparación publicada y reproducible con Resilience4j 2.4.0 | el módulo `benchmark`, con configuración equivalente de Resilience4j y notas de equidad ([Benchmarks en detalle](benchmarks.md)) |

La mayoría de las llamadas reales están limitadas por I/O (milisegundos), así que lo importante es un overhead cercano a cero que se mantiene con muchos threads, no solo la velocidad bruta.

## Qué lo hace barato :id=why

- **Código generado, por método y lineal**: sin una lambda decoradora compartida, así que el JIT hace inline de cada call site con un solo tipo de receptor.
- **Nada asignado en caso de éxito**, y los rechazos lanzan una única excepción preasignada y sin stack trace por instancia.
- **Sin locks** en ningún camino de llamada, y atómicos elegidos midiendo: un compare-and-set acquire en lugar de un fence completo para tomar un slot llevó el bulkhead libre de 23.2 a 9.3 ns en Apple M1 ([Bulkhead, 1 y 4 threads](benchmarks.md#bulkhead-1-y-4-threads-2026-10-23)), mientras que devolverlo con una suma volátil resultó más rápido que una suma solo release en Graviton3 ([contadores al devolver](benchmarks.md#release-counters)).
- **Sin escrituras compartidas mientras todo está sano**: un breaker cuya ventana contiene solo éxitos rápidos se comprueba con una lectura por llamada.
- **Sin lecturas del reloj** a menos que una funcionalidad las necesite (detección de llamadas lentas, ventanas por tiempo, rate limiting, la latencia del adaptive limit, el `maxDuration` de un retry). Los timeouts usan un thread watchdog compartido en lugar de leer el reloj en cada llamada.

## Reprodúcelo :id=reproduce

Desde un clon del repositorio (JDK 17 o posterior para ejecutar Gradle; usa un toolchain de Java 21):

```bash
./gradlew :benchmark:jmh -Pjmh="RetryBenchmark -prof gc"                 # one benchmark class
./gradlew :benchmark:jmh -Pjmh="CircuitBreakerBenchmark -t 4 -prof gc"   # four threads
./gradlew :benchmark:jmh -PjmhJdk=25                                     # every benchmark on another JDK
./gradlew :benchmark:allocationCheck                                     # the allocation gate
```

Los resultados se escriben en `benchmark/build/jmh/results.json`. Las fuentes están en `benchmark/src/main/java/dev/resilience4cata/benchmark/`, cada una con su contraparte de Resilience4j y los ajustes hechos por justicia en su Javadoc. Mide en una máquina sin carga, con varios forks, y compara solo números de la misma máquina.
