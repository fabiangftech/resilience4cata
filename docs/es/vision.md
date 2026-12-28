# Hacia 2.0 y 3.0: un compilador de políticas de resiliencia :id=vision

resilience4cata nació como una librería de resiliencia sin proxies: un procesador de anotaciones escribe el código que
un framework construiría en ejecución. Como el procesador ve todas las políticas de un método antes de que el código
corra, puede hacer más que una librería: comprobar las políticas, explicar a qué suman y vincular cada una con lo que se
observa en producción. Esta página planea esa dirección para 2.0 y la línea 2.x; una 3.0 solo existe si ese trabajo
necesita una ruptura.

La [hoja de ruta](roadmap.md) cubre lo que tiene Resilience4j y el trabajo de la línea 1.x; esta página cubre lo que
viene después. Cada decisión es una propuesta hasta que empieza su pull request: el dueño la confirma o la cambia ahí.
Una tarea construida se marca como hecha aquí, con el número de su pull request. Las comprobaciones se ordenan por la
evidencia de que previenen incidentes reales ([fuentes](#sources)).

## La idea :id=idea

Un método protegido pasa por seis pasos: **declarar → validar → planificar → generar → demostrar → observar**. La
mayoría existen hoy, pero el plan se queda dentro del procesador y la telemetría no sabe de él.

| Paso | 1.4.0 (1 de enero de 2027) | Estado |
|---|---|---|
| Declarar | Anotaciones de políticas, [bundles](guides/bundles.md), `@PolicyOrder`; una expectativa, [`@TimeBudget`](policies/README.md#time-budget) | El tiempo es la única expectativa que se puede declarar |
| Validar | Errores `R4C-*` al compilar ([códigos de error](errors.md)) | Solo errores: todavía ningún aviso ni nota |
| Planificar | El orden de las capas, el peor caso de un [presupuesto de tiempo](policies/README.md#time-budget), el [manifiesto](guides/configuration.md#manifest) | Opt-in: los atributos escritos y el peor caso |
| Generar | Código lineal por método, `<Type>$Resilient` | Hecho |
| Demostrar | `testkit` y su `ManualClock` ([testing](guides/testing.md)) | Los escenarios sobre código generado solo existen en los tests de este repositorio |
| Observar | Métricas de [Micrometer](guides/micrometer.md) y [OpenTelemetry](guides/opentelemetry.md) | Sin vínculo con el plan |

Ser más que una librería significa hacer del **plan compilado el producto**: algo que un equipo lee, compara entre
versiones, razona y contrasta con lo que se ejecuta. No conocemos otra librería ni proxy que publique un plan así a
partir del código: los mesh y las librerías muestran su configuración efectiva solo en ejecución (el volcado de
configuración de Envoy, `istioctl proxy-config`, los endpoints de Resilience4j); el handler estándar de resiliencia HTTP
de .NET comprueba al arrancar que sus timeouts y la ventana de su breaker sean coherentes; y los service mesh limitan
los reintentos con presupuestos en ejecución sin analizarlos antes. El runtime de `core` se queda, como el motor que
ejecuta el plan.

Un equipo declara dos cosas: lo que aplica, las políticas, y lo que espera de ellas, un **contrato**: cuánto puede
esperar el llamador, cuántos intentos puede empezar el método, cuántas llamadas pueden correr a la vez en una instancia
y si es seguro repetirlo. `@TimeBudget` es la primera cláusula de ese contrato, y el compilador ya la comprueba contra
las políticas. El contrato es la herramienta del arquitecto: un límite que se revisa en un pull request, que el build
comprueba con los valores que conoce y otra vez cada instancia con los valores con los que corre.

## Una operación, un pull request :id=example

Lo que añade el contrato, en un método. El retry y el timeout, con su [`total`](policies/timeout.md#total) para toda
la operación (R2-POLICY-1), compilan desde 1.4.0; el contrato (R2-CONTRACT-1) está planificado, y su sintaxis se
decide en su pull request.

<!-- not-compiled: the contract is planned, not built -->
```java
@ResilienceContract(maxLatency = "500ms", maxAttempts = 2, sideEffects = IDEMPOTENT)
@Retry(maxAttempts = 2, delay = "50ms", backoff = FIXED)
@Timeout(value = "200ms", total = "500ms")   // 200 ms per attempt, 500 ms for the whole operation
Quote quotePrice(String sku);
```

**El contrato se cumple.** Cuánto puede durar una llamada y cuántos intentos pueden empezar son dos preguntas, que se
comprueban por separado.

- *Duración.* Dos intentos que usan cada uno todo su timeout tardan 200 + 50 + 200 = 450 ms, dentro de `maxLatency`.
- *Intentos.* El retry permite dos, así que como mucho pueden empezar dos: `maxAttempts = 2` se cumple.

**Un pull request sube los intentos a tres.** El deadline sigue acotando la duración, pero no los intentos.

- *Duración.* La secuencia que usa todos los timeouts tardaría 200 + 50 + 200 + 50 + 200 = 700 ms. El deadline la
  corta: el tercer intento empezaría en 500 ms, sin tiempo restante, así que no empieza, y el llamador espera como
  mucho 500 ms. `maxLatency` se sigue cumpliendo.
- *Intentos.* Si los dos primeros intentos fallan en 10 ms cada uno, el tercero empieza en 10 + 50 + 10 + 50 = 120 ms,
  con 380 ms del deadline por delante. El retry empieza un intento mientras queda tiempo tras su espera, así que el
  deadline permite tres intentos, y `maxAttempts = 2` falla. Una regla más estricta, que no empieza ningún intento que
  no pueda terminar a tiempo, se propone para más adelante (R3-ADAPT-1); no cambiaría este caso, ya que 380 ms es más
  que el timeout de 200 ms.

**El diagnóstico** nombra el escenario, no solo la suma (su redacción se decide en el pull request de R2-CONTRACT-1):

```text
quotePrice: @ResilienceContract(maxAttempts = 2), but 3 attempts can start:
    attempt 1 fails after 10ms, wait 50ms
    attempt 2 fails after 10ms, wait 50ms
    attempt 3 starts at 120ms, with 380ms of the 500ms deadline left
  An early failure leaves room for a third attempt: the deadline cuts only the slow sequence (700ms).
```

Para contar intentos, la comprobación supone que cada intento anterior falla tan pronto como puede hacerlo un fallo
reintentado, y que cada espera es la más corta tras el jitter. Un intento queda fuera de la cuenta solo cuando las
reglas le impiden empezar en todos los escenarios que permiten; un deadline que corta solo las secuencias lentas no
quita ninguno.

**Dónde se detecta el cambio** depende de dónde se hace:

- *En una anotación.* El build falla: al compilar, el contrato se comprueba con los valores que conoce el procesador,
  los escritos en las anotaciones y los valores por defecto incorporados.
- *En la configuración de un despliegue.* El build no lo ve. La comprobación del plan (R2-PLAN-2) lo muestra en el pull
  request solo si el CI del proyecto ejecuta esa comprobación con la configuración de ese despliegue.
- *Siempre, al crear una instancia.* El contrato se comprueba otra vez con la configuración efectiva; un override que
  lo rompe hace fallar `Resilient.of` o `Resilient.create` antes de cualquier llamada, como hoy un presupuesto de tiempo
  ([R4C-REG-010](errors.md#r4c-reg-010)).

**En producción**, Micrometer y OpenTelemetry informan lo que ocurre; los dashboards y las alertas sobre ellos, en
Grafana o similares, son del equipo. Los intentos con su número (R2-METRICS-2) muestran si alguna vez terminó un tercer
intento, y la duración de las llamadas lógicas da su espera media. Informan sumas de lo observado, no lo que el plan
permite: no pueden decir cuánto esperó la llamada más lenta, ni si una llamada rompió una cláusula
([qué puede mostrar la telemetría](#telemetry-semantics)).

**Reintentos anidados.** Un llamador con su propio retry de tres intentos llama a `quotePrice()` una vez por intento.
Si cada uno de sus intentos llega a `quotePrice()` una vez, `quotePrice()` mantiene sus dos intentos, ninguna librería
cliente, proxy o servicio remoto reintenta por su cuenta y ningún deadline externo los corta, una llamada del llamador
puede enviar hasta 3 × 2 = 6 llamadas al servicio: una cota bajo esas condiciones, no una medición. Las métricas son
agregados: los intentos de `quotePrice()` divididos entre las llamadas lógicas del llamador dan una media, y no pueden
decir si una llamada original llegó a seis. Comprobar la amplificación por llamada original necesita unir cada intento
a la llamada que lo causó: el contexto en proceso de los deadlines lleva la llamada externa a la anidada
(R3-ANALYSIS-4), y una traza pone cada intento bajo el span de su llamada lógica, así que los intentos se pueden contar
por raíz.

**A través de las líneas.** Hoy (1.4.0) no hay cláusula de intentos. Sin `total`, `@TimeBudget("500ms")` hace fallar
el cambio solo por su tiempo, ya que los tres intentos pueden tardar 3 × 200 ms + 50 ms + 50 ms = 700 ms
([R4C-BUD-001](errors.md#r4c-bud-001)). Con `total = "500ms"` el peor caso queda acotado en 500 ms, el tiempo cabe, y
nada ve el tercer intento: solo `maxAttempts` lo verá. En 2.0 el plan se escribe por defecto con el margen de cada cláusula, así que quien revisa ve
cuánto acerca un cambio la operación a sus límites; el caso anidado lo informa en ejecución R3-ANALYSIS-4.

## Qué cuenta un contrato :id=contract-semantics

Dos implementaciones del contrato deben dar la misma respuesta sobre el mismo método. Por eso cada cláusula nombra la
unidad que cuenta y lo que queda fuera de ella, y una cláusula que la comprobación no puede demostrar falla: nunca pasa
por defecto. R2-CONTRACT-1 implementa esta semántica; la redacción de sus diagnósticos y sus códigos de error se deciden
en su pull request.

### Las unidades :id=contract-units

| Unidad | Qué es | Acotada por |
|---|---|---|
| Llamada lógica | Una llamada del método protegido por su llamador, hasta que vuelve o falla, fallback incluido | — |
| Intento | Una pasada por las capas dentro del retry o del hedge. Cuenta como empezado aunque una capa dentro de él lo rechace. Un método sin ninguno de los dos hace un intento por llamada lógica | `maxAttempts` |
| Invocación del delegado | Un intento que llega al método: ninguna capa lo rechazó | — (como mucho `maxAttempts`) |
| Intento en vuelo | Una invocación del delegado que un bulkhead o un adaptive limit todavía cuenta: desde que toma su lugar hasta que el método vuelve, su etapa se completa o su flujo termina, o hasta que se cancela | `maxConcurrency` |
| Espera del llamador | El tiempo desde la llamada hasta que la llamada lógica vuelve o falla, sin el tiempo propio del fallback | `maxLatency` |

Cada cláusula acota una unidad, y nada más:

- **`maxLatency`** acota la espera del llamador, como un presupuesto de tiempo. Fuera de ella: el tiempo propio del
  fallback; un temporizador que salta unos ticks tarde; el código síncrono que ignora la interrupción del timeout; el
  tiempo que tarda un método asíncrono en devolver su etapa, que ningún timeout cubre
  ([timeout](policies/timeout.md#async-el-future-falla)); y el trabajo que sigue corriendo después de que un timeout lo
  cancelara. No acota la latencia de extremo a extremo de una petición, que incluye el trabajo del servicio de detrás.
- **`maxAttempts`** acota los intentos que puede empezar una llamada lógica, con la [regla de conteo](#example). Un
  intento rechazado cuenta, ya que empezó, así que las invocaciones del delegado de una llamada nunca son más que
  `maxAttempts`, aunque pueden ser menos.
- **`maxConcurrency`** acota los intentos en vuelo en una instancia. Solo lo cumple un bulkhead o un adaptive limit
  activo que cuente intentos: uno dentro del hedge, o uno en cualquier lugar de un método sin hedge, ya que los intentos
  de un retry nunca se solapan. Un limitador fuera de un hedge cuenta llamadas lógicas, cada una de las cuales puede
  tener en vuelo todos los intentos del hedge, así que acota su límite por el `maxAttempts` del hedge. Fuera de la
  cláusula: el trabajo al que un timeout renunció (un bulkhead dentro del timeout libera su lugar cuando el timeout
  cancela el intento), otras instancias y réplicas, y la concurrencia del servicio de detrás. Un limitador compartido
  por `name` acota sus métodos juntos, así que cumple la cláusula de cada método cuando su límite no es mayor.
- **`sideEffects`** lo declara el equipo, nunca se infiere: el procesador no lee cuerpos de métodos. El plan lo imprime
  tal como se declaró, aparte de los valores que calculó la comprobación.

### Un hedge y un bulkhead :id=contract-hedge

El mismo número da dos límites distintos, según el orden:

<!-- not-compiled: the contract is planned, not built -->
```java
@ResilienceContract(maxConcurrency = 5)
@Hedge(maxAttempts = 3, delay = "50ms")
@Bulkhead(maxConcurrent = 5)
CompletableFuture<Quote> quote(String sku);
```

- *En el orden por defecto* el bulkhead está dentro del hedge y cuenta intentos: como mucho hay 5 en vuelo, y la
  cláusula se cumple.
- *Con `@PolicyOrder({BULKHEAD, HEDGE})`* el bulkhead cuenta llamadas lógicas. Cinco llamadas, cada una con hasta tres
  intentos solapados (cuando el presupuesto del hedge los permite), ponen hasta 15 intentos en vuelo. La cláusula falla,
  y el diagnóstico nombra el orden: `quote: maxConcurrency = 5, but 15 attempts can be in flight: the bulkhead (5) is
  outside the hedge (3 attempts)`.

Un equipo que quiere limitar llamadores en lugar de intentos no escribe `maxConcurrency`; el plan muestra los dos
números de todos modos.

### Políticas desactivadas, configuración y orden :id=contract-inputs

- **Una política desactivada no limita nada.** Un bulkhead o un adaptive limit con `enabled = false` admite todas las
  llamadas, y un timeout desactivado no acota ningún tiempo, así que ninguno cumple una cláusula. Escrito en una
  anotación, el build falla. Un retry o un hedge desactivado hace un intento, que `maxAttempts` cuenta como tal.
- **Configuración.** Al compilar, la comprobación usa los valores escritos y los valores por defecto incorporados. Una
  política que la configuración todavía puede cambiar (un `config` con nombre, claves de configuración, `enabled` sin
  escribir) se marca en el plan como comprobada otra vez al crear la instancia, y su resultado al compilar no cuenta
  como demostrado para un despliegue. Al crear la instancia, la configuración efectiva decide con las mismas reglas:
  `defaults.bulkhead.enabled=false` hace fallar `Resilient.of` o `Resilient.create` cuando ese bulkhead era lo que
  cumplía `maxConcurrency`. Un valor [bloqueado](guides/configuration.md) en la anotación es definitivo.
- **Nombres compartidos.** Una política compartida por `name` se comprueba con la configuración que tiene una vez
  creada, que es una para todos sus métodos ([R4C-REG-008](errors.md#r4c-reg-008)).
- **Orden.** La comprobación lee el orden efectivo, `@PolicyOrder` incluido: el que ejecuta el código generado.
- **Contradicciones.** `@TimeBudget` y `maxLatency` en un mismo método son la misma cláusula escrita dos veces, y el
  build falla, sean cuales sean sus valores. Un contrato en un tipo y otro en su método se combinan cláusula por
  cláusula, con la precedencia de los atributos de las políticas: interfaz, método de la interfaz, clase, método de la
  clase.

### Métodos soportados :id=contract-support

| Método | `maxLatency` | `maxAttempts` | `maxConcurrency` | `sideEffects` |
|---|---|---|---|---|
| Síncrono | Sí | Sí | Sí, mientras el método corre | Sí |
| `CompletionStage`, `CompletableFuture` | Sí, sin el tiempo que tarda en devolver la etapa | Sí | Sí, hasta que la etapa se completa o se cancela | Sí |
| `Mono` | Sí, a partir de los timeouts de sus intentos: `total` no está disponible ahí ([R4C-ASY-005](errors.md#r4c-asy-005)) | Sí | Sí, hasta que se completa o se cancela | Sí |
| `Flux` | No: el build falla | Sí: las suscripciones que hace el retry | Sí, hasta que el flujo termina o se cancela | Sí |
| `Pipeline` | Todavía no: R2-CONTRACT-3 | | | |

El `@Timeout` de un [`Flux`](guides/reactor.md#flux) acota el tiempo sin un elemento, así que un flujo que sigue
emitiendo puede correr sin fin, y ninguna política acota el flujo entero. `maxLatency` no se puede demostrar ahí y se
rechaza, como hoy un presupuesto de tiempo sobre un `Flux` ([R4C-BUD-003](errors.md#r4c-bud-003)), hasta que un
[deadline](guides/deadlines.md) pueda acotar un flujo entero.

### Cuando una cláusula no se puede demostrar :id=contract-unproved

Una cláusula se cumple solo cuando la comprobación la demuestra a partir del plan; un valor desconocido o sin cota no la
demuestra. Un limitador que falta, uno desactivado, una cláusula que la forma del método no soporta: cada uno falla con
un diagnóstico que dice por qué no se pudo demostrar la cláusula, no solo que falló. Un valor que solo se conoce al
crear la instancia se comprueba entonces, y el plan lo dice. Una cláusula que el equipo no escribe no se comprueba.

### Casos resueltos :id=contract-cases

Cada caso es un test de aceptación de R2-CONTRACT-1, y un ejemplo en cada idioma de esta documentación:

| Caso | Resultado |
|---|---|
| Hedge de tres intentos, bulkhead de 5 en el orden por defecto, `maxConcurrency = 5` | Se cumple: 5 intentos en vuelo |
| Lo mismo con `@PolicyOrder({BULKHEAD, HEDGE})` | Falla al compilar: 15 intentos en vuelo |
| Bulkhead de 5 con `enabled = false`, `maxConcurrency = 5` | Falla al compilar: no hay limitador |
| Bulkhead de 5 que `defaults.bulkhead.enabled=false` desactiva, `maxConcurrency = 5` | Falla al crear la instancia |
| Tres intentos bajo un deadline de 500 ms, `maxAttempts = 2` | Falla por un fallo temprano ([arriba](#example)) |
| `Flux` con `@Timeout("5s")`, `maxLatency = "10s"` | Falla al compilar: nada acota el flujo entero |
| Método `CompletableFuture` con `@Timeout("200ms")` y un fallback, `maxLatency = "300ms"` | Se cumple; el plan indica que no se cuentan el tiempo propio del fallback ni el tiempo que tarda en devolver la etapa |

## Qué demuestra una comprobación del plan :id=plan-semantics

Una comprobación del plan (R2-PLAN-2) vale algo solo cuando el mismo código da el mismo plan en cada build, y cuando
una entrada incompleta no puede pasar por una demostración. Estas son las reglas que implementan R2-PLAN-1 a
R2-PLAN-3; los nombres de los campos se deciden en sus pull requests.

### Tres tipos de valores :id=plan-values

| Tipo | Dónde | Qué es |
|---|---|---|
| Declarado | El plan compilado, `attributes` | Los atributos tal como se escribieron, ya combinados con los del tipo y los de los bundles. Los valores por defecto no aparecen, como hoy en el manifiesto ([diseño](design.md#manifest)) |
| Calculado | El plan compilado, `worstCase` y campos posteriores | Lo que el procesador deriva por aritmética de los valores declarados y los valores por defecto incorporados: el peor caso, los intentos, el margen de cada cláusula |
| Resuelto | El plan resuelto (R2-PLAN-3), en ejecución | Los valores que tiene una instancia una vez resuelta su configuración. Nunca en el plan compilado |

Un valor calculado se puede reproducir solo a partir del plan. Cada plan nombra su **conjunto de reglas** (*ruleset*):
un número que identifica la tabla de valores por defecto incorporados y la aritmética que produjo sus valores
calculados, publicado en esta documentación para cada conjunto de reglas. Solo cambia cuando cambia un valor por
defecto o la aritmética, nunca con cada versión, así que una actualización que no cambia ninguno de los dos no
reescribe ningún plan. Una que sí lo hace cambia la línea del conjunto de reglas y los valores calculados a los que
afecta, y la comprobación informa esos cambios como venidos del conjunto de reglas, aparte de los cambios en el código.
Cada política también lista los nombres de los atributos que tomó de los valores por defecto, sin sus valores, para que
quien lee vea qué números no eligió el código.

### La vista previa en 1.x y el formato 2 :id=plan-format

Hasta 2.0 el plan compilado es el manifiesto que escribe `-Ar4c.manifest=true`, con campos nuevos: `format` se queda en
`1`, como promete [compatibilidad](reference/compatibility.md#beyond-java), y un lector escrito para 1.4.0 ignora los
campos que no conoce. Los campos todavía marcados como vista previa pueden cambiar entre versiones menores; la página
del formato dice cuáles, y un campo entra en `contract/manifest.txt`, que prohíbe cambiarlo, cuando sale de la vista
previa. En 2.0 el plan se escribe por defecto y `format` pasa a `2`, solo para lo que no se puede añadir: el valor por
defecto y quitar o renombrar campos. La guía de migración lista cada uno, por ejemplo:

```text
// format 1 (1.x, with the preview fields)
{ "format": 1, "ruleset": 1, "type": "com.acme.QuoteClient", "methods": [ … ] }
// format 2 (2.0): written by default; renamed or removed fields are listed in the migration guide
{ "format": 2, "ruleset": 1, "type": "com.acme.QuoteClient", "methods": [ … ] }
```

Una comprobación del plan lee los dos formatos, así que una base guardada en el repositorio en 1.x se puede comparar
con un build de 2.0.

### Identidad, orden y descubrimiento :id=plan-identity

- **Identidad.** Un plan se identifica por su módulo y el nombre binario de su tipo; un método, por su nombre y los
  tipos borrados de sus parámetros, como hoy `method` (`charge(java.lang.String,long)`), así que las sobrecargas no se
  mezclan. El módulo lo da el build (la ruta del proyecto de Gradle o el `groupId:artifactId` de Maven), ya que el
  procesador no lo conoce.
- **Orden.** Los archivos se comparan por identidad, nunca por posición: un método movido dentro de su tipo no es un
  cambio. Dentro de un archivo, el orden se mantiene como en el formato 1, y la misma entrada escribe siempre los
  mismos bytes, en javac y en ECJ.
- **Descubrimiento.** La comprobación nunca lista un class path. Sus entradas son explícitas: el directorio de la base
  guardada en el repositorio y las salidas de clases de los módulos que nombra el build. En cada salida de clases, cada
  clase `$Resilient` generada debe tener su plan y cada plan su clase generada, así que un plan obsoleto se encuentra
  tanto si el build fue limpio como incremental, y tanto si lo copió el `Sync` de Gradle como el `copy-resources` de
  Maven, que conserva los archivos de los tipos eliminados.
- **Dependencias.** Los planes de una librería son entradas solo cuando el build nombra esa librería. Su plan dice
  qué conjunto de reglas lo produjo, así que se pueden comprobar juntas librerías compiladas por distintos procesadores
  1.x.

### Resultados :id=plan-outcomes

Una comprobación informa lo que comparó y lo que no pudo comparar. Solo pasa una comparación completa sin cambios:

| Entrada | Resultado |
|---|---|
| Los mismos planes, build limpio o incremental | Pasa |
| Un valor declarado que cambió | Falla, nombrando el cambio: "`search`: `Retry.maxAttempts` 3 → 5; peor caso 3.6s → 7.2s" |
| Un conjunto de reglas que cambió | Falla, nombrando el conjunto de reglas y cada valor calculado que cambió, aparte de los cambios en el código |
| Un tipo o un método eliminado | Falla, nombrándolo, hasta que la base lo quita |
| Una clase generada sin su plan, o un plan sin su clase | Falla: el plan falta o está obsoleto |
| Un mismo tipo en dos módulos | Falla: el plan está duplicado |
| Un `format` que la comprobación no conoce | Falla, nombrando el formato y la versión de la comprobación que hace falta |
| Un valor sin cota o desconocido (`worstCase` `null`) | Se compara como un valor; nunca cuenta como cumplimiento de una cláusula ([contratos](#contract-unproved)) |
| Una clase generada antes de 1.4.0, que no tiene plan | Sin cubrir: se lista, y hace fallar la comprobación salvo que el proyecto la liste como aceptada |
| Ningún plan | Falla: una entrada vacía no demuestra nada |

La cobertura se informa aparte de los cambios: cuántos tipos protegidos tenían plan, y cuáles no.

### Comprobar un despliegue :id=plan-deployment

Los planes resueltos de un despliegue se calculan en un test, sin arrancar la aplicación: la comprobación lee los
archivos de configuración del despliegue y un entorno que se le da explícitamente, nunca el de la propia máquina, y
crea cada instancia sobre una implementación de prueba (*stub*), como ya permite `Resilient.of`. Solo se leen claves de
resilience4cata, y ninguna guarda un secreto, así que la comprobación no necesita credenciales de producción; un
archivo que sí las guarda no debería dársele. Un plan resuelto guardado en el repositorio contiene los valores
resueltos y la clave de la que vino cada uno, nunca las demás claves del archivo, su ubicación en disco ni valores del
entorno que no sean claves de resilience4cata. Los endpoints de R2-PLAN-3 siguen la misma regla.

### Casos resueltos :id=plan-cases

Cada caso es un test de aceptación de R2-PLAN-1 o R2-PLAN-2, y un ejemplo en cada idioma de esta documentación:

| Caso | Resultado |
|---|---|
| Dos builds del mismo código, uno limpio y otro incremental | Los mismos bytes; la comprobación pasa |
| Una actualización que cambia un valor por defecto incorporado | Cambia el conjunto de reglas, y la comprobación nombra los valores calculados que cambió |
| Un tipo protegido eliminado, con el `copy-resources` de Maven | Se encuentra el plan obsoleto; la comprobación falla |
| Dos módulos, cada uno con sus propios tipos protegidos | Cada plan se identifica por su módulo; un cambio se informa una vez, en su módulo |
| `instances.search.retry.maxAttempts=5` en un despliegue frente a `maxAttempts = 3` en un contrato | El plan resuelto del despliegue rompe la cláusula; la comprobación falla en CI antes de que la instancia fallara al arrancar |

## Qué puede mostrar la telemetría :id=telemetry-semantics

Las métricas le dicen a un equipo cómo se comporta una política a lo largo del tiempo; no demuestran que cada llamada
cumplió su contrato. Esta sección dice qué une una métrica a un plan, qué cuenta cada counter existente y qué solo
pueden mostrar un test o una traza completa. No prescribe ninguna métrica, etiqueta ni API de trazas nueva: eso se
decide en los pull requests de R2-METRICS-4, R3-ANALYSIS-4 y R3-TRACE-2.

### Tres identidades :id=telemetry-identity

| Identidad | Qué nombra | Dónde se encuentra |
|---|---|---|
| Método | Un método protegido: el nombre binario de su tipo y su firma borrada, como lo identifica el [plan](#plan-identity) | El plan. También es el id de instancia de una política sin `name` ([observabilidad](guides/observability.md)) |
| Instancia de política | Una política en un registro: su tipo y su id de instancia, el `name` que se le dio o el id derivado de su método | El plan, la etiqueta `name` de las métricas, los eventos y los snapshots |
| Despliegue | El servicio, la réplica y el registro en que corre una instancia | No en las etiquetas de la librería: lo añade el exportador, como el resource de OpenTelemetry o los labels `job` e `instance` de Prometheus |

Una métrica se une a un plan a través de la instancia de política: su tipo y su etiqueta `name`. La unión es de uno a
muchos. Una política sin `name` pertenece a un método, así que sus métricas pertenecen a ese método. Un `name`
compartido por varios métodos es una sola instancia, y sus métricas son la suma de sus llamadas:

<!-- not-compiled: an illustration of a shared name -->
```java
@Retry(name = "catalog", maxAttempts = 3)
List<Item> search(String query);

@Retry(name = "catalog", maxAttempts = 3)
List<Item> suggest(String prefix);
```

`r4c.retry.attempts{name="catalog", attempt="3"}` cuenta los terceros intentos de los dos métodos. La unión lleva a
ambos, y ninguna métrica dice cuál hizo un intento dado: un equipo que quiere ver cada método por separado le da a
cada uno su propio `name`. No se añade para esto ninguna etiqueta con el método, ni ninguna con un id de llamada o de
traza, que crecería sin cota. El mismo `name` en dos servicios, o en dos registros, solo se distingue por los labels
del despliegue, que pone el exportador del equipo.

### Qué cuentan los counters :id=telemetry-units

En las unidades de un [contrato](#contract-units), las métricas de 1.4.0 cuentan:

| Unidad | Métrica | Qué queda fuera |
|---|---|---|
| Llamada lógica, terminada | `r4c.retry.calls`, `r4c.circuitbreaker.calls`, `r4c.timeout.calls`, con `recordCalls` | Las llamadas canceladas; un timeout desactivado no cuenta nada |
| Llamada lógica, rechazada por una capa | `r4c.calls.rejected`, con la capa como `kind` | — |
| Intento, terminado | `r4c.retry.attempts`, por `attempt` (`1`, `2`, `3`, `4+`) y `outcome`, con `recordAttempts` | Los intentos asíncronos cancelados; los intentos de un hedge hasta 1.5 |
| Intento rechazado dentro del retry | `r4c.retry.attempts{outcome="rejected"}`: lo rechazó una capa interna o un deadline vencido, así que no se llamó al método | — |
| Invocación del delegado | Los intentos con `outcome` `success` o `failure` | Los intentos cancelados |
| Intento en vuelo | `r4c.bulkhead.concurrent.calls` y `r4c.adaptivelimit.concurrent.calls`, gauges leídos en cada scrape | Lo que pasa entre dos scrapes: el pico no se ve |
| Espera del llamador | Los counters `.duration`, con `recordLatency`: una suma de segundos | Cualquier llamada concreta: una suma da una media, no un máximo ni un percentil |

Ausente no es cero. Una instancia cuya clave está desactivada no exporta ninguna serie, y una serie que no existe no
demuestra nada. El código generado más antiguo aporta menos: un retry síncrono generado antes de 1.4.0 cuenta sus
fallos pero no sus éxitos, ni ningún intento ([diseño](design.md#call-metrics-generated)); los retries asíncronos,
`Mono`, `Flux` y `Pipeline` lo cuentan todo con cualquier código generado. Una comprobación que lee métricas informa
esa instancia como sin cubrir, nunca como aprobada. Estas métricas se quedan como están: lo que falta se añade a su
lado.

### Conformidad por llamada :id=telemetry-conformance

Dos preguntas necesitan dos herramientas:

- **La monitorización** pregunta cómo se comporta una política a lo largo del tiempo: tasas, medias, con qué frecuencia
  termina un tercer intento. Las sumas y los conteos la responden, y cuestan poco. Nunca demuestran que cada llamada se
  quedó dentro de una cláusula: una suma de duraciones oculta su máximo, y un conteo de intentos oculta qué llamada los
  hizo.
- **La conformidad** pregunta si una llamada rompió su contrato. Solo la responde un registro completo de esa llamada:
  cada intento, su resultado y su tiempo, unidos a su llamada lógica y a la llamada original que está por encima. Un
  registro completo puede mostrar un incumplimiento. No puede certificar las llamadas que no registró: las trazas
  muestreadas y el contexto que falta dejan llamadas sin ver, y una comprobación informa cuántas vio, aparte de lo que
  encontró.

Lo que necesita la conformidad por llamada, antes de que R3-ANALYSIS-4 y R3-TRACE-2 puedan prometerla:

- **El contexto llega a la llamada anidada.** El contexto en proceso de los deadlines ya llega a los intentos
  asíncronos; cada tipo de método (síncrono, asíncrono, `Mono`, `Flux`, `Pipeline`) está soportado solo cuando un test
  lo muestra, y una llamada a la que no llega el contexto se cuenta como no vista, nunca como una llamada sin
  anidamiento.
- **El muestreo se declara.** Una traza muestreada, o un span que falta, hace desconocida esa llamada, nunca conforme.
- **Su coste es opcional.** Contar por llamada original lee y lleva estado en cada llamada, así que está desactivado
  por defecto y se mide, antes y después, como cualquier cambio en el camino caliente.
- **Un proceso.** El contexto no cruza la red; la topología entre servicios viene de las trazas o de un mesh, nunca
  solo de los archivos del plan.

Un test determinista puede afirmar la conformidad exacta, porque registra cada llamada: `testkit` ejecuta el código
generado sobre un stub con un `ManualClock`, así que se conocen cada intento, cada espera y cada corte, como en
R3-SIM-1.

### Casos resueltos :id=telemetry-cases

Cada caso es un test de aceptación de R2-METRICS-4, R3-ANALYSIS-4 o R3-TRACE-2, y un ejemplo en cada idioma de esta
documentación:

| Caso | Qué se puede mostrar |
|---|---|
| `search` y `suggest` comparten el retry `catalog` | Las métricas se unen a los dos métodos; ninguna métrica atribuye un intento a uno de ellos |
| Un breaker interno rechaza el segundo intento del retry | Cuenta como intento `2` `rejected`: empezado, sin ninguna llamada al método |
| Un llamador cancela una llamada asíncrona durante su segundo intento | No se cuentan ni la llamada ni ese intento; el primer intento sí |
| Una traza pierde el span de una llamada anidada | Esa llamada original se informa como desconocida, y el conteo de llamadas vistas baja en una |
| Un test con un `ManualClock` y un stub que falla dos veces | La aserción ve exactamente tres intentos y sus tiempos, y falla si el plan permite dos |

## Qué demuestra un replay :id=replay-semantics

Un conjunto finito de escenarios no puede demostrar una cota por sí solo: los tiempos de los fallos, el jitter y los
hedges que se solapan son continuos, y los dos peores casos (la espera más larga y la mayor cantidad de intentos) vienen
de caminos distintos. Esta sección dice qué afirma R3-SIM-1, cómo se acota su búsqueda y qué no afirma nunca.
Complementa la aritmética de los presupuestos de tiempo ([diseño](design.md#time-budgets)) en vez de repetirla.

### Tres herramientas, tres afirmaciones :id=replay-claims

| Herramienta | Qué muestra | Qué no muestra |
|---|---|---|
| La cota aritmética | Una cota superior de toda ejecución del modelo soportado: `WorstCase` al compilar y al crear una instancia | Que alguna ejecución la alcance: la cota puede ser holgada, por ejemplo el tope `maxDuration` de un retry más un intento |
| Un testigo | Una ejecución concreta, construida de forma determinista y reproducida sobre el código generado con un `ManualClock`, que alcanza un valor | Que la cota sea ajustada, cuando el testigo queda por debajo; nada sobre las ejecuciones que no reprodujo |
| El análisis exhaustivo | Toda ejecución de un modelo abstracto finito, el de abajo | Nada fuera de ese modelo: otros tiempos, otras políticas, trabajo que no coopera |

### El modelo :id=replay-model

Cada intento termina en un resultado de un conjunto finito, en un extremo del tiempo que puede tardar:

- **Un éxito**, o **un fallo que no se reintenta**: el camino termina.
- **Un fallo reintentado**, lo antes posible (enseguida) o lo más tarde posible (justo antes de su timeout).
- **Un timeout**, en su valor o donde lo corta el deadline.
- **Un rechazo** de una capa interna (breaker, bulkhead, rate limiter, adaptive limit, un deadline vencido), que no
  tarda nada y cuenta como intento.

Cada espera toma su valor más corto o el más largo después del jitter. Un intento cuya espera termina sin tiempo
restante en el deadline no empieza, como muestra la [guía de deadlines](guides/deadlines.md); la igualdad cuenta como
sin tiempo restante. Las capas se leen en el orden efectivo, `@PolicyOrder` incluido, así que un timeout alrededor del
retry y uno por intento dan modelos distintos. Una política cuya decisión depende del historial (la ventana de un
breaker, el presupuesto de un hedge, un adaptive limit) se modela con la admisión que alarga el camino: admite, o
rechaza enseguida donde un rechazo se reintenta. Los intentos de un hedge empiezan en sus retrasos, o antes tras un
fallo listado en `hedgeOn`.

Fuera del modelo, como en el contrato: el tiempo propio del fallback, el retraso del temporizador, el código síncrono
que ignora la interrupción, el tiempo que tarda un método asíncrono en devolver su stage y el trabajo que sigue
después de una cancelación.

Los extremos bastan para los dos peores casos de un retry con timeouts y un deadline: la espera más larga viene de los
fallos más tardíos y las esperas más largas, y la mayor cantidad de intentos de los fallos más tempranos y las esperas
más cortas. Por eso los dos testigos se construyen directamente; el análisis exhaustivo sirve para comprobar el propio
modelo, y para las combinaciones en que la longitud de un camino no es monótona en sus tiempos.

### Búsqueda acotada :id=replay-search

Cuatro resultados que continúan y dos esperas dan ocho opciones por intento reintentado, así que un retry de N intentos
tiene 8^(N−1) prefijos: 64 para tres intentos, unos 134 millones para diez. Por eso una búsqueda se acota:

- **Límites** de estados, intentos y tiempo simulado, indicados en el informe.
- **Poda** solo donde es correcta: un prefijo que ha pasado el deadline termina; los prefijos que llegan al mismo
  estado (número de intento, tiempo usado, tiempo restante) se fusionan.
- **Determinismo:** los resultados se prueban en un orden fijo, y cualquier elección aleatoria sale de una semilla que
  el informe imprime, así que una ejecución se puede reproducir.
- **Tres resultados:** *completa*, se visitó cada estado del modelo finito; *truncada*, se alcanzó un límite, con lo
  que se visitó y qué límite la detuvo, y nunca se informa como completa; *contraejemplo*, una ejecución más allá de
  la cota o del contrato, con su traza.

### Qué establece un test :id=replay-oracle

- **Ninguna ejecución reproducida supera la cota aritmética.** El código generado, sobre un `ManualClock`, es el
  oráculo; un fallo imprime la traza y el primer paso en que se aparta de la línea de tiempo del plan. Los
  presupuestos de tiempo ya lo comprueban sobre retries y timeouts aleatorios.
- **Cada peor caso tiene su propio testigo.** Para el [ejemplo](#example) una vez que sus intentos suben a tres (un
  timeout de 200 ms cada uno, esperas de 50 ms, `total = "500ms"`):

```text
longest wait     attempt 1 times out at 200ms, wait 50ms
                 attempt 2 times out at 450ms, wait 50ms
                 500ms: no time left, attempt 3 does not start              -> 500ms, 2 attempts
most attempts    attempt 1 fails at once, wait 50ms
                 attempt 2 fails at once, wait 50ms
                 attempt 3 starts at 100ms                                  -> 3 attempts
```

- **Un contraejemplo hace fallar el test.** Un código generado que empezara un cuarto intento, o retuviera al llamador
  520 ms, fallaría con su traza y el paso en que se salió del plan.

Fuera de alcance, como en el resto de esta página: la carga, los tiempos de red, las predicciones de cómo rinde un
algoritmo y las garantías para una flota.

## Las reglas :id=rules

- **Versiones mayores reales, que empiezan por condiciones y no por fecha.** 2.0 es una mayor en el sentido de la
  [compatibilidad](reference/compatibility.md): puede romper lo que 1.x mantenía. Una ruptura se lista en la sección de
  la mayor, más abajo, antes de empezar su trabajo, y llega con una guía de migración. Una mayor empieza solo cuando se
  cumplen [sus condiciones](#gate-2), y no se hace sin una ruptura que la necesite: el trabajo posterior a 2.0 sale en
  versiones menores 2.x, y una 3.0 solo existe si alguna de ellas necesita una ruptura.
- **Primero opt-in, por defecto en la mayor.** Lo que una mayor activa por defecto sale antes como opt-in en una
  versión menor de la línea anterior (marcado `@Experimental` mientras se asienta), para que se use antes de ser el
  valor por defecto.
- **Primero la evidencia.** Las comprobaciones se construyen en el orden de la evidencia de que previenen incidentes.
  Un hallazgo del análisis se informa como una nota: un build falla por uno solo cuando el proyecto lo pide, como hace
  un contrato. Una declaración inválida sigue siendo un error, como lo es hoy cada código `R4C-*`.
- **El camino caliente sigue igual.** Sin asignaciones en el éxito, sin locks, sin leer el reloj si la función no lo
  necesita, y números de JMH antes y después de cualquier cambio a una política. El análisis ocurre al compilar y al
  crear una instancia, nunca en una llamada.
- **Comprobado, no sintetizado.** El equipo elige las políticas y sus números; el compilador los comprueba contra el
  contrato y deriva solo lo que se sigue de él por aritmética, impreso en el plan como si estuviera escrito. Nunca elige
  un número que necesite datos que no tiene: la latencia, la tasa de error o la capacidad del servicio de detrás.
- **La adaptación se queda dentro del plan.** En ejecución, una política puede bajar un límite y devolverlo hasta su
  techo, o renunciar a trabajo que el plan permite, como un intento que no puede terminar antes del deadline, pero
  nunca sobrepasa el peor caso del plan. Cada una de esas decisiones es un evento y una métrica, y se puede observar
  antes de aplicarla; observar muestra cuándo actuaría un controlador, no dónde se asentaría.
- **Por llamada, no por sistema.** El plan acota lo que pueden hacer una llamada y una instancia. Los fallos
  metaestables dependen de tasas, colas y del número de instancias, así que pasar todas las comprobaciones del plan no
  certifica a un sistema frente a ellos.
- **Medido, no prometido.** No se afirma un coste ni una velocidad antes de medirlos ([benchmarks](benchmarks.md)).
- **La librería termina en la telemetría.** Emite métricas mediante Micrometer y OpenTelemetry; los dashboards y las
  alertas son de Grafana y similares.
- **Lo que ve un procesador de anotaciones.** Un procesador que corre en javac y en ecj, como se prueba este, ve
  firmas, no cuerpos de métodos, y no puede listar los recursos de sus dependencias. Qué método protegido llama a cuál
  se descubre entonces en ejecución, nunca al compilar.

## 1.x: el motor de ejecución :id=line-1

Hecho: las ocho políticas, sync, async y Reactor ([políticas](policies/README.md)); su semántica fijada por tests (qué
es un intento, qué se reintenta, un timeout por intento o alrededor del retry, qué se cancela, qué registra un
breaker); bundles y `@PolicyOrder` (1.3.0); presupuestos de tiempo, el manifiesto, los deadlines y las tareas marcadas
como hechas abajo (1.4.0). *Hecho para 1.4.0* significa fusionado en `main` y publicado en 1.4.0, prevista para el 1
de enero de 2027; hasta que esa versión esté en Maven Central, solo está en los snapshots.

Lo que queda para 1.x, compatible con ella. Las tareas de las secciones de abajo también salen aquí primero, como
opt-in: la columna *Sale* de 2.0 y la introducción de 2.x dicen cuándo.

| ID | Tarea | Hecho cuando |
|---|---|---|
| R1-TEST-1 | **Hecho para 1.4.0** (#284). La documentación dice lo que prueban los tests: cancelar una llamada async llega al delegado (`design.md`), el número de capa del timeout y el timeout alrededor de todo el retry (`policies/timeout.md`) | Las páginas coinciden con los tests, en todos los idiomas |
| R1-TEST-2 | **Hecho para 1.4.0** (#282). Un test ejecuta la misma operación fallida con el breaker dentro y fuera del retry | Registra tres fallos dentro, uno fuera |
| R2-METRICS-1 | **Hecho para 1.4.0** (#282). El test de aceptación en los dos módulos de métricas: una operación falla dos veces y tiene éxito al tercer intento | Una llamada lógica, tres intentos y un éxito se leen en las métricas |
| R2-METRICS-2 | **Hecho para 1.4.0** (#298). Los intentos son una métrica propia, añadida junto a las métricas existentes: la duración de cada intento con su número, aparte de la llamada lógica, como los informa Polly (OpenTelemetry no tiene una convención para esto más allá de `http.request.resend_count` en HTTP). Los retries síncronos generados antes de esta tarea no informan intentos. Los asíncronos, Mono/Flux y Pipeline sí. Hecho para los intentos del retry; los intentos del hedge quedan para 1.5 ([diseño](design.md#attempt-metrics)) | El test de aceptación lee tres intentos sin fórmula; ninguna métrica cambia |
| R2-METRICS-3 | **Hecho para 1.4.0** (#283). El contrato de métricas lista cada transición y cada razón por la que un retry o un hedge se rinde | `contract/metrics.txt` las tiene |
| R2-POLICY-1 | **Hecho para 1.4.0** (#294). Un timeout por intento y un límite a toda la operación en un mismo método: `@Timeout(value, total)`, construido sobre los [deadlines](guides/deadlines.md). Dentro del deadline un timeout espera el menor entre su valor y el tiempo que queda, y el retry empieza otro intento mientras quede tiempo una vez pasada su espera, aunque sea menos del que necesita un intento entero: el deadline corta entonces ese intento. Una regla que no empieza ningún intento salvo que pueda terminar a tiempo no es de 1.4.0; se propone en R3-ADAPT-1. `@Retry(maxDuration = …)` sigue acotando la operación sin cortar un intento ya empezado ([timeout](policies/timeout.md#total)). No en `Mono` y `Flux` ([R4C-ASY-005](errors.md#r4c-asy-005)) | Tests con un `ManualClock`, y el peor caso del presupuesto de tiempo lo conoce |
| R2-POLICY-2 | **Hecho para 1.4.0** (#292). `Pipeline` acepta un orden, como `@PolicyOrder` | `Pipeline` y el código generado se comportan igual en cualquier orden |
| R2-COMPILER-1 | **Hecho para 1.4.0** (#285). Cada error de compilación dice cómo corregirlo, o enlaza a su sección de la referencia de errores | Un test comprueba cada código |
| R2-COMPILER-2 | **Notas.** El procesador informa como nota, no como error, un hallazgo que el proyecto no pidió hacer cumplir; hoy solo informa errores. Una opción, con el nombre que decida su pull request, convierte las notas en errores | Un test muestra una nota con la que el build pasa, y la opción haciéndolo fallar |
| R2-CONTRACT-1 | **El contrato.** `@ResilienceContract(maxLatency, maxAttempts, maxConcurrency, sideEffects)` dice lo que un método espera de sus políticas, con las unidades y exclusiones de [qué cuenta un contrato](#contract-semantics). Se comprueba al compilar con los valores que conoce el procesador (los escritos y los valores por defecto incorporados), y otra vez al crear una instancia con su configuración efectiva, como los presupuestos de tiempo ([R4C-REG-010](errors.md#r4c-reg-010)): los ajustes que gobiernan el manejo de fallos a menudo no se comprueban hasta que un fallo los ejecuta (PCheck). `@TimeBudget` queda como su forma corta para `maxLatency`. **`maxLatency`** acota la espera del llamador, no el trabajo que sigue después de que un timeout lo cancele. **`maxAttempts`** cuenta los intentos que pueden empezar el retry o el hedge del propio método; los reintentos en una librería cliente, un proxy o el servicio de detrás no se ven, y contarlos necesita evidencia que el plan no tiene, como una declaración del equipo o trazas. **`maxConcurrency`** cuenta los intentos en vuelo en una instancia, no en la flota: N réplicas admiten hasta N veces el límite. Una cláusula que no se puede demostrar falla, y romper una hace fallar el build o la creación de la instancia: el equipo lo pidió | Los [casos resueltos](#contract-cases) son tests, entre ellos: tres intentos con un deadline de 500 ms rompen `maxAttempts = 2` por un fallo temprano, aunque el tiempo alcance; un bulkhead fuera de un hedge rompe `maxConcurrency`; un `config` con nombre que sube los intentos falla al crear la instancia |
| R2-CONTRACT-2 | **Efectos secundarios.** `sideEffects` es `NONE`, `IDEMPOTENT`, `NON_IDEMPOTENT` o, por defecto, `UNKNOWN`, como `idempotency_level` de protobuf. Un retry o un hedge sobre un método `NON_IDEMPOTENT` hace fallar el build; un retry sobre un método cuyo contrato lo deja en `UNKNOWN` recibe una nota (R2-COMPILER-2). Un hedge ya declara idempotente a su método | Un hedge sobre un método `NON_IDEMPOTENT` falla; un retry sobre uno `UNKNOWN` pasa con una nota |
| R2-CONTRACT-3 | **Contratos sobre un `Pipeline`**, con la semántica de R2-CONTRACT-1. Un `Pipeline` se construye en ejecución y el procesador nunca lo ve, así que sus cláusulas solo se pueden comprobar cuando se construye; es una tarea propia, y hasta que se haga un `Pipeline` no tiene contrato | Un `Pipeline` y el código generado con las mismas capas dan el mismo resultado en cada [caso resuelto](#contract-cases) |

## 2.0: el plan como producto :id=line-2

El plan deja de ser un JSON opt-in y pasa a ser el contrato entre el código, el build y la telemetría. Hay dos planes:
el que escribe el compilador, con lo que dicen las anotaciones, y el que tiene una instancia una vez resuelta su
configuración, que solo existe en ejecución.

| ID | Tarea | Sale | Hecho cuando |
|---|---|---|---|
| R2-PLAN-1 | **El plan compilado**, escrito para cada tipo protegido: el orden efectivo, los valores escritos, el peor caso, el contrato y el margen de cada cláusula, la clave de cada política (su tipo y su clave en el registro) y si la configuración todavía puede cambiar cada política (un `config` con nombre, claves de configuración). Sin valores por defecto: un default que cambia reescribiría todos los planes al actualizar ([diseño](design.md#manifest)); en su lugar el plan nombra su conjunto de reglas, para que sus valores calculados se puedan reproducir ([tres tipos de valores](#plan-values)). Su formato está documentado para que lo puedan leer los modelos de colas y los simuladores, que estudian lo que el plan no ve | 1.x opt-in, 2.0 por defecto | El formato del plan está documentado y lo comprueba un test de contrato |
| R2-PLAN-2 | **Una comprobación del plan** para cualquier build: una aserción de `testkit` compara los planes de un proyecto con una base guardada en el repositorio y nombra cada cambio ("`search`: peor caso 3.6s → 7.2s"). Un proyecto también puede ejecutarla en CI sobre los planes resueltos de la configuración de un despliegue (R2-PLAN-3), para que un cambio en esas propiedades se revise como un cambio en el código: los cambios de configuración causan fallos que los tests con la configuración por defecto no ven (ctest). Solo ve las configuraciones que le da el CI; la comprobación al crear una instancia cubre el resto. Nunca lista un class path: sus entradas son explícitas, y una entrada incompleta falla ([qué demuestra una comprobación del plan](#plan-semantics)) | 1.x opt-in, sobre el manifiesto actual | Un cambio de política en el código, o en una configuración de despliegue que el CI comprueba, hace fallar la comprobación hasta que la base se actualiza en el mismo pull request |
| R2-PLAN-3 | **El plan resuelto**: los valores que tiene una instancia una vez creada, sacados de su snapshot, legibles desde el registro y los endpoints, junto al plan compilado | 1.x opt-in | Un test muestra en ambos planes un valor configurado que difiere de la anotación |
| R2-METRICS-4 | La etiqueta `name` de cada métrica es una clave del registro que está en el plan, unida por tipo y clave. La unión es de uno a muchos: una clave compartida por `name` lleva a cada método que la usa ([tres identidades](#telemetry-identity)) | 1.x | Un test une las métricas de un ejemplo en ejecución con su plan, incluidos dos métodos que comparten un retry |

Lo que 2.0 rompe, el único cambio incompatible con 1.x:

- El manifiesto pasa a ser el plan compilado: se escribe por defecto, todavía en JSON, con un `format` nuevo.
  `-Ar4c.manifest=false` sigue apagándolo, y la guía de migración lista lo que cambia entre los formatos 1 y 2.

Lo que 2.0 mantiene, por decisión:

- El código generado por un procesador 1.x corre en un runtime 2.x. Esto mantiene, durante toda la línea 2.x, los
  miembros de `dev.resilience4cata.generated` y los builders de configuración que llama el código generado. Las clases
  generadas antes de 1.4.0 no informan conteos de llamadas, los retries síncronos generados antes de R2-METRICS-2 no
  informan intentos (los asíncronos, Mono/Flux y Pipeline sí), y una librería sin plan queda fuera del análisis de
  2.x.
- Los nombres y etiquetas de las métricas. Las métricas nuevas, como la de intentos, se añaden en 1.x; 2.0 no retira
  ninguna, así que los dashboards y las alertas siguen funcionando.
- Todo lo demás que lista la [compatibilidad](reference/compatibility.md): las anotaciones, las claves de
  configuración, la API Java, los códigos de error, el JSON de los endpoints, las propiedades de las integraciones y
  Java 21 como mínimo.

### Cuándo empieza 2.0 :id=gate-2

El dueño revisa el estado del plan unos seis meses después de 1.4.0 (a mediados de 2027). Es una revisión, no una
fecha de publicación: 2.0.0 se publica cuando se cumplen sus condiciones, y nunca porque haya llegado una fecha. Tres
pasos tienen sus propios requisitos:

| Paso | Qué permite | Requisitos |
|---|---|---|
| Trabajo en vista previa en 1.x | Campos nuevos del manifiesto, APIs `@Experimental`, comprobaciones opt-in | La semántica de esta página, y el diseño de la tarea aprobado en su pull request |
| Cambiar el valor por defecto, en una rama de 2.0 | Escribir el plan por defecto, formato 2 | Todas las condiciones técnicas de abajo |
| Publicar 2.0.0 | Publicar la versión mayor | Las condiciones técnicas, y la adopción de la comprobación del plan o una decisión registrada del dueño ([abajo](#gate-2-decision)) |

**Condiciones técnicas.** Deben cumplirse todas:

- **Migración del formato.** Una comprobación del plan lee los formatos 1 y 2, un test compara una base guardada en el
  repositorio en 1.x con un build de 2.0, y la guía de migración lista cada campo que cambia
  ([formato del plan](#plan-format)).
- **El opt-in se usó.** Los campos del plan han salido en una versión menor 1.x publicada y han dejado la vista previa.
- **Comprobaciones reproducibles.** Los [casos resueltos](#plan-cases) de la comprobación del plan pasan: un build
  limpio y uno incremental escriben los mismos bytes, en javac y en ECJ.
- **Sin regresiones con las funciones apagadas.** Con el plan escrito por defecto, el código generado y la puerta de
  asignaciones no cambian, y los números JMH de las políticas, con uno y cuatro threads, se miden antes y después en
  ARM y en x86 (la comparación en x86 sigue pendiente en [plan-1.0](plan-1.0.md#after-10)). Los tests de fallos y
  cancelaciones bajo una carga en bucle abierto, en las dos máquinas, se comportan como antes. Son evidencia de
  calidad, no objetivos: ningún múltiplo frente a otra librería es una condición.

**Adopción.** Una señal es obligatoria; las demás informan la revisión:

- *Obligatoria:* al menos tres proyectos de fuera de este repositorio usan la comprobación del plan (R2-PLAN-2), vistos
  en código público o informados por su equipo con permiso para contarlos. Un piloto privado puede quedar anónimo
  ("un equipo de pagos"), solo con su consentimiento.
- *Informativas:* organizaciones que usan resilience4cata en un piloto o en producción; personas distintas del dueño
  que abren issues o discusiones, contadas por autor, no por issue, sin contar bots ni issues automáticas; una segunda
  persona con permisos de merge o de release; un bug o incidente informado que el plan o su análisis habrían
  detectado, en una de las clases que cuentan los estudios de abajo (un timeout ausente o mal usado, un retry sin
  tope, un retry de una operación que no es seguro repetir, ajustes que se contradicen, un fallback que falla junto
  con lo que protege).

#### La decisión :id=gate-2-decision

La decisión se escribe en un issue de GitHub abierto para la revisión, con la evidencia vista para cada condición y
cada señal. Sin las condiciones técnicas, 2.0 no empieza. Con ellas y sin la adopción obligatoria, decide el dueño:
publicar, con las razones escritas en ese issue, o aplazar, con el plan siguiendo como opt-in en 1.x y la próxima
revisión fijada ahí. Mientras tanto 1.x sigue recibiendo funciones compatibles; su [soporte](reference/support.md) no
cambia.

### En qué orden :id=delivery-order

Cada paso necesita los anteriores. El trabajo fuera de este camino sale en versiones menores compatibles cuando su
propia evidencia lo justifica.

| Paso | Tareas | Necesita |
|---|---|---|
| 1. Terminar 1.4.0 | Las tareas marcadas como hechas en [1.x](#line-1) | — |
| 2. Semántica y notas | [Contratos](#contract-semantics), [comprobaciones del plan](#plan-semantics) y [telemetría](#telemetry-semantics), escritas; notas, R2-COMPILER-2 | 1 |
| 3. Contrato opt-in y plan compilado | R2-CONTRACT-1, R2-CONTRACT-2 (sus notas necesitan R2-COMPILER-2), R2-PLAN-1 | 2 |
| 4. Una comprobación contra la base en CI | R2-PLAN-2 sobre planes compilados | R2-PLAN-1 |
| 5. Comprobaciones de despliegue | R2-PLAN-3, R2-PLAN-2 sobre planes resueltos, R2-METRICS-4 | 4 |
| 6. Conformidad observada | R3-ANALYSIS-4, R3-TRACE-2, con sus [requisitos previos](#telemetry-conformance) | 5 |
| 7. El plan por defecto | 2.0, formato 2 | Las [condiciones](#gate-2) |

La adaptación y el replay (R3-ADAPT-1 a R3-ADAPT-4), los valores derivados (R3-DERIVE-1) y la simulación (R3-SIM-1)
vienen después del paso 4 en versiones menores 2.x, cada una cuando su propia evidencia lo justifica, y nunca retrasan
2.0. Los contratos sobre un `Pipeline` (R2-CONTRACT-3) siguen al paso 3.

## 2.x: razonar sobre el sistema :id=line-3

El compilador explica consecuencias, no solo errores. Este trabajo evoluciona en versiones menores 2.x, compatibles con
2.0; los IDs mantienen su prefijo `R3`, y una 3.0 solo se hace si una de estas tareas necesita una ruptura, listada aquí
antes de empezar su trabajo. Las comprobaciones se listan en el orden de su evidencia; cada una sale primero como nota
opt-in en 1.x o 2.x. Cuando un método tiene contrato, una comprobación se mide contra su cláusula y un incumplimiento
hace fallar el build; sin contrato, la comprobación es una nota.

| ID | Tarea | Evidencia | Hecho cuando |
|---|---|---|---|
| R3-ANALYSIS-2 | **Carga.** El plan dice cuántas llamadas puede recibir el servicio detrás de un método por cada llamada lógica a partir de las propias políticas del método: los intentos de su retry o de su hedge (nunca ambos en un método), contados como los cuenta `maxAttempts`. Los reintentos en una librería cliente, un proxy o el servicio no entran en la cuenta | Los reintentos en varias capas se multiplican: el libro de SRE y AWS muestran 64× y 243×. En los incidentes metaestables estudiados, la política de reintentos es el efecto más común que mantiene un fallo; una política de dos reintentos como mucho amplifica el trabajo tres veces como mucho, y una sin tope no le deja al sistema ninguna región estable (Huang et al.) | Casos conocidos dan números conocidos en los tests del plan, incluido un fallo temprano que un deadline no corta |
| R3-ANALYSIS-5 | **Presupuestos.** Un retry o un hedge sin presupuesto de carga se informa, antes que la falta de jitter: el backoff reparte los reintentos pero no limita su carga | Los bugs de reintentos se reparten casi por igual entre si reintentar, cuándo y cómo; los topes y las esperas ausentes son un tercio de ellos, y la mayoría de lo que encuentran los checkers de WASABI (Stoica et al.). El backoff detuvo la mayoría de los círculos viciosos reproducidos, pero no una vez alcanzado su tope (Qian et al.), y no reduce la carga cuando los clientes son muchos e independientes (Brooker); gRPC limita los reintentos con tokens | Un retry sin presupuesto recibe una nota; uno con presupuesto, no |
| R3-ANALYSIS-1 | **Tiempo.** Cada llamada remota tiene un timeout; un timeout por intento cabe dentro del límite de toda la operación; cuando un límite externo corta lo que podrían tardar las políticas internas, el build lo dice, con la suma y el corte. Los ajustes que deben ser coherentes forman un catálogo, cada uno con un ID, un test y un código de error: la ventana de un breaker al menos el doble del timeout por intento, como comprueba el handler estándar de resiliencia HTTP de .NET; un retraso de hedge más corto que el timeout por intento; una espera de bulkhead o de rate limiter más corta que el timeout que la rodea; un umbral de llamada lenta del breaker no más largo que el timeout | El 78 % de los bugs de timeout estudiados en sistemas cloud son timeouts ausentes o mal usados (Dai et al.). Las dependencias entre ajustes son comunes y rara vez están documentadas (cDep); el 48 % de los fallos parciales estudiados deja una función atascada (Lou et al.) | El ejemplo de arriba informa 700 ms posibles y un corte en 500 ms, y cada regla del catálogo tiene un ejemplo que falla |
| R3-ANALYSIS-3 | **Semántica.** El plan dice qué observa cada política según su lugar: un breaker que registra cada intento o toda la operación, un fallback que oculta un rechazo. Un fallback que llama a la misma dependencia que el método que protege se informa cuando su destino está declarado, porque el procesador no puede leer cuerpos de métodos | La mayoría de los fallos catastróficos vienen de errores no fatales mal manejados (Yuan et al.); los fallbacks al mismo servidor y los timeouts mal configurados en llamadas anidadas están entre los bugs que reproduce la inyección de fallos a nivel de servicio (Filibuster) | Los valores cambian con `@PolicyOrder` |
| R3-ANALYSIS-4 | **Entre métodos, en ejecución.** Con los deadlines de 1.4.0, una llamada protegida hecha dentro de otra se ve cuando ocurre: el contexto en proceso lleva la llamada externa, así que su profundidad y los intentos que multiplica se informan como métrica, y cada intento se puede contar contra la llamada original. Sus requisitos previos están en [conformidad por llamada](#telemetry-conformance): el contexto debe llegar a la llamada anidada, síncrona, asíncrona y Reactor, y contar es opcional, con un coste medido. Ve llamadas dentro de un proceso; los archivos del plan por sí solos no dan ninguna topología entre servicios, pero el plan se puede exportar como grafo de llamadas para herramientas que ven la red y el mesh | Los reintentos en capas entre servicios son el caso más caro de arriba; el procesador no puede ver qué método llama a cuál | Un ejemplo con dos tipos protegidos informa un retry anidado en ejecución, con los intentos de una llamada original |
| R3-DERIVE-1 | **Valores derivados.** Con un contrato, un valor no escrito que se sigue de él por aritmética se deriva y se imprime en el plan como si estuviera escrito: con `maxLatency = "300ms"`, dos intentos con una espera de 50 ms dan a un `@Timeout` sin valor (300 − 50) / 2 = 125 ms cada uno. Un timeout derivado viene con una nota de que debe quedar por encima de la latencia de cola medida del servicio: más intentos con el mismo `maxLatency` lo acortan, y un timeout corto empieza antes la amplificación (Huang et al.). Un valor que necesita datos, como el retraso de un hedge a partir de la latencia o los intentos a partir de un objetivo de disponibilidad, no se deriva | Los buenos timeouts salen de percentiles medidos, como el p99.9 del servicio (Brooker), que un compilador no ve; la aritmética sí la puede hacer | El plan muestra un valor derivado con su nota, y un cambio del contrato lo cambia |
| R3-ADAPT-1 | **Adaptación dentro del contrato.** En ejecución, una política se mueve solo dentro de lo que el plan permite: salta un intento que no puede terminar antes del deadline (más estricto que el deadline de 1.4.0, que empieza un intento mientras quede algo de tiempo, R2-POLICY-1), deja de reintentar cuando se agota su presupuesto, y un adaptive limit se mueve entre su `minLimit` y su techo, el `maxConcurrency` del contrato o, sin él, su propio `maxLimit`, con los algoritmos que ya tiene (Gradient2, con su promedio exponencial, y AIMD). Cada decisión es un evento y una métrica. Un límite acota una instancia: muchas instancias en sus límites todavía pueden sobrecargar el servicio de detrás, lo que solo acota el control de admisión en ese servicio (Breakwater), y no se promete que los límites guiados por la latencia sean justos entre instancias (Arun et al.) | gRPC acota todos los intentos con el deadline de la llamada; gRPC, Finagle y los SDK de AWS limitan los reintentos con tokens. AWS no recomienda su modo de reintento adaptativo como valor por defecto general, y los breakers pueden oscilar (Brooker) | Tests con un `ManualClock`: un adaptive limit nunca supera su techo, y un intento saltado no cuenta como llamada |
| R3-ADAPT-2 | **Modo sombra.** Un adaptive limit calcula su límite y lo informa sin aplicarlo: «habría bajado el límite a 60» es un evento y una métrica, mientras las llamadas siguen con la política activa. Un límite sombra nunca ve el efecto de sus propias decisiones, así que muestra cuándo y en qué dirección actuaría el controlador, no el límite en el que se asentaría | Un equipo ve qué haría un controlador antes de que rechace una llamada; las decisiones evaluadas sin su realimentación pueden diferir mucho de las mismas decisiones desplegadas (Lécuyer et al.) | Un test muestra el límite sombra bajando bajo carga sin que se rechace ninguna llamada |
| R3-ADAPT-3 | **Replay.** `testkit` ejecuta un algoritmo de límite sobre una serie grabada de observaciones por ventana (latencia media y mínima, throughput, llamadas en curso, caídas), con un `ManualClock`, y lista cada decisión y si se quedó dentro del contrato. Hacer replay del algoritmo grabado comprueba que es determinista. Comparar otro solo es válido hasta la primera ventana en que su decisión difiere de la grabada, porque una decisión distinta habría cambiado las observaciones siguientes; el replay nombra esa ventana. Grabar cuesta un evento por ventana, opt-in. Qué haría un cambio con la latencia, y las decisiones después de esa ventana, siguen necesitando una prueba controlada | La evaluación guiada por trazas supone que el algoritmo no cambia la traza, y está sesgada cuando lo hace (CausalSim); esquemas que parecían mejores en simulación no superaron a una base simple al desplegarse (Puffer) | Un replay del algoritmo grabado reproduce sus decisiones una por una; un replay de otro nombra la primera ventana en que divergen |
| R3-ADAPT-4 | **Algoritmos propios de un equipo.** Una interfaz pública para algoritmos de límite (`ResilienceAlgorithm`; el nombre se decide en su pull request), `@Experimental`, llamada una vez por ventana y nunca en una llamada. La librería sigue acotando su resultado entre `minLimit` y el techo, y mantiene el último límite bueno cuando el algoritmo lanza una excepción o no llega a su ventana, así que un equipo puede probar un PID u otro controlador sin que la librería lo prometa | concurrency-limits de Netflix expone sus algoritmos mediante una interfaz `Limit`; los controladores aprendidos no se pueden validar del todo fuera de línea, así que sus límites se aplican en ejecución (SOL) | Un algoritmo escrito en un test corre en modo sombra y en un replay, un resultado por encima del techo se acota, y uno que lanza una excepción mantiene el último límite bueno |
| R3-SIM-1 | **El peor caso, reproducido.** `testkit` ejecuta el código generado de un tipo contra una implementación que falla, escrita por el test, con un `ManualClock`, y lista la línea de tiempo: cada intento, espera y corte. Construye un testigo para cada peor caso, la espera más larga y la mayor cantidad de intentos, a partir del [modelo](#replay-model) de resultados y esperas, como hace la inyección de fallos a nivel de servicio (Filibuster), y puede recorrer ese modelo finito dentro de límites indicados, informando una ejecución como completa, truncada o un contraejemplo ([qué demuestra un replay](#replay-semantics)). Un testigo muestra que se alcanza un valor; solo la cota aritmética cubre toda ejecución. No simula carga ni caídas, que dependen de un tráfico que el plan no tiene | Los fallos metaestables dependen de la carga, del número de clientes y de ciclos entre servicios, y ocurren sin ningún bug en el código (Isaacs et al.) | Para el ejemplo de arriba, dos testigos separados: 500 ms con dos intentos, y tres intentos; ninguna ejecución reproducida supera la cota aritmética; una búsqueda que alcanza su límite se informa como truncada |
| R3-TRACE-1 | **Trazabilidad.** Para una operación de `examples`: la política declarada, lo que comprobó el compilador, el plan, el código generado, el test y las métricas, unidos por su clave en el registro | — | Un test cruza los seis pasos |
| R3-TRACE-2 | **Conformidad.** Una aserción de `testkit` de que los intentos y la latencia observados quedan dentro de lo que el plan permite; en producción, la misma comparación sobre métricas y trazas encuentra amplificación que ningún presupuesto limita. Las métricas dan totales, que no pueden demostrar un máximo ni un percentil; una cota por llamada original necesita sus intentos correlacionados, como en R3-ANALYSIS-4, y solo un test o una traza completa pueden mostrarla ([conformidad por llamada](#telemetry-conformance)) | Lo que observan los llamadores puede diferir de lo que informan los health checks (gray failure) | Un límite superado hace fallar el test con los números del plan y el primer paso que se salió del plan; un test que vio solo algunas llamadas dice cuántas |

Lo que 3.0 rompería: nada planeado. El trabajo de arriba sale en versiones menores 2.x, y 3.0 solo se hace si alguna de
ellas necesita una ruptura.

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
- Controladores PID o predictivos por modelo incorporados. El control por realimentación de un límite de concurrencia
  está publicado (Diao et al., Hellerstein et al.), pero cada diseño depende de un modelo identificado para un sistema,
  y sus garantías valen cerca de ese modelo; la librería no tiene ninguno, y por eso controladores de sobrecarga como el
  de SEDA eligieron AIMD (Welsh y Culler). Un equipo puede conectar el suyo (R3-ADAPT-4).
- Un solver de restricciones: las cláusulas del contrato se comprueban con aritmética.
- Modelos de colas, Monte Carlo y simulación de un sistema. Son la herramienta para los fallos metaestables (Isaacs et
  al.), pero sus resultados dependen de tasas y distribuciones que la librería no tiene. El formato documentado del plan
  es su entrada (R2-PLAN-1); R3-SIM-1 enumera el peor caso de una llamada.

## Fuentes :id=sources

Industria:

- Google, *Site Reliability Engineering*, "Addressing Cascading Failures":
  https://sre.google/sre-book/addressing-cascading-failures/
- M. Brooker, "Timeouts, retries and backoff with jitter", Amazon Builders' Library:
  https://builder.aws.com/content/3EumjoZascWd1oZiEgL8ORlv3qE/timeouts-retries-and-backoff-with-jitter
- M. Brooker, "Fixing retries with token buckets and circuit breakers" y "What is backoff for?":
  https://brooker.co.za/blog/2022/02/28/retries.html y https://brooker.co.za/blog/2022/08/11/backoff.html
- gRPC A6, reintentos del cliente y su limitación: https://github.com/grpc/proposal/blob/master/A6-client-retries.md
- La telemetría de Polly y el handler de resiliencia HTTP de .NET:
  https://www.pollydocs.org/advanced/telemetry.html y https://learn.microsoft.com/en-us/dotnet/core/resilience/http-resilience
- Las comprobaciones del handler estándar de resiliencia HTTP de .NET, en su código:
  https://source.dot.net/Microsoft.Extensions.Http.Resilience/Resilience/Internal/Validators/HttpStandardResilienceOptionsCustomValidator.cs.html
- protobuf, `MethodOptions.idempotency_level`:
  https://protobuf.dev/reference/java/api-docs/com/google/protobuf/DescriptorProtos.MethodOptions.IdempotencyLevel.html
- Los modos de reintento de los SDK de AWS, y cuándo no se recomienda el modo adaptativo:
  https://docs.aws.amazon.com/sdkref/latest/guide/feature-retry-behavior.html y
  https://docs.aws.amazon.com/general/latest/gr/api-retries.html
- concurrency-limits de Netflix, Gradient2, AIMD y la interfaz `Limit`: https://github.com/Netflix/concurrency-limits
- Finagle, presupuestos de reintentos y timeouts: https://twitter.github.io/finagle/guide/Clients.html
- Convenciones semánticas HTTP de OpenTelemetry (`http.request.resend_count`):
  https://opentelemetry.io/docs/specs/semconv/http/http-spans/

Investigación:

- L. Huang et al., "Metastable Failures in the Wild", OSDI 2022:
  https://www.usenix.org/conference/osdi22/presentation/huang-lexiang
- R. Isaacs, P. Alvaro et al., "Analyzing Metastable Failures", HotOS 2025:
  https://doi.org/10.1145/3713082.3730380
- B. Stoica et al., "If At First You Don't Succeed, Try, Try, Again…?" (WASABI), SOSP 2024: https://doi.org/10.1145/3694715.3695971 y
  https://github.com/bastoica/wasabi
- Y. Qian, W. Fan, L. Tan, Y. Zhang, "Vicious Cycles in Distributed Software Systems", ASE 2023:
  https://www.cs.purdue.edu/homes/lintan/publications/vc-ase23.pdf
- T. Dai, J. He, X. Gu, S. Lu, "Understanding Real-World Timeout Problems in Cloud Server Systems", IC2E 2018:
  https://tingdai.github.io/files/understanding_IC2E18.pdf
- J. He, T. Dai, X. Gu, TFix+, bugs de timeout corregidos con un análisis drill-down: https://arxiv.org/abs/2110.04101
- C. Lou, P. Huang, S. Smith, "Understanding, Detecting and Localizing Partial Failures in Large System Software",
  NSDI 2020: https://www.usenix.org/conference/nsdi20/presentation/lou
- P. Huang et al., "Gray Failure: The Achilles' Heel of Cloud-Scale Systems", HotOS 2017:
  https://doi.org/10.1145/3102980.3103005
- D. Yuan et al., "Simple Testing Can Prevent Most Critical Failures", OSDI 2014:
  https://www.usenix.org/conference/osdi14/technical-sessions/presentation/yuan
- T. Xu et al., "Early Detection of Configuration Errors to Reduce Failure Damage" (PCheck), OSDI 2016:
  https://www.usenix.org/conference/osdi16/technical-sessions/presentation/xu
- X. Sun et al., "Testing Configuration Changes in Context to Prevent Production Failures" (ctest), OSDI 2020:
  https://www.usenix.org/conference/osdi20/presentation/sun
- Q. Chen et al., "Understanding and Discovering Software Configuration Dependencies in Cloud and Datacenter Systems"
  (cDep), ESEC/FSE 2020: https://tianyin.github.io/pub/cdep.pdf
- C. S. Meiklejohn et al., "Service-Level Fault Injection Testing" (Filibuster), SoCC 2021:
  https://doi.org/10.1145/3472883.3487005
- I. Cho et al., "Overload Control for µs-scale RPCs with Breakwater", OSDI 2020:
  https://www.usenix.org/conference/osdi20/presentation/cho
- V. Arun, M. Alizadeh, H. Balakrishnan, "Starvation in End-to-End Congestion Control", SIGCOMM 2022:
  https://people.csail.mit.edu/venkatar/cc-starvation.pdf
- M. Welsh, D. Culler, "Adaptive Overload Control for Busy Internet Servers", USITS 2003:
  https://www.usenix.org/legacy/event/usits03/tech/full_papers/welsh/welsh_html/usits.html
- Y. Diao et al., "Using MIMO Feedback Control to Enforce Policies for Interrelated Metrics With Application to the
  Apache Web Server", NOMS 2002: https://cs.uwaterloo.ca/~brecht/servers/readings-new/noms2002_MIMO.pdf
- J. L. Hellerstein, Y. Diao, S. Parekh, D. M. Tilbury, *Feedback Control of Computing Systems*, Wiley-IEEE Press, 2004.
- M. Lécuyer et al., "Harvesting Randomness to Optimize Distributed Systems", HotNets 2017:
  https://sidsen.azurewebsites.net/papers/harvest-hotnets17.pdf
- A. Alomar et al., "CausalSim: A Causal Framework for Unbiased Trace-Driven Simulation", NSDI 2023:
  https://www.usenix.org/conference/nsdi23/presentation/alomar
- F. Y. Yan et al., "Learning in situ: a randomized experiment in video streaming" (Puffer), NSDI 2020:
  https://www.usenix.org/conference/nsdi20/presentation/yan
- Y. Wang et al., "SOL: Safe On-Node Learning in Cloud Platforms", ASPLOS 2022: https://arxiv.org/abs/2201.10477
