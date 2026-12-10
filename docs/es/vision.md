# Hacia 2.0 y 3.0: un compilador de políticas de resiliencia :id=vision

resilience4cata nació como una librería de resiliencia sin proxies: un procesador de anotaciones escribe el código que
un framework construiría en ejecución. Como el procesador ve todas las políticas de un método antes de que el código
corra, puede hacer más que una librería: comprobar las políticas, explicar a qué suman y vincular cada una con lo que se
observa en producción. Esta página planea esa dirección en las dos próximas versiones mayores.

La [hoja de ruta](roadmap.md) cubre lo que tiene Resilience4j y el trabajo de la línea 1.x; esta página cubre lo que
viene después. Cada decisión es una propuesta hasta que empieza su pull request: el dueño la confirma o la cambia ahí.
Una tarea construida se marca como hecha aquí, con el número de su pull request.

## La idea :id=idea

Un método protegido pasa por seis pasos: **declarar → validar → planificar → generar → demostrar → observar**. La
mayoría existen hoy, pero el plan se queda dentro del procesador y la telemetría no sabe de él.

| Paso | Hoy (1.4.0) | Estado |
|---|---|---|
| Declarar | Anotaciones de políticas, [bundles](guides/bundles.md), `@PolicyOrder` | Publicado |
| Validar | Errores `R4C-*` al compilar ([códigos de error](errors.md)) | Publicado |
| Planificar | El orden de las capas, el peor caso de un [presupuesto de tiempo](policies/README.md#time-budget), el [manifiesto](guides/configuration.md#manifest) | Opt-in, solo los atributos escritos |
| Generar | Código lineal por método, `<Type>$Resilient` | Publicado |
| Demostrar | Tests de extremo a extremo con un `ManualClock` | Solo dentro de este repositorio |
| Observar | Métricas de [Micrometer](guides/micrometer.md) y [OpenTelemetry](guides/opentelemetry.md) | Sin vínculo con el plan |

Ser más que una librería significa hacer del **plan compilado el producto**: algo que un equipo lee, compara entre
versiones, razona y contrasta con lo que se ejecuta. El runtime de `core` se queda, como el motor que ejecuta el plan.

## Las reglas :id=rules

- **Versiones mayores reales.** 2.0 y 3.0 son mayores en el sentido de la [compatibilidad](reference/compatibility.md):
  cada una puede romper lo que la línea anterior mantenía. Una ruptura se lista en la sección de su versión, más abajo,
  antes de empezar su trabajo, y llega con una guía de migración.
- **Primero opt-in, por defecto en la mayor.** Lo que una mayor activa por defecto sale antes como opt-in en una
  versión menor de la línea anterior (marcado `@Experimental` mientras se asienta), para que se use antes de ser el
  valor por defecto.
- **El camino caliente sigue igual.** Sin asignaciones en el éxito, sin locks, sin leer el reloj si la función no lo
  necesita, y números de JMH antes y después de cualquier cambio a una política. El análisis ocurre al compilar y al
  crear una instancia, nunca en una llamada.
- **Medido, no prometido.** No se afirma un coste ni una velocidad antes de medirlos ([benchmarks](benchmarks.md)).
- **La librería termina en la telemetría.** Emite métricas; los dashboards y las alertas son de Grafana y similares.
- **Lo que ve un procesador de anotaciones.** Un procesador que corre en javac y en ecj, como se prueba este, ve
  firmas, no cuerpos de métodos. El análisis entre métodos sale entonces de combinar planes y de los deadlines en
  ejecución, nunca de leer el grafo de llamadas.

## 1.x: el motor de ejecución :id=line-1

Hecho: las ocho políticas, sync, async y Reactor ([políticas](policies/README.md)); su semántica fijada por tests (qué
es un intento, qué se reintenta, un timeout por intento o alrededor del retry, qué se cancela, qué registra un
breaker); bundles y `@PolicyOrder` (1.3.0); presupuestos de tiempo y el manifiesto (1.4.0).

Lo que queda para 1.x, compatible con ella:

| ID | Tarea | Hecho cuando |
|---|---|---|
| R1-TEST-1 | La documentación dice lo que prueban los tests: cancelar una llamada async llega al delegado (`design.md`), el número de capa del timeout y el timeout alrededor de todo el retry (`policies/timeout.md`) | Las páginas coinciden con los tests, en todos los idiomas |
| R1-TEST-2 | Un test ejecuta la misma operación fallida con el breaker dentro y fuera del retry | Registra tres fallos dentro, uno fuera |
| R2-METRICS-1 | El test de aceptación en los dos módulos de métricas: una operación falla dos veces y tiene éxito al tercer intento | Una llamada lógica, tres intentos y un éxito se leen en las métricas |
| R2-METRICS-2 | Los intentos son una métrica propia, aparte de las llamadas lógicas, añadida junto a las métricas existentes | El test de aceptación lee tres intentos sin fórmula; ninguna métrica cambia |
| R2-METRICS-3 | El contrato de métricas lista cada transición y cada razón por la que un retry o un hedge se rinde | `contract/metrics.txt` las tiene |
| R2-POLICY-1 | Un timeout por intento y un límite a toda la operación en un mismo método, mediante los [deadlines](roadmap.md#deadlines) planificados para 1.5.0 | Tests con un `ManualClock`, y el peor caso del presupuesto de tiempo lo conoce |
| R2-POLICY-2 | `Pipeline` acepta un orden, como `@PolicyOrder` | `Pipeline` y el código generado se comportan igual en cualquier orden |
| R2-COMPILER-1 | Cada error de compilación dice cómo corregirlo, o enlaza a su sección de la referencia de errores | Un test comprueba cada código |

## 2.0: el plan como producto :id=line-2

El plan deja de ser un JSON opt-in y pasa a ser el contrato entre el código, el build y la telemetría.

| ID | Tarea | Hecho cuando |
|---|---|---|
| R2-PLAN-1 | El plan se escribe para cada tipo protegido, con el orden efectivo, cada valor (escrito, por defecto, o resuelto al crear la instancia, cada uno marcado como tal) y el id de instancia de cada política | El formato del plan está documentado y lo comprueba un test de contrato |
| R2-PLAN-2 | Una comprobación del plan para cualquier build: una aserción de `testkit` compara los planes del class path con una base guardada en el repositorio y nombra cada cambio ("`search`: peor caso 3.6s → 7.2s"; "el breaker ahora registra una vez por operación") | Un cambio de política no puede llegar a una versión sin aparecer en su pull request |
| R2-METRICS-4 | La etiqueta `name` de cada métrica es un id de instancia que está en el plan | Un test une las métricas de un ejemplo en ejecución con su plan |

Lo que 2.0 rompe, el único cambio incompatible con 1.x:

- El manifiesto pasa a ser el plan: se escribe por defecto, todavía en JSON, con un `format` nuevo.
  `-Ar4c.manifest=false` sigue apagándolo, y la guía de migración lista lo que cambia entre los formatos 1 y 2.

Lo que 2.0 mantiene, por decisión:

- El código generado por un procesador 1.x corre en un runtime 2.x, que lo distingue por su nivel de ABI. Esas clases
  corren sin plan y quedan fuera del análisis de 3.0 hasta que su librería se vuelva a compilar.
- Los nombres y etiquetas de las métricas. Las métricas nuevas, como la de intentos, se añaden en 1.x; 2.0 no retira
  ninguna, así que los dashboards y las alertas siguen funcionando.
- Todo lo demás que lista la [compatibilidad](reference/compatibility.md): las anotaciones, las claves de
  configuración, la API Java, los códigos de error, el JSON de los endpoints, las propiedades de las integraciones y
  Java 21 como mínimo.

## 3.0: razonar sobre el sistema :id=line-3

El compilador explica consecuencias, no solo errores.

| ID | Tarea | Hecho cuando |
|---|---|---|
| R3-ANALYSIS-1 | **Tiempo.** Cuando un límite externo corta lo que podrían tardar las políticas internas, el build lo dice, con la suma y el corte, en lugar de fallar o callarse | El ejemplo de abajo informa 700 ms posibles y un corte en 500 ms |
| R3-ANALYSIS-2 | **Carga.** El plan dice cuántas llamadas puede recibir el servicio detrás de un método por cada llamada lógica, con intentos y hedges | Casos conocidos dan números conocidos en los tests del plan |
| R3-ANALYSIS-3 | **Semántica.** El plan dice qué observa cada política según su lugar: un breaker que registra cada intento o toda la operación, un fallback que oculta un rechazo | Los valores cambian con `@PolicyOrder` |
| R3-ANALYSIS-4 | **Entre métodos.** Combinar los planes de una aplicación y sus librerías muestra llamadas protegidas anidadas, como un retry de tres que llama a un retry de tres: nueve llamadas | Un ejemplo con dos módulos lo informa |
| R3-SIM-1 | **Simulación.** A partir de un plan, `testkit` reproduce un escenario con un `ManualClock` ("el servicio está caído 30 s") e informa las llamadas hechas, cuándo abre el breaker y cuándo se recupera | La simulación y el código generado real coinciden, por test |
| R3-TRACE-1 | **Trazabilidad.** Para una operación de `examples`: la política declarada, lo que comprobó el compilador, el plan, el código generado, el test y las métricas, unidos por su id de instancia | Un test cruza los seis pasos |
| R3-TRACE-2 | **Conformidad.** Una aserción de `testkit` de que los intentos y la latencia observados quedan dentro de lo que el plan permite | Un límite superado hace fallar el test con los números del plan |

Lo que 3.0 puede romper, cada cosa a confirmar en su pull request:

- Los hallazgos del análisis pasan a ser errores por defecto donde 2.x los informaba como notas.
- Combinar planes necesita planes en el formato de 2.0 de cada librería que tenga métodos protegidos.

## Una operación a través de las tres líneas :id=example

`quotePrice()` hace tres intentos, da 200 ms a cada uno, espera 50 ms entre ellos, y toda la operación debe terminar en
500 ms.

- **1.x.** Los dos timeouts no se pueden declarar juntos. Con `@TimeBudget("500ms")` en su lugar, el build falla con
  [R4C-BUD-001](errors.md#r4c-bud-001) y muestra la suma: 3 × 200 ms + 50 ms + 50 ms = 700 ms. Con
  `@PolicyOrder({TIMEOUT, RETRY})` el peor caso es el timeout externo, y los 700 ms no se muestran.
- **2.0.** La política se puede declarar tal como se quiere. El plan muestra los 700 ms y el corte en 500 ms, y la
  comprobación del plan señala el pull request que sube los intentos a cinco.
- **3.0.** El build explica que el tercer intento nunca empieza (200 + 50 + 200 + 50 = 500 ms), que el servicio de
  detrás recibe como mucho tres llamadas por cotización, y que un llamador con su propio retry de tres lo llevaría a
  nueve. Una simulación lo muestra, y las métricas lo confirman en producción.

## Fuera de alcance :id=out-of-scope

- Dashboards y alertas.
- Cambiar la configuración en ejecución ([no planeado](roadmap.md#not-planned)).
- Proxies, agentes, tejido de bytecode o reflexión.
- Leer cuerpos de métodos o construir un grafo de llamadas.
