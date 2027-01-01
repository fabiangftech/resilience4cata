# Retry

`@Retry` vuelve a llamar al método cuando falla, y espera un poco más antes de cada nuevo intento.

<div class="r4c-facts">

| Anotación | Posición | Tipos de retorno | Valores por defecto |
|---|---|---|---|
| `@Retry` | capa 2 de 7, dentro de Fallback | sync, `CompletionStage`, `Mono`, `Flux` | 3 intentos, backoff exponencial de 200 ms ×2 hasta 10 s, jitter completo, reintenta `Exception` |

</div>

**Úsalo cuando** las fallas son transitorias y repetir la operación es seguro: una conexión caída, un `503`, una carrera perdida por un lock, una lectura o escritura idempotente.

**No lo uses cuando** la operación no es idempotente (cobrar dos veces una tarjeta es peor que fallar una vez), cuando la falla es permanente (un error de validación, un `404`) o cuando quien llama no puede permitirse la latencia extra. Reintentar contra una dependencia sobrecargada la empeora: pon un [circuit breaker](circuit-breaker.md) dentro del retry, para que un breaker abierto detenga los reintentos.

## Ejemplo mínimo

<!-- compare:start -->
<!-- snippet: retry-minimal -->
```java
import dev.resilience4cata.annotation.Retry;

public interface InventoryApi {

    @Retry(maxAttempts = 3, delay = "100ms")
    int stock(String sku);
}
```
<!-- not-compiled: generated code, abridged -->
```java
public final class InventoryApi$Resilient implements InventoryApi {
    // …
    public InventoryApi$Resilient(InventoryApi delegate, dev.resilience4cata.ResilienceRegistry registry) {
        // …
        this.retry0 = dev.resilience4cata.generated.Policies.retry(registry, "dev.resilience4cata.examples.docs.retry.InventoryApi#stock(java.lang.String)", "", "", r4c$b -> {
            r4c$b.maxAttempts(3);
            r4c$b.delay(java.time.Duration.ofNanos(100000000L));
        }, false);
    }

    @Override
    public int stock(java.lang.String p0) {
        final dev.resilience4cata.generated.RetryPolicy r4c$retry = this.retry0;
        final long r4c$start = r4c$retry.start();
        long r4c$attemptStart = r4c$start;
        int r4c$attempts = 0;
        while (true) {
            try {
                final int r4c$value = this.delegate.stock(p0);
                if (r4c$start != 0L) {
                    r4c$retry.onSuccess(r4c$attempts, r4c$start, r4c$attemptStart);
                }
                return r4c$value;
            } catch (java.lang.Throwable r4c$e) {
                final long r4c$delay = r4c$retry.onFailure(++r4c$attempts, r4c$e, r4c$start, r4c$attemptStart);
                if (r4c$delay < 0 || (r4c$attemptStart = r4c$retry.pause(r4c$delay, r4c$attempts, r4c$start)) == 0L) {
                    throw r4c$e;
                }
            }
        }
    }
}
```
<!-- compare:end -->

Abreviado: el archivo real usa nombres totalmente calificados. El tuyo está en `build/generated/sources/annotationProcessor/java/main` (Gradle) o `target/generated-sources/annotations` (Maven).

Envuelve una implementación una sola vez, al arrancar, y usa el envoltorio en todas partes:

<!-- snippet: retry-wrap -->
```java
ResilienceRegistry registry = ResilienceRegistry.builder().build();
InventoryApi inventory = Resilient.of(InventoryApi.class, backend, registry);

int units = inventory.stock("sku-1");   // up to 3 attempts
```

El método generado es un bucle simple alrededor de tu llamada. Mientras las llamadas tienen éxito no se asigna memoria ni se lee el reloj; la política solo se consulta después de una falla.

## De lo simple a lo completo :id=simple-to-complete

Tres pasos, cada uno sobre el anterior: los valores por defecto, valores ajustados a un caso real, y la política junto a las que se suelen combinar con ella.

### 1. Los valores por defecto :id=step-defaults

Una consulta de tipo de cambio que falla de vez en cuando porque el servicio de origen está ocupado.

<!-- snippet: retry-step-1 -->
```java
@Retry
String exchangeRate(String currency);
```

- Tres intentos, contando el primero: como mucho dos reintentos
- Esperas de hasta 200 ms, luego de hasta 400 ms: backoff exponencial ×2, y el jitter completo elige cada espera entre 0 y ese valor
- Se reintenta toda `Exception`. Un `Error` llega al que llama después de un intento

### 2. Ajustado a un caso real :id=step-tuned

Un servicio de etiquetas de envío detrás de una red inestable. Solo los errores de I/O merecen otro intento, un host desconocido no se va a resolver en el siguiente, y el que llama no puede esperar mucho.

<!-- snippet: retry-step-2 -->
```java
@Retry(name = "labels", maxAttempts = 6, delay = "250ms", maxDuration = "2s",
        retryOn = IOException.class, abortOn = UnknownHostException.class)
byte[] label(String parcelId) throws IOException;
```

- **`retryOn = IOException.class`**: una excepción que no es `IOException`, como un `IllegalStateException`, falla después de una llamada
- **`abortOn = UnknownHostException.class`**: también es un `IOException`, pero `abortOn` gana, así que falla después de una llamada
- **`maxDuration = "2s"`**: seis intentos como mucho, y ninguno empieza más de 2 s después del primero. Nunca corta un intento: eso le toca al timeout (paso 3)
- **`name = "labels"`**: el id de la instancia, así que las claves `instances.labels.retry.…` lo cambian sin recompilar

### 3. Con otras políticas :id=step-combined

Un servicio de tipos de cambio que a veces se cuelga, y a veces se cae por minutos.

<!-- snippet: retry-step-3 -->
```java
@Retry(name = "rates", maxAttempts = 3, delay = "100ms")
@CircuitBreaker(name = "rates", windowSize = 10, minimumCalls = 5)
@Timeout("800ms")
String rate(String currency);
```

- **El timeout es el más interno**, así que cada intento tiene sus propios 800 ms. Un cuelgue se convierte en `CallTimeoutException`, que el `retryOn` por defecto (`Exception`) reintenta
- **El circuit breaker va entre ellos**, así que registra cada intento, timeouts incluidos. Tras cinco fallas se abre: el siguiente intento recibe `CallNotPermittedException`, que un retry nunca reintenta, y la llamada termina al instante en vez de esperar su backoff. Las llamadas siguientes fallan al instante, sin llegar al servicio
- **Un nombre para los dos**: sus claves quedan juntas bajo `instances.rates`

Paso a paso, y con un fallback también: [Combinar políticas](../guides/combining.md#circuit-breaker).

## Cómo se comporta

```mermaid
flowchart TD
    attempt["Llamar al método"] --> threw{{"¿Lanzó una excepción?"}}
    threw -- no --> done["Devolver el resultado"]
    threw -- sí --> retryable{{"¿Reintentable?<br/>en retryOn, no en abortOn, no es un breaker abierto,<br/>quedan intentos, thread no interrumpido"}}
    retryable -- no --> fail["Relanzar la última falla<br/>(o ejecutar el fallback)"]
    retryable -- sí --> delay["Calcular la espera:<br/>backoff, tope maxDelay, luego jitter"]
    delay --> budget{{"¿maxDuration definido y<br/>transcurrido + espera > maxDuration?"}}
    budget -- sí --> fail
    budget -- no --> retryBudget{{"¿Hay presupuesto de reintentos<br/>y está agotado?"}}
    retryBudget -- sí --> fail
    retryBudget -- no --> sleep["Esperar"] --> attempt
    class done closed
    class fail open
```

- **Qué se reintenta.** Una excepción que es instancia de un tipo de `retryOn` (por defecto: `Exception`) y de ningún tipo de `abortOn` (por defecto: ninguno). `abortOn` gana sobre `retryOn`. Una `CallNotPermittedException` (un circuit breaker abierto) nunca se reintenta, digan lo que digan las listas. Todo lo demás se relanza enseguida, así que por defecto los `Error` (`OutOfMemoryError`, `AssertionError`, …) nunca se reintentan. Un método que termina normalmente nunca se reintenta, salvo que un [classifier](../guides/classifiers.md) diga que su resultado es una falla.
- **Conteo.** `maxAttempts` cuenta cada llamada, incluida la primera: `maxAttempts = 3` significa como máximo dos reintentos.
- **Esperas.** Antes del reintento *n* (después de *n* intentos fallidos), la espera base es `delay` con backoff `FIXED`, o `delay × multiplier^(n−1)` con tope en `maxDelay` con `EXPONENTIAL`. Luego el jitter la vuelve aleatoria: `FULL` elige una espera entre 0 y la espera base, `EQUAL` entre la mitad y el total, `NONE` la deja igual. Con los valores por defecto, las esperas base son 200 ms, 400 ms, 800 ms… hasta 10 s.
- **Presupuesto de tiempo.** Con `maxDuration`, el retry se rinde en lugar de esperar cuando el siguiente intento empezaría después del presupuesto (tiempo desde el primer intento + la siguiente espera > `maxDuration`). Nunca corta un intento en curso: para eso agrega [`@Timeout`](timeout.md), que se aplica por intento.
- **Cuando se rinde**, la última falla se relanza tal cual: las excepciones checked conservan su tipo y el stack trace es el del último intento. Con `@Fallback` en el mismo método, se ejecuta el fallback, una sola vez, con la cantidad de intentos hechos.
- **Interrupciones.** Un retry sync espera en el thread de quien llama. Si ese thread se interrumpe, el retry se detiene enseguida y relanza la última falla, con el flag de interrupción activado de nuevo. Una falla que es una `InterruptedException` tampoco se reintenta.
- **Desactivado** (`enabled = false`, o `defaults.retry.enabled=false`): un solo intento, como si no hubiera anotación.

## Atributos

| Atributo | Tipo | Por defecto | Clave de config | Significado |
|---|---|---|---|---|
| `maxAttempts` | `int` | `3` | `defaults.retry.maxAttempts` | Intentos en total, incluido el primero. Al menos 1. |
| `delay` | duración | `200ms` | `defaults.retry.delay` | Espera base antes del primer reintento. `"0"` reintenta enseguida. |
| `backoff` | `Backoff` | `EXPONENTIAL` | `defaults.retry.backoff` | `FIXED`: la misma espera cada vez. `EXPONENTIAL`: se multiplica por `multiplier` después de cada intento. |
| `multiplier` | `double` | `2.0` | `defaults.retry.multiplier` | Factor de crecimiento para `EXPONENTIAL`. Finito, al menos 1. |
| `maxDelay` | duración | `10s` | `defaults.retry.maxDelay` | Tope de una espera exponencial. No puede ser menor que `delay`, tampoco con `FIXED`. |
| `jitter` | `Jitter` | `FULL` | `defaults.retry.jitter` | `NONE`, `FULL` (de 0 a la espera) o `EQUAL` (la mitad de la espera más una mitad aleatoria). |
| `maxDuration` | duración | `0` (sin presupuesto) | `defaults.retry.maxDuration` | Presupuesto de tiempo para toda la operación, con intentos y esperas. |
| `retryOn` | `Class<? extends Throwable>[]` | `{Exception.class}` | `defaults.retry.retryOn` | Excepciones que se reintentan, subclases incluidas. |
| `abortOn` | `Class<? extends Throwable>[]` | `{}` | `defaults.retry.abortOn` | Excepciones que detienen los reintentos; gana sobre `retryOn` y sobre el classifier. Un breaker abierto los detiene esté en la lista o no. |
| `budgetPercent` | `double` | `0` (sin presupuesto) | `defaults.retry.budgetPercent` | [Presupuesto de reintentos](#presupuesto-de-reintentos): reintentos permitidos, en porcentaje de las llamadas de la instancia en la última `budgetWindow`. Finito, al menos 0; por encima de 0 activa el presupuesto. |
| `budgetMinRetriesPerSecond` | `int` | `10` | `defaults.retry.budgetMinRetriesPerSecond` | Presupuesto de reintentos: reintentos permitidos por segundo de `budgetWindow`, sea cual sea el tráfico, una vez que `budgetPercent` activa el presupuesto. Al menos 0. |
| `budgetWindow` | duración | `10s` | `defaults.retry.budgetWindow` | Presupuesto de reintentos: hasta dónde hacia atrás se cuentan llamadas y reintentos. De `1s` a `1h`. |
| `classifier` | `Class<?>` | ninguno | solo anotación | Un `Classifier<T>` que decide qué se reintenta, resultados incluidos. Reemplaza a `retryOn`. Ver [Classifiers](../guides/classifiers.md). |
| `onExhaustedResult` | `ExhaustedResult` | `RETURN` | solo anotación | Con un classifier: devolver el último resultado rechazado, o `THROW` para lanzar una `ResultRejectedException`. |
| `name` | `String` | una instancia por método | solo anotación | Id de la instancia; los métodos con el mismo `name` comparten una política de retry. |
| `config` | `String` | `default` | solo anotación | Configuración con nombre de la que partir. |
| `locked` | `boolean` | `false` | solo anotación | Conserva los valores fijados en la anotación: las claves `instances.<id>.*` no pueden cambiarlos. Ver [Bloquear una instancia](../guides/configuration.md#bloquear-una-instancia). |
| `enabled` | `boolean` | `true` | `defaults.retry.enabled` | `false` deja pasar todas las llamadas; sin escribirlo, se hereda. |

- Las duraciones son strings: `"250ms"`, `"2s"`, `"1m"`, `"PT2S"` o `"0"`. Se validan al compilar.
- Un atributo que no defines conserva el valor de la configuración con nombre y, si no, el de los valores por defecto. Cada clave existe también como `configs.<name>.retry.…` e `instances.<id>.retry.…`; ver [Configuración](../guides/configuration.md).
- En archivos properties, los enums no distinguen mayúsculas (`backoff=fixed`) y las listas de excepciones son nombres de clase separados por comas.

El mismo retry con listas de excepciones y presupuesto de tiempo:

<!-- snippet: retry-exceptions -->
```java
@Retry(maxAttempts = 5, delay = "500ms", maxDelay = "2s", maxDuration = "4s",
        retryOn = IOException.class, abortOn = FileNotFoundException.class)
byte[] download(String path) throws IOException;
```

Con `jitter = NONE`, un `download` que lanza `IOException` una y otra vez se llama a los 0 s, 0,5 s, 1,5 s y 3,5 s, y luego se rinde: un intento más tras una espera de 2 s empezaría después del presupuesto de 4 s. Una `FileNotFoundException` también es una `IOException`, pero `abortOn` gana, así que falla después de una llamada. Una `IllegalStateException` no está en `retryOn`, así que también falla después de una llamada.

Una lista que escribes en la anotación **reemplaza** a la lista por defecto, no se suma a ella.

Una llamada rechazada por un circuit breaker nunca se reintenta, digan lo que digan `abortOn`, `retryOn` o un classifier: ese aborto viene incorporado, no es una entrada de `abortOn`, así que una lista que escribas no puede quitarlo. Aquí `abortOn` solo lista `IllegalArgumentException`:

<!-- snippet: retry-open-breaker -->
```java
@Retry(maxAttempts = 5, delay = "1s", abortOn = IllegalArgumentException.class)
@CircuitBreaker(windowSize = 2, minimumCalls = 2, waitInOpen = "1m")
String report(String id);
```

Si `report` sigue fallando, los dos primeros intentos abren el breaker, el tercero recibe `CallNotPermittedException` y el retry se rinde ahí (`GaveUp` con `NOT_RETRYABLE`, tras 3 intentos) en lugar de esperar dos esperas más. Mientras el breaker siga abierto, cada llamada hace un intento y no espera nada.

## Compartir e ids de instancia

Sin `name`, cada método tiene su propia política de retry, con el id `<tipo>#<método>(<tipos de parámetros>)`, por ejemplo `dev.resilience4cata.examples.docs.retry.InventoryApi#stock(java.lang.String)`. Ese id es el que usas en los overrides `instances.<id>.retry.…` y el que reportan los eventos y los snapshots.

Sin [presupuesto de reintentos](#presupuesto-de-reintentos), un retry no guarda estado entre llamadas (el conteo de intentos vive en una variable local del método generado), así que compartirlo por `name` solo comparte su configuración. Con presupuesto, comparte también el presupuesto. Los métodos que comparten un `name` deben resolver la misma configuración, o envolverlos falla con [`R4C-REG-008`](../errors.md#r4c-reg-008).

`registry.retry(id)` devuelve un [`RetryHandle`](../guides/observability.md#handles) con `id()`, `config()` y `snapshot()`, una vez envuelta la interfaz o construido el pipeline; un id desconocido lanza [`R4C-REG-009`](../errors.md#r4c-reg-009). `registry.snapshot().retries()` lista cada uno como un `RetrySnapshot(id, config, budget)`, con su configuración resuelta y, si tiene presupuesto de reintentos, la ventana actual del presupuesto (`null` si no).

## Presupuesto de reintentos

`maxAttempts` limita los reintentos de una llamada. Un **presupuesto de reintentos** limita los reintentos de todas las llamadas de una instancia juntas, en proporción a su tráfico: los reintentos de la última `budgetWindow` no pueden superar

> `budgetMinRetriesPerSecond × budgetWindow en segundos + budgetPercent % de las llamadas de budgetWindow`

**Úsalo cuando** muchos llamadores comparten una dependencia que puede caerse. Sin presupuesto, cada llamador reintenta cada fallo: con `maxAttempts = 3` una caída triplica la carga sobre una dependencia que ya está fallando (una tormenta de reintentos). Con `budgetPercent = 20`, la aumenta como mucho un 20%. Mientras la dependencia está sana, los fallos son raros y el presupuesto nunca se alcanza. El diseño sigue el [`RetryBudget` de Finagle](https://twitter.github.io/finagle/guide/Clients.html#retries) (un porcentaje de las peticiones más una reserva por segundo sobre una ventana); [gRPC](https://github.com/grpc/proposal/blob/master/A6-client-retries.md) y [Envoy](https://www.envoyproxy.io/docs/envoy/latest/api-v3/config/cluster/v3/circuit_breaker.proto) tienen límites parecidos.

<!-- snippet: retry-budget -->
```java
@Retry(name = "catalog", maxAttempts = 3, delay = "100ms",
        budgetPercent = 20, budgetMinRetriesPerSecond = 1)
String product(String id);
```

Aquí, en cualquier intervalo de 10 s (la `budgetWindow` por defecto), el retry `catalog` permite 10 reintentos más uno por cada cinco llamadas, compartidos por todos los métodos con `name = "catalog"`. Una vez usados, un fallo no se reintenta: se relanza el último fallo (o se ejecuta el fallback) y se publica `GaveUp` con la razón `BUDGET_EXHAUSTED`. Todas las demás reglas se aplican antes, así que un fallo que no se reintentaría de todos modos no gasta presupuesto.

- **Apagado por defecto**: un `budgetPercent` mayor que 0 activa el presupuesto. Viene entonces con una reserva de 10 reintentos por segundo (`budgetMinRetriesPerSecond`, el valor por defecto del retry budget de Finagle), para que un método llamado pocas veces pueda reintentar igual. Poner la reserva en 0 deja solo el porcentaje: con `budgetPercent = 20` y sin reserva, un método llamado cuatro veces en la ventana no puede reintentar nada.
- **Qué cuenta**: llamadas, no intentos. Una llamada se cuenta cuando empieza, salga bien o no; un reintento se cuenta cuando se concede.
- **Compartir**: un presupuesto por instancia, así que da el mismo `name` (y los mismos atributos, como en toda instancia compartida) a los métodos que llaman a la misma dependencia. Sin `name`, cada método tiene su propio presupuesto.
- **Igual en todas partes**: métodos sync y async, métodos con classifier (un resultado rechazado que se reintentaría también gasta presupuesto) y [`Pipeline`](../guides/pipeline.md) (`.retry(r -> r.budgetPercent(20).budgetMinRetriesPerSecond(1))`).
- **La ventana** avanza de a una décima de `budgetWindow`, y solo los fallos la hacen avanzar, así que los éxitos no leen el reloj. Por eso no se conoce el momento de una llamada hecha mientras nada fallaba: se le asigna el del último fallo anterior. Tras un periodo tranquilo más largo que la ventana, esas llamadas ya expiraron, y el presupuesto vuelve a empezar desde su reserva más las llamadas que sigan: se equivoca hacia menos reintentos.
- **Snapshot**: `RetrySnapshot.budget()` es un `Budget(calls, retries, allowedRetries)` de la ventana actual.

Sobre un [`ManualClock`](../guides/testing.md), una dependencia caída muestra el límite con exactitud:

<!-- snippet: retry-budget-testing -->
```java
ManualClock clock = new ManualClock();
List<RetryEvent.GaveUp> gaveUp = new CopyOnWriteArrayList<>();
ResilienceRegistry registry = ResilienceTesting.registry(clock)
        .listen(RetryEvent.GaveUp.class, gaveUp::add)
        .build();
AtomicInteger attempts = new AtomicInteger();
CatalogApi catalog = Resilient.of(CatalogApi.class, id -> {
    attempts.incrementAndGet();
    throw new IllegalStateException("catalog down");
}, registry);

for (int i = 0; i < 100; i++) {
    assertThatThrownBy(() -> catalog.product("p-1")).isInstanceOf(IllegalStateException.class);
}

assertThat(attempts).hasValue(130);   // 100 calls + 10 (1/s over 10 s) + 20 (20% of 100), not 300
assertThat(gaveUp).filteredOn(e -> e.reason() == RetryEvent.Reason.BUDGET_EXHAUSTED).hasSize(95);
assertThat(registry.snapshot().retries().getFirst().budget())
        .isEqualTo(new RetrySnapshot.Budget(100, 30, 30));   // calls, retries, allowed retries
```

Las cinco primeras llamadas obtienen sus dos reintentos; desde la sexta, el presupuesto permite un reintento por cada cinco llamadas.

**Cuánto cuesta.** Sin presupuesto, nada cambia: el código generado es el mismo y `start()` lee un campo, como antes. Con presupuesto, cada llamada añade una lectura y una escritura simples sobre un contador repartido según un hash del id del thread, cada parte en su propia línea de caché, para que llamadores concurrentes no escriban en una línea compartida; no se lee el reloj ni se reserva memoria. La cuenta es aproximada a propósito: dos threads que comparten parte y compiten pueden perder una llamada, lo que solo hace el presupuesto más estricto. Un fallo que se reintentaría lee el reloj y suma las partes, y un reintento concedido añade un compare-and-set sobre el contador compartido de reintentos.

> [!MEASURED]
> AWS `c7g.xlarge` (Graviton3), 1 / 4 threads: una llamada con éxito cuesta 3,5 / 3,6 ns con presupuesto contra 1,3 / 1,3 ns sin él; una llamada reintentada una vez, 62 / 301 ns contra 6,9 / 7,1 ns. De [Presupuesto de reintentos, 0.3.0](../benchmarks.md#presupuesto-de-reintentos-030-2026-10-25-aws-graviton3).

## Con otras políticas

Retry es la segunda capa, dentro de Fallback y alrededor de todo lo demás (ver el [resumen](README.md)):

- Cada intento pasa de nuevo por el circuit breaker, el rate limiter, el timeout y el bulkhead. Cada intento lo registra el breaker y tiene su propio timeout.
- Un breaker abierto lanza `CallNotPermittedException`, que nunca se reintenta, diga lo que diga `abortOn`: el retry se detiene enseguida en lugar de esperar para nada (ver [arriba](#atributos)).
- Los rechazos de las políticas internas (`RateLimitExceededException`, `CallTimeoutException`, `BulkheadFullException`) son `Exception`, así que por defecto se reintentan, después de la espera del backoff. Agrégalos a `abortOn` si un rechazo debe fallar rápido.
- El slot del bulkhead solo se ocupa mientras corre un intento, no durante la espera entre intentos.
- Con `@Fallback`, el fallback se ejecuta una vez, después del último intento, y su `FallbackContext.attempts()` dice cuántos se hicieron.

## Async

Un método que devuelve `CompletionStage<T>` o `CompletableFuture<T>` obtiene la forma no bloqueante:

<!-- snippet: retry-async -->
```java
@Retry(maxAttempts = 3, delay = "100ms")
CompletableFuture<Integer> stock(String sku);
```

El primer intento corre en el thread de quien llama. Un stage fallido se reintenta después de la espera sin bloquear ningún thread: el siguiente intento arranca en un virtual thread nuevo. El future devuelto se completa con el primer resultado exitoso o falla con la última falla, desenvuelta de `CompletionException`. Cancelar el future devuelto cancela el intento en curso o el backoff pendiente, y no arranca más intentos ([cancelación](../guides/async.md#cancelación)). Ver [Métodos async](../guides/async.md).

## Lo mismo con `Pipeline`

Para código que no puedes anotar, la [API programática](../guides/pipeline.md) construye el mismo retry desde el registry:

<!-- snippet: retry-pipeline -->
```java
Pipeline<Integer> stock = Pipeline.builder(registry, "inventory", Integer.class)
        .retry(r -> r.maxAttempts(3).delay(Duration.ofMillis(100)))
        .build();

int units = stock.execute(() -> backend.stock("sku-1"));
```

El id del pipeline (`"inventory"`) es el id de la instancia. `retry()` usa los valores por defecto, `retry("name")` una configuración con nombre y `retry(r -> …)` overrides encima de ellos.

## Eventos y snapshot

| Evento | Cuándo | Campos |
|---|---|---|
| `RetryEvent.Retrying` | Un intento fallido se va a reintentar | `id`, `nanoTime`, `attempt`, `delay`, `failure` (`null` para un resultado rechazado) |
| `RetryEvent.GaveUp` | No quedan intentos | `id`, `nanoTime`, `attempts`, `reason`, `failure` |

`GaveUp.reason()` es `MAX_ATTEMPTS`, `MAX_DURATION`, `NOT_RETRYABLE` (no está en `retryOn`, está en `abortOn`, o es un breaker abierto), `INTERRUPTED`, `CLASSIFIER_FAILED` o `BUDGET_EXHAUSTED` (el [presupuesto de reintentos](#presupuesto-de-reintentos) está agotado). Las llamadas exitosas no publican nada. Los listeners se registran en el builder del registry; ver [Observabilidad](../guides/observability.md).

## Probarlo con `ManualClock`

El [testkit](../guides/testing.md) reemplaza el reloj y las esperas, así que un retry con esperas reales corre al instante y de forma determinista:

<!-- snippet: retry-testing -->
```java
ManualClock clock = new ManualClock();
ResilienceRegistry registry = ResilienceTesting.registry(clock)
        .retryDefaults(r -> r.jitter(RetryConfig.Jitter.NONE))   // exact delays in this test
        .build();
AtomicInteger calls = new AtomicInteger();
InventoryApi backend = sku -> {
    if (calls.incrementAndGet() <= 2) {
        throw new IllegalStateException("inventory down");
    }
    return 7;
};
InventoryApi inventory = Resilient.of(InventoryApi.class, backend, registry);

assertThat(inventory.stock("sku-1")).isEqualTo(7);   // returns at once, in real time
assertThat(calls).hasValue(3);
assertThat(clock.elapsed()).isEqualTo(Duration.ofMillis(300));   // 100 ms, then 200 ms
```

`ResilienceTesting.registry(clock)` también fija la semilla del generador aleatorio del jitter, así que incluso con jitter las esperas son las mismas en cada ejecución. Desactivar el jitter en los valores por defecto del test, como aquí, las vuelve exactas.

## Letra chica

- `maxDelay` no puede ser menor que `delay`, tampoco con backoff `FIXED`, donde por lo demás no se usa. `@Retry(delay = "20s", backoff = Backoff.FIXED)`, sin más, falla al envolver la interfaz ([`R4C-REG-003`](../errors.md#r4c-reg-003)), porque el `maxDelay` por defecto es 10 s: define también `maxDelay = "20s"`.
- `multiplier` se ignora con backoff `FIXED`.
- `maxDuration` decide antes de cada espera; no interrumpe un intento en curso. Combínalo con `@Timeout`.
- Con `Resilient.of` solo cuentan las anotaciones de la interfaz, y las llamadas que la implementación se hace a sí misma (`this.stock(…)`) no se reintentan. Con [clases anotadas](../guides/annotated-classes.md) sí.
- La forma sync bloquea el thread de quien llama durante las esperas (barato en un virtual thread). Usa la forma async para liberarlo.
- Dentro de un [deadline](../guides/deadlines.md), no empieza ningún intento si, pasada la espera, no quedaría tiempo: el retry abandona con el último fallo (`Reason.DEADLINE`).
- Errores relacionados: [`R4C-ATR-001`](../errors.md#r4c-atr-001) (sintaxis de duración), [`R4C-ATR-003`](../errors.md#r4c-atr-003) (`maxAttempts` menor que 1), [`R4C-ATR-004`](../errors.md#r4c-atr-004) (`multiplier`), [`R4C-ATR-007`](../errors.md#r4c-atr-007) (valores del presupuesto de reintentos), [`R4C-CLS-011`](../errors.md#r4c-cls-011) (`classifier` junto con `retryOn`), [`R4C-CLS-012`](../errors.md#r4c-cls-012) (`onExhaustedResult` sin classifier), [`R4C-REG-001`](../errors.md#r4c-reg-001)/[`R4C-REG-003`](../errors.md#r4c-reg-003) (combinación inválida), [`R4C-REG-004`](../errors.md#r4c-reg-004) (`config` desconocida), [`R4C-REG-008`](../errors.md#r4c-reg-008) (`name` compartido con otra configuración).

## Cuánto cuesta

> [!MEASURED]
> En AWS Graviton3 (`c7g.xlarge`, JDK 21), una llamada exitosa a través de `@Retry` cuesta 1,2 ns y no asigna memoria, contra 22,9 ns de Resilience4j 2.4.0; una llamada que falla una vez y tiene éxito en el reintento cuesta 6,5 ns, 0 B, contra 61,6 ns, 16 B (Resilience4j medido sin su `Thread.sleep(0)` incondicional). [Benchmarks: cierre del MVP](../benchmarks.md#cierre-del-mvp-classifier-pipeline-eventos-testkit-2026-10-24-aws-graviton3)
