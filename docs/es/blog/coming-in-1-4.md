# resilience4cata 1.4.0, el 1 de enero: lo que viene

resilience4cata 1.4.0 sale el 1 de enero de 2027. Es la versión más grande desde la 1.0: siete funcionalidades, la mayoría de las que primero echa de menos quien migra desde Resilience4j. Todas ya están mergeadas y probadas en `main`. Este post repasa qué hacen, cuánto cuestan y qué queda igual.

*10 de diciembre de 2026 · por [fabiangftech](https://github.com/fabiangftech), autor de resilience4cata*

## Nada cambia si no lo pides

Todas las funcionalidades nuevas vienen desactivadas, con una excepción añadida el 11 de diciembre: Micronaut, y Quarkus con OpenTelemetry, ahora llevan por su cuenta el contexto del que llama a los retries, hedges y esperas asíncronos ([cómo desactivarlo](../guides/async.md#context-frameworks)). La API, el código generado y la configuración de la 1.3.0 se quedan como están, y el código generado por cualquier procesador 1.x sigue funcionando sobre la 1.4.0. Actualizar es cambiar un número de versión. En el build cambia una cosa: el procesador ahora depende de `resilience4cata-core`, para la aritmética de los presupuestos de tiempo. Gradle y Maven lo llevan solos al path del procesador, y el class path de la aplicación no cambia.

## Contexto que sigue a las llamadas asíncronas

Un retry asíncrono arranca su siguiente intento en un hilo virtual nuevo, y lo mismo hacen un hedge, el arranque diferido de un rate limiter, una llamada en cola de un bulkhead y un timeout asíncrono que salta. Hasta ahora, el MDC, el span de tracing y cualquier otro thread-local se quedaban atrás, en el hilo de quien llamaba. En la 1.4.0, un `ContextPropagator` en el registry los captura cuando empieza la llamada y los restaura alrededor de ese trabajo:

<!-- not-compiled: excerpt; the compiled version is in guides/async.md -->
```java
ResilienceRegistry registry = ResilienceRegistry.builder()
        .contextPropagator(new MdcPropagator())
        .build();
TrackingClient tracking = Resilient.of(TrackingClient.class, http, registry);

MDC.put("requestId", "r-42");
CompletableFuture<String> status = tracking.track("p-1");
// every attempt, the retries on new virtual threads included, logs with requestId=r-42
```

`resilience4cata-micrometer` añade `MicrometerContextPropagator`, un solo propagador para todo lo que conoce la librería de propagación de contexto de Micrometer: observaciones, tracing y el MDC. Spring Boot, Micronaut y Quarkus registran solos los beans `ContextPropagator`. Ver [métodos asíncronos](../guides/async.md#context).

## Conteo y latencia de llamadas

`recordCalls` cuenta las llamadas de un circuit breaker, un retry y un timeout según su resultado. `recordLatency` además suma cuánto tardaron. Micrometer y OpenTelemetry las exportan como `r4c.circuitbreaker.calls`, `r4c.retry.calls` y `r4c.timeout.calls`, con el resultado como etiqueta:

<!-- not-compiled: configuration -->
```properties
instances.payments.circuitBreaker.recordCalls=true
instances.payments.retry.recordLatency=true
```

Vienen desactivados porque cuestan algo. `recordCalls` no lee el reloj, mientras que `recordLatency` lo lee dos veces por llamada. En los [benchmarks](../benchmarks.md#call-metrics) está el precio de cada uno. Ver [Micrometer](../guides/micrometer.md#call-metrics).

## Un circuit breaker que se mueve solo y espera más cada vez

**`autoHalfOpen`.** Hasta ahora, un breaker abierto sin tráfico seguía en `OPEN` en su snapshot, sus health checks y sus métricas mucho después de pasado `waitInOpen`. Con `autoHalfOpen=true` pasa a half-open cuando termina la espera, como hace `automaticTransitionFromOpenToHalfOpenEnabled` en Resilience4j. Cuesta una tarea por apertura en el temporizador de la librería, y nada cuando está desactivado.

**Una espera creciente en el estado abierto.** `waitInOpenMultiplier` y `maxWaitInOpen` alargan la espera cada vez que el breaker vuelve a abrirse desde half-open. Así, una dependencia que sigue fallando se prueba cada vez con menos frecuencia:

<!-- not-compiled: excerpt; the compiled version is in policies/circuit-breaker.md -->
```java
@CircuitBreaker(waitInOpen = "10s", waitInOpenMultiplier = 2, maxWaitInOpen = "5m")
Receipt charge(Order order);   // 10 s, 20 s, 40 s… up to 5 min; 10 s again once it closes
```

Ver [circuit breaker](../policies/circuit-breaker.md#auto-half-open).

## Presupuestos de tiempo, comprobados por el compilador

Un retry de tres intentos con un timeout de 800 ms y un backoff creciente puede tardar mucho más de lo que espera quien llama al método. `@TimeBudget` dice cuánto puede tardar una llamada, políticas incluidas. El procesador suma lo máximo que puede tardar la llamada y hace fallar el build si el resultado supera el presupuesto:

<!-- snippet: policies-time-budget -->
```java
import dev.resilience4cata.annotation.Retry;
import dev.resilience4cata.annotation.TimeBudget;
import dev.resilience4cata.annotation.Timeout;

public interface QuoteApi {

    @TimeBudget("3s")                             // 3 × 800ms + waits 200ms + 400ms = 3s: fits
    @Retry(maxAttempts = 3, delay = "200ms")
    @Timeout("800ms")
    String quote(String symbol);
}
```

Con `@Timeout("1s")` el mismo método deja de compilar, y el error muestra la suma término a término:

<!-- not-compiled: compiler output -->
```text
error: [R4C-BUD-001] quote has @TimeBudget("3s"), but with the annotations' values (and the built-in defaults for those left unset) a call can take 3.6s:
    the method: no bound of its own
    Timeout: at most 1s = 1s
    Retry: 3 attempts × 1s + waits 200ms + 400ms = 3.6s
```

La configuración puede cambiar esos valores al arrancar, así que el constructor generado vuelve a comprobarlo con los valores configurados. La llamada en sí no paga nada. Ver [presupuesto de tiempo](../policies/README.md#time-budget).

## Un manifest de los métodos protegidos

Con `-Ar4c.manifest=true`, el procesador escribe un archivo JSON por cada tipo protegido. Lista los métodos, sus políticas de la más externa a la más interna, los atributos que fijan las anotaciones, y el peor caso y el presupuesto de cada método. Súbelo al repositorio y un cambio de política aparece en el diff del pull request, donde lo ve quien revisa. Ver [configuración](../guides/configuration.md#manifest).

## Los últimos eventos de cada instancia

`EventHistory` guarda los últimos eventos de cada instancia y los escribe como JSON:

<!-- not-compiled: excerpt; the compiled version is in guides/observability.md -->
```java
EventHistory history = EventHistory.create(50); // the last 50 events of each instance id
ResilienceRegistry registry = ResilienceRegistry.builder()
        .listen(ResilienceEvent.class, history)
        .build();
```

En Spring Boot y Micronaut, `events.buffer-size` mayor que 0 añade el endpoint de solo lectura `resilience4cataevents`. En Quarkus añade una página *Events* a la Dev UI. Viene desactivado: con él activo, cada rechazo, retry, timeout y fallback crea su evento. Ver [observabilidad](../guides/observability.md#history).

## Más rápido, y una regresión corregida

- **Un retry asíncrono cuyo primer intento ya terminó bien** devuelve el resultado al momento, sin seguir la llamada.
- **El rate limiter con contención** iba más lento desde la 1.1.0. Esa versión corrigió una carrera llevando la lectura del reloj al punto donde cuatro hilos compiten por el permiso. La 1.4.0 vuelve a leer el reloj primero, y mantiene la corrección de la 1.1.0 leyéndolo otra vez antes de una espera o un rechazo.

| | Hilos | 1.3.0 | 1.4.0 |
|---|---:|---:|---:|
| Retry asíncrono, primer intento ya terminado | 1 | 24.9 ns, 48 B | **8.8 ns**, 24 B |
| Retry + breaker + timeout + bulkhead en `Mono` | 1 | 197.6 ns, 357 B | **172.3 ns**, 280 B |

Con cuatro hilos, un permiso libre del rate limiter costaba 513 ns antes de la corrección y cuesta 184 ns después, frente a 268 ns en Resilience4j. A cambio, un rechazo cuesta más, 34 → 68 ns, por la segunda lectura del reloj. Frente a Resilience4j 2.4.0, la 1.4.0 fue más rápida en 147 de 152 pares comparables. Los cinco que perdió eran ese rate limiter con cuatro hilos, antes de la corrección.

> [!MEASURED]
> AWS `c7g.xlarge` (Graviton3), JDK 21, 1.3.0 y 1.4.0 en las mismas máquinas, ns y bytes por llamada. De [1.4.0 frente a 1.3.0 y Resilience4j 2.4.0](../benchmarks.md#release-1-4) y [el rate limiter con contención](../benchmarks.md#rate-limiter-clock-first).

## Después de la 1.4.0

*Actualización, 21 de diciembre:* los [deadlines entre llamadas](../guides/deadlines.md), previstos al principio para la 1.5.0, también van en la 1.4.0, con un límite para la llamada entera, `@Timeout(total = "3s")`, el conteo de intentos por retry y un orden de políticas para `Pipeline`. Con un deadline, una llamada protegida hecha dentro de otra recibe solo el tiempo que queda: un retry no empieza un intento que no puede terminar a tiempo, y un timeout toma el menor entre su valor y el tiempo restante. Consulta el [changelog](../changelog.md#unreleased).

## Hasta el 1 de enero

Todo lo anterior está en `main`, documentado y probado en Java 21 y 25, en imágenes nativas de GraalVM, y en Spring Boot, Micronaut y Quarkus. Si alguna de estas funcionalidades es lo que estabas esperando, o algo en ella no encaja con tu aplicación, abre un [issue](https://github.com/fabiangftech/resilience4cata/issues) o una [discusión](https://github.com/fabiangftech/resilience4cata/discussions) en GitHub. Todavía hay tiempo de arreglarlo antes de la release. La lista completa está en el [changelog](../changelog.md#unreleased).
