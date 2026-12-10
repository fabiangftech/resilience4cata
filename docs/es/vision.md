# Hacia 2.0 y 3.0: un compilador de políticas de resiliencia :id=vision

resilience4cata nació como una librería de resiliencia sin proxies: un procesador de anotaciones escribe el código que
un framework construiría en ejecución. Como el procesador ve todas las políticas de un método antes de que el código
corra, puede hacer más que una librería: comprobar las políticas, explicar a qué suman y vincular cada una con lo que se
observa en producción. Esta página planea esa dirección en las dos próximas versiones mayores.

La [hoja de ruta](roadmap.md) cubre lo que tiene Resilience4j y el trabajo de la línea 1.x; esta página cubre lo que
viene después. Cada decisión es una propuesta hasta que empieza su pull request: el dueño la confirma o la cambia ahí.
Una tarea construida se marca como hecha aquí, con el número de su pull request. Las comprobaciones se ordenan por la
evidencia de que previenen incidentes reales ([fuentes](#sources)).

## La idea :id=idea

Un método protegido pasa por seis pasos: **declarar → validar → planificar → generar → demostrar → observar**. La
mayoría existen hoy, pero el plan se queda dentro del procesador y la telemetría no sabe de él.

| Paso | Hoy (1.4.0) | Estado |
|---|---|---|
| Declarar | Anotaciones de políticas, [bundles](guides/bundles.md), `@PolicyOrder`; una expectativa, [`@TimeBudget`](policies/README.md#time-budget) | Publicado; el tiempo es la única expectativa que se puede declarar |
| Validar | Errores `R4C-*` al compilar ([códigos de error](errors.md)) | Publicado |
| Planificar | El orden de las capas, el peor caso de un [presupuesto de tiempo](policies/README.md#time-budget), el [manifiesto](guides/configuration.md#manifest) | Opt-in: los atributos escritos y el peor caso |
| Generar | Código lineal por método, `<Type>$Resilient` | Publicado |
| Demostrar | `testkit` y su `ManualClock` ([testing](guides/testing.md)) | Publicado; los escenarios sobre código generado solo existen en los tests de este repositorio |
| Observar | Métricas de [Micrometer](guides/micrometer.md) y [OpenTelemetry](guides/opentelemetry.md) | Sin vínculo con el plan |

Ser más que una librería significa hacer del **plan compilado el producto**: algo que un equipo lee, compara entre
versiones, razona y contrasta con lo que se ejecuta. Ninguna otra librería ni proxy publica un plan así a partir del
código: el handler de resiliencia HTTP de .NET comprueba al arrancar que sus timeouts y la ventana de su breaker sean
coherentes, y los service mesh limitan los reintentos con presupuestos en ejecución sin analizarlos antes. El runtime
de `core` se queda, como el motor que ejecuta el plan.

Un equipo declara dos cosas: lo que aplica, las políticas, y lo que espera de ellas, un **contrato**: cuánto puede
tardar la operación, cuántas llamadas puede enviar al servicio de detrás, cuántas pueden correr a la vez y si es seguro
repetirla. `@TimeBudget` es la primera cláusula de ese contrato, y el compilador ya la comprueba contra las políticas.
El contrato es la herramienta del arquitecto: un límite que se revisa en un pull request y que cada build mantiene.

## Las reglas :id=rules

- **Versiones mayores reales, que empiezan por condiciones y no por fecha.** 2.0 y 3.0 son mayores en el sentido de la
  [compatibilidad](reference/compatibility.md): cada una puede romper lo que la línea anterior mantenía. Una ruptura se
  lista en la sección de su versión, más abajo, antes de empezar su trabajo, y llega con una guía de migración. Una
  mayor empieza solo cuando se cumplen [sus condiciones](#gate-2), y no se hace sin una ruptura que la necesite.
- **Primero opt-in, por defecto en la mayor.** Lo que una mayor activa por defecto sale antes como opt-in en una
  versión menor de la línea anterior (marcado `@Experimental` mientras se asienta), para que se use antes de ser el
  valor por defecto.
- **Primero la evidencia.** Las comprobaciones se construyen en el orden de la evidencia de que previenen incidentes, y
  cada hallazgo se informa como una nota: un build falla por un hallazgo solo cuando el proyecto lo pide, como hace un contrato.
- **El camino caliente sigue igual.** Sin asignaciones en el éxito, sin locks, sin leer el reloj si la función no lo
  necesita, y números de JMH antes y después de cualquier cambio a una política. El análisis ocurre al compilar y al
  crear una instancia, nunca en una llamada.
- **Comprobado, no sintetizado.** El equipo elige las políticas y sus números; el compilador los comprueba contra el
  contrato y deriva solo lo que se sigue de él por aritmética, impreso en el plan como si estuviera escrito. Nunca elige
  un número que necesite datos que no tiene: la latencia, la tasa de error o la capacidad del servicio de detrás.
- **La adaptación se queda dentro del plan.** En ejecución, una política puede bajar un límite y devolverlo hasta el
  techo del contrato, o renunciar a trabajo que el plan permite, como un intento que no puede terminar antes del
  deadline, pero nunca sobrepasa el peor caso del plan. Cada una de esas decisiones es un evento y una métrica, y se
  puede observar antes de aplicarla.
- **Medido, no prometido.** No se afirma un coste ni una velocidad antes de medirlos ([benchmarks](benchmarks.md)).
- **La librería termina en la telemetría.** Emite métricas; los dashboards y las alertas son de Grafana y similares.
- **Lo que ve un procesador de anotaciones.** Un procesador que corre en javac y en ecj, como se prueba este, ve
  firmas, no cuerpos de métodos, y no puede listar los recursos de sus dependencias. Qué método protegido llama a cuál
  se descubre entonces en ejecución, nunca al compilar.

## 1.x: el motor de ejecución :id=line-1

Hecho: las ocho políticas, sync, async y Reactor ([políticas](policies/README.md)); su semántica fijada por tests (qué
es un intento, qué se reintenta, un timeout por intento o alrededor del retry, qué se cancela, qué registra un
breaker); bundles y `@PolicyOrder` (1.3.0); presupuestos de tiempo y el manifiesto (1.4.0).

Lo que queda para 1.x, compatible con ella. Las tareas de 2.0 y 3.0 también salen aquí primero, como opt-in: su columna
*Sale* dice cuándo.

| ID | Tarea | Hecho cuando |
|---|---|---|
| R1-TEST-1 | La documentación dice lo que prueban los tests: cancelar una llamada async llega al delegado (`design.md`), el número de capa del timeout y el timeout alrededor de todo el retry (`policies/timeout.md`) | Las páginas coinciden con los tests, en todos los idiomas |
| R1-TEST-2 | Un test ejecuta la misma operación fallida con el breaker dentro y fuera del retry | Registra tres fallos dentro, uno fuera |
| R2-METRICS-1 | El test de aceptación en los dos módulos de métricas: una operación falla dos veces y tiene éxito al tercer intento | Una llamada lógica, tres intentos y un éxito se leen en las métricas |
| R2-METRICS-2 | Los intentos son una métrica propia, añadida junto a las métricas existentes: la duración de cada intento con su número, aparte de la llamada lógica, como los informa Polly (OpenTelemetry no tiene una convención para esto más allá de `http.request.resend_count` en HTTP). El código generado antes de 1.4.0 no informa intentos | El test de aceptación lee tres intentos sin fórmula; ninguna métrica cambia |
| R2-METRICS-3 | El contrato de métricas lista cada transición y cada razón por la que un retry o un hedge se rinde | `contract/metrics.txt` las tiene |
| R2-POLICY-1 | Un timeout por intento y un límite a toda la operación en un mismo método, mediante los [deadlines](roadmap.md#deadlines) planificados para 1.5.0; un intento que no puede terminar antes del deadline no empieza | Tests con un `ManualClock`, y el peor caso del presupuesto de tiempo lo conoce |
| R2-POLICY-2 | `Pipeline` acepta un orden, como `@PolicyOrder` | `Pipeline` y el código generado se comportan igual en cualquier orden |
| R2-COMPILER-1 | Cada error de compilación dice cómo corregirlo, o enlaza a su sección de la referencia de errores | Un test comprueba cada código |
| R2-COMPILER-2 | **Notas.** El procesador informa como nota, no como error, un hallazgo que el proyecto no pidió hacer cumplir; hoy solo informa errores. Una opción, con el nombre que decida su pull request, convierte las notas en errores | Un test muestra una nota con la que el build pasa, y la opción haciéndolo fallar |
| R2-CONTRACT-1 | **El contrato.** `@ResilienceContract(maxLatency, maxAttempts, maxConcurrency, sideEffects)` dice lo que un método espera de sus políticas. Se comprueba contra ellas al compilar, con los valores escritos y los valores por defecto, y otra vez al crear una instancia, con su configuración resuelta, como los presupuestos de tiempo ([R4C-REG-010](errors.md#r4c-reg-010)). `@TimeBudget` queda como su forma corta para `maxLatency`. `maxAttempts` cuenta los intentos que pueden empezar: los del retry o el hedge del método, menos cuando su deadline los corta (R2-POLICY-1); `maxConcurrency` solo lo cumple un bulkhead o un adaptive limit que no sea mayor. Romper una cláusula hace fallar el build: el equipo lo pidió | Tests: tres intentos rompen `maxAttempts = 2` aunque el tiempo alcance; un `config` con nombre que sube los intentos falla al crear la instancia |
| R2-CONTRACT-2 | **Efectos secundarios.** `sideEffects` es `NONE`, `IDEMPOTENT`, `NON_IDEMPOTENT` o, por defecto, `UNKNOWN`, como `idempotency_level` de protobuf. Un retry o un hedge sobre un método `NON_IDEMPOTENT` hace fallar el build; un retry sobre un método cuyo contrato lo deja en `UNKNOWN` recibe una nota (R2-COMPILER-2). Un hedge ya declara idempotente a su método | Un hedge sobre un método `NON_IDEMPOTENT` falla; un retry sobre uno `UNKNOWN` pasa con una nota |

## 2.0: el plan como producto :id=line-2

El plan deja de ser un JSON opt-in y pasa a ser el contrato entre el código, el build y la telemetría. Hay dos planes:
el que escribe el compilador, con lo que dicen las anotaciones, y el que tiene una instancia una vez resuelta su
configuración, que solo existe en ejecución.

| ID | Tarea | Sale | Hecho cuando |
|---|---|---|---|
| R2-PLAN-1 | **El plan compilado**, escrito para cada tipo protegido: el orden efectivo, los valores escritos, el peor caso, el contrato y el margen de cada cláusula, la clave de cada política (su tipo y su clave en el registro) y si la configuración todavía puede cambiar cada política (un `config` con nombre, claves de configuración). Sin valores por defecto: un default que cambia reescribiría todos los planes al actualizar ([diseño](design.md#manifest)) | 1.x opt-in, 2.0 por defecto | El formato del plan está documentado y lo comprueba un test de contrato |
| R2-PLAN-2 | **Una comprobación del plan** para cualquier build: una aserción de `testkit` compara los planes de un proyecto con una base guardada en el repositorio y nombra cada cambio ("`search`: peor caso 3.6s → 7.2s"). Cómo encuentra los planes se decide en su pull request, porque listar recursos en un class path no es portable | 1.x opt-in, sobre el manifiesto actual | Un cambio de política no puede llegar a una versión sin aparecer en su pull request |
| R2-PLAN-3 | **El plan resuelto**: los valores que tiene una instancia una vez creada, sacados de su snapshot, legibles desde el registro y los endpoints, junto al plan compilado | 1.x opt-in | Un test muestra en ambos planes un valor configurado que difiere de la anotación |
| R2-METRICS-4 | La etiqueta `name` de cada métrica es una clave del registro que está en el plan, unida por tipo y clave | 1.x | Un test une las métricas de un ejemplo en ejecución con su plan |

Lo que 2.0 rompe, el único cambio incompatible con 1.x:

- El manifiesto pasa a ser el plan compilado: se escribe por defecto, todavía en JSON, con un `format` nuevo.
  `-Ar4c.manifest=false` sigue apagándolo, y la guía de migración lista lo que cambia entre los formatos 1 y 2.

Lo que 2.0 mantiene, por decisión:

- El código generado por un procesador 1.x corre en un runtime 2.x. Esto mantiene, durante toda la línea 2.x, los
  miembros de `dev.resilience4cata.generated` y los builders de configuración que llama el código generado. Las clases
  generadas antes de 1.4.0 no informan conteos de llamadas ni de intentos, y una librería sin plan queda fuera del
  análisis de 3.0.
- Los nombres y etiquetas de las métricas. Las métricas nuevas, como la de intentos, se añaden en 1.x; 2.0 no retira
  ninguna, así que los dashboards y las alertas siguen funcionando.
- Todo lo demás que lista la [compatibilidad](reference/compatibility.md): las anotaciones, las claves de
  configuración, la API Java, los códigos de error, el JSON de los endpoints, las propiedades de las integraciones y
  Java 21 como mínimo.

### Cuándo empieza 2.0 :id=gate-2

2.0 hace del plan compilado el valor por defecto una vez que su opt-in se ha usado. El dueño revisa estas señales unos
seis meses después de 1.4.0 (a mediados de 2027); mientras no se cumpla la mayoría, el plan sigue siendo opt-in en 1.x:

- Tres o más organizaciones de fuera del proyecto usan resilience4cata en un piloto o en producción.
- Diez o más issues o discusiones abiertas por personas distintas del dueño, algunas sobre planes o análisis.
- Una segunda persona con permisos de merge o de release.
- Proyectos que usan la comprobación del plan (R2-PLAN-2), contados por issues o búsqueda de código.
- Al menos un bug o incidente informado que el plan o su análisis habrían detectado.

## 3.0: razonar sobre el sistema :id=line-3

El compilador explica consecuencias, no solo errores. Las comprobaciones se listan en el orden de su evidencia; cada
una sale primero como nota opt-in en 1.x o 2.x. Cuando un método tiene contrato, una comprobación se mide contra su
cláusula y un incumplimiento hace fallar el build; sin contrato, la comprobación es una nota.

| ID | Tarea | Evidencia | Hecho cuando |
|---|---|---|---|
| R3-ANALYSIS-2 | **Carga.** El plan dice cuántas llamadas puede recibir el servicio detrás de un método por cada llamada lógica: los intentos de su retry o de su hedge (nunca ambos en un método), y menos cuando un límite externo los corta | Los reintentos en varias capas se multiplican: el libro de SRE y AWS muestran 64× y 243×, y las tormentas de reintentos aparecen en más de la mitad de los incidentes metaestables estudiados | Casos conocidos dan números conocidos en los tests del plan |
| R3-ANALYSIS-5 | **Presupuestos.** Un retry o un hedge sin presupuesto de carga se informa, antes que la falta de jitter: el backoff reparte los reintentos pero no limita su carga | La mayoría de los bugs de reintentos encontrados en sistemas open source son topes y esperas ausentes (WASABI); el backoff no limita la carga en sobrecarga (Brooker); gRPC limita los reintentos con un token bucket | Un retry sin presupuesto recibe una nota; uno con presupuesto, no |
| R3-ANALYSIS-1 | **Tiempo.** Cada llamada remota tiene un timeout; un timeout por intento cabe dentro del límite de toda la operación; la ventana de un breaker es al menos el doble del timeout por intento, como comprueba el handler de resiliencia HTTP de .NET; cuando un límite externo corta lo que podrían tardar las políticas internas, el build lo dice, con la suma y el corte | El 81 % de los bugs de timeout estudiados en sistemas cloud son timeouts ausentes o mal usados (TFix) | El ejemplo de abajo informa 700 ms posibles y un corte en 500 ms |
| R3-ANALYSIS-3 | **Semántica.** El plan dice qué observa cada política según su lugar: un breaker que registra cada intento o toda la operación, un fallback que oculta un rechazo | Documentación de librerías, ningún estudio de incidentes: un lint, no una función estrella | Los valores cambian con `@PolicyOrder` |
| R3-ANALYSIS-4 | **Entre métodos, en ejecución.** Con los deadlines de 1.5.0, una llamada protegida hecha dentro de otra se ve cuando ocurre: su profundidad y las llamadas que multiplica se informan como métrica. El plan también se puede exportar como grafo de llamadas para herramientas que ven la red y el mesh, que el plan no ve | Los reintentos en capas entre servicios son el caso más caro de arriba; el procesador no puede ver qué método llama a cuál | Un ejemplo con dos tipos protegidos informa un retry anidado en ejecución |
| R3-DERIVE-1 | **Valores derivados.** Con un contrato, un valor no escrito que se sigue de él por aritmética se deriva y se imprime en el plan como si estuviera escrito: con `maxLatency = "300ms"`, dos intentos con una espera de 50 ms dan a un `@Timeout` sin valor (300 − 50) / 2 = 125 ms cada uno. Un valor que necesita datos, como el retraso de un hedge a partir de la latencia o los intentos a partir de un objetivo de disponibilidad, no se deriva | Los buenos timeouts salen de percentiles medidos, como el p99.9 del servicio (Brooker), que un compilador no ve; la aritmética sí la puede hacer | El plan muestra un valor derivado, y un cambio del contrato lo cambia |
| R3-ADAPT-1 | **Adaptación dentro del contrato.** En ejecución, una política se mueve solo dentro de lo que el plan permite: salta un intento que no puede terminar antes del deadline, deja de reintentar cuando se agota su presupuesto, y un adaptive limit se mueve entre su `minLimit` y el techo del contrato con los algoritmos que ya tiene (Gradient2, con su promedio exponencial, y AIMD). Cada decisión es un evento y una métrica | gRPC detiene los intentos en el deadline y limita los reintentos con tokens, como Finagle y los SDK de AWS; los modos adaptativos que reorganizan el trabajo están marcados como experimentales (el modo adaptativo de los SDK de AWS, la concurrencia adaptativa de Envoy), y los breakers pueden oscilar (Brooker) | El peor caso del plan acota cada ejecución de R3-SIM-1 |
| R3-ADAPT-2 | **Modo sombra.** Un adaptive limit calcula su límite y lo informa sin aplicarlo: «habría bajado el límite a 60» es un evento y una métrica, mientras las llamadas siguen con la política activa | La concurrencia adaptativa está marcada como experimental donde se ofrece (Envoy); un equipo ve qué haría un controlador antes de que rechace una llamada | Un test muestra el límite sombra bajando bajo carga sin que se rechace ninguna llamada |
| R3-ADAPT-3 | **Replay.** `testkit` ejecuta un algoritmo de límite sobre una serie grabada de observaciones por ventana (latencia media, llamadas en curso, caídas), con un `ManualClock`, y lista cada decisión y si se quedó dentro del contrato. Grabar cuesta un evento por ventana, opt-in. Qué haría un cambio con la latencia sigue necesitando una prueba controlada | La reacción de un controlador depende de la secuencia que ve; una secuencia grabada la hace reproducible | Un replay reproduce las decisiones de una ejecución grabada, una por una |
| R3-ADAPT-4 | **Algoritmos propios de un equipo.** Una interfaz pública para algoritmos de límite (`ResilienceAlgorithm`; el nombre se decide en su pull request), `@Experimental`, llamada una vez por ventana y nunca en una llamada. La librería sigue acotando su resultado entre `minLimit` y el techo del contrato, así que un equipo puede probar un PID u otro controlador sin que la librería lo prometa | concurrency-limits de Netflix expone sus algoritmos mediante una interfaz `Limit` | Un algoritmo escrito en un test corre en modo sombra y en un replay, y un resultado por encima del techo se acota |
| R3-SIM-1 | **El peor caso, reproducido.** `testkit` ejecuta el código generado de un tipo contra una implementación que falla, escrita por el test, con un `ManualClock`, y lista la línea de tiempo: cada intento, espera y corte. Enumera el peor caso; no simula carga ni caídas, que dependen de un tráfico que el plan no tiene | Los fallos metaestables dependen de la carga, del número de clientes y de ciclos entre servicios | La línea de tiempo coincide con el peor caso del plan, por test |
| R3-TRACE-1 | **Trazabilidad.** Para una operación de `examples`: la política declarada, lo que comprobó el compilador, el plan, el código generado, el test y las métricas, unidos por su clave en el registro | — | Un test cruza los seis pasos |
| R3-TRACE-2 | **Conformidad.** Una aserción de `testkit` de que los intentos y la latencia observados quedan dentro de lo que el plan permite; en producción, la misma comparación encuentra amplificación que ningún presupuesto limita | — | Un límite superado hace fallar el test con los números del plan |

Lo que 3.0 rompe: nada planeado todavía. Su trabajo sale en versiones menores 2.x, y 3.0 solo se hace si alguna de ellas
necesita una ruptura.

## Una operación a través de las tres líneas :id=example

`quotePrice()` hace tres intentos, da 200 ms a cada uno, espera 50 ms entre ellos, y toda la operación debe terminar en
500 ms.

- **Hoy (1.4.0).** Los dos timeouts no se pueden declarar juntos. Con `@TimeBudget("500ms")` en su lugar, el build
  falla con [R4C-BUD-001](errors.md#r4c-bud-001) y muestra la suma: 3 × 200 ms + 50 ms + 50 ms = 700 ms. Con
  `@PolicyOrder({TIMEOUT, RETRY})` el peor caso es el timeout externo, y los 700 ms no se muestran.
- **Versiones 1.x posteriores, opt-in.** El deadline permite declarar la política tal como se quiere. Una nota explica
  que los intentos podrían tardar 700 ms, que el deadline los corta en 500 ms y que el tercer intento nunca empieza
  (200 + 50 + 200 + 50 = 500 ms): el servicio de detrás recibe como mucho dos llamadas por cotización. Si el retry no
  tiene presupuesto, otra nota lo dice. Con `@ResilienceContract(maxLatency = "500ms", maxAttempts = 2)` el build pasa,
  y un pull request posterior que baja el tiempo por intento a 100 ms lo hace fallar: 100 + 50 + 100 + 50 + 100 =
  400 ms, así que el tercer intento cabe y el servicio podría recibir tres llamadas, aunque el tiempo todavía alcance.
- **2.0.** El plan se escribe por defecto, con el contrato y el margen de cada cláusula, así que quien revisa ve en el
  pull request cuánto acerca un cambio la operación a sus límites.
- **3.0.** Cuando un llamador con su propio retry de tres llama a `quotePrice()`, la comprobación en ejecución informa
  el anidamiento: hasta seis llamadas al servicio por una llamada del llamador, el triple de lo que el contrato del
  método permite por sí solo. Las métricas lo confirman en producción.

## Fuera de alcance :id=out-of-scope

- Dashboards y alertas.
- Cambiar la configuración en ejecución ([no planeado](roadmap.md#not-planned)).
- Proxies, agentes, tejido de bytecode o reflexión.
- Leer cuerpos de métodos o construir un grafo de llamadas al compilar.
- Simular carga o caídas: las herramientas de caos y de pruebas de carga lo hacen con tráfico real.
- Políticas sintetizadas a partir de objetivos, como uno de disponibilidad: cuando los fallos están correlacionados, los
  reintentos añaden carga y no disponibilidad, y los buenos valores necesitan la latencia, la tasa de error y la
  capacidad del servicio de detrás. Los números propios de un equipo van en [bundles](guides/bundles.md).
- Una adaptación que añade trabajo o se ajusta sola hacia un objetivo, como la probabilidad estimada de que un intento
  salga bien.
- Elegir un conjunto de políticas en ejecución: las capas están compiladas, y la configuración solo cambia sus valores.
- Controladores incorporados sin evidencia publicada para límites de concurrencia, como PID o el control predictivo
  por modelo: MPC necesita un modelo del sistema que la librería no tiene. Un equipo puede conectar el suyo
  (R3-ADAPT-4).
- Un solver de restricciones: las cláusulas del contrato se comprueban con aritmética.
- Monte Carlo sobre distribuciones de latencia y de fallos: sus resultados son las distribuciones que alguien supuso.
  R3-SIM-1 enumera el peor caso en su lugar.

## Fuentes :id=sources

- Google, *Site Reliability Engineering*, "Addressing Cascading Failures":
  https://sre.google/sre-book/addressing-cascading-failures/
- M. Brooker, "Timeouts, retries and backoff with jitter", Amazon Builders' Library:
  https://builder.aws.com/content/3EumjoZascWd1oZiEgL8ORlv3qE/timeouts-retries-and-backoff-with-jitter
- M. Brooker, "Fixing retries with token buckets and circuit breakers" y "What is backoff for?":
  https://brooker.co.za/blog/2022/02/28/retries.html y https://brooker.co.za/blog/2022/08/11/backoff.html
- L. Huang et al., "Metastable Failures in the Wild", OSDI 2022:
  https://www.usenix.org/conference/osdi22/presentation/huang-lexiang
- B. Stoica et al., bugs de reintentos y la herramienta WASABI, SOSP 2024: https://github.com/bastoica/wasabi
- T. Dai et al., TFix+ y el estudio de bugs de timeout en sistemas cloud: https://arxiv.org/abs/2110.04101
- gRPC A6, reintentos del cliente y su limitación: https://github.com/grpc/proposal/blob/master/A6-client-retries.md
- La telemetría de Polly y las comprobaciones del handler de resiliencia HTTP de .NET:
  https://www.pollydocs.org/advanced/telemetry.html y https://learn.microsoft.com/en-us/dotnet/core/resilience/http-resilience
- Las comprobaciones del handler de resiliencia HTTP de .NET, en su código:
  https://source.dot.net/Microsoft.Extensions.Http.Resilience/Resilience/Internal/Validators/HttpStandardResilienceOptionsCustomValidator.cs.html
- protobuf, `MethodOptions.idempotency_level`:
  https://protobuf.dev/reference/java/api-docs/com/google/protobuf/DescriptorProtos.MethodOptions.IdempotencyLevel.html
- Los modos de reintento de los SDK de AWS, y el adaptativo marcado como experimental:
  https://docs.aws.amazon.com/sdkref/latest/guide/feature-retry-behavior.html y
  https://docs.aws.amazon.com/general/latest/gr/api-retries.html
- El filtro de concurrencia adaptativa de Envoy:
  https://www.envoyproxy.io/docs/envoy/latest/configuration/http/http_filters/adaptive_concurrency_filter
- concurrency-limits de Netflix, Gradient2, AIMD y la interfaz `Limit`: https://github.com/Netflix/concurrency-limits
- Finagle, presupuestos de reintentos y timeouts: https://twitter.github.io/finagle/guide/Clients.html
- Convenciones semánticas HTTP de OpenTelemetry (`http.request.resend_count`):
  https://opentelemetry.io/docs/specs/semconv/http/http-spans/
