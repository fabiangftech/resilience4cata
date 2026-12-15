# Bulkhead

`@Bulkhead` limita cuántas llamadas corren al mismo tiempo, para que una dependencia lenta no pueda quedarse con todos los threads, conexiones o slots de tu servicio.

<div class="r4c-facts">

| Anotación | Posición | Tipos de retorno | Valores por defecto |
|---|---|---|---|
| `@Bulkhead` | capa 7 de 7, la más interna, alrededor del método | sync, `CompletionStage`, `Mono`, `Flux` | 25 llamadas concurrentes, sin espera |

</div>

**Úsalo cuando** una dependencia tiene capacidad limitada (un pool de conexiones, una licencia, un renderizador que usa mucha CPU), o cuando quieres que la lentitud de una dependencia quede contenida en lugar de agotarlo todo.

**No lo uses cuando** el límite que necesitas es un *ritmo* (llamadas por segundo): eso es un [rate limiter](rate-limiter.md). Un bulkhead cuenta llamadas en curso, no llamadas por período.

## Ejemplo mínimo

<!-- compare:start -->
<!-- snippet: bulkhead-minimal -->
```java
import dev.resilience4cata.annotation.Bulkhead;

public interface ReportRenderer {

    @Bulkhead(maxConcurrent = 10)
    String render(String reportId);
}
```
<!-- not-compiled: generated code, abridged -->
```java
public final class ReportRenderer$Resilient implements ReportRenderer {
    // …
    public ReportRenderer$Resilient(ReportRenderer delegate, dev.resilience4cata.ResilienceRegistry registry) {
        // …
        this.bulkhead0 = dev.resilience4cata.generated.Policies.bulkhead(registry, "dev.resilience4cata.examples.docs.bulkhead.ReportRenderer#render(java.lang.String)", "", "", r4c$b -> {
            r4c$b.maxConcurrent(10);
        }, false);
    }

    @Override
    public java.lang.String render(java.lang.String p0) {
        final dev.resilience4cata.generated.BulkheadPolicy r4c$bulkhead = this.bulkhead0;
        if (!r4c$bulkhead.tryEnter()) {
            throw r4c$bulkhead.rejection();
        }
        try {
            return this.delegate.render(p0);
        } finally {
            r4c$bulkhead.exit();
        }
    }
}
```
<!-- compare:end -->

Abreviado: el archivo real usa nombres totalmente calificados.

## De lo simple a lo completo :id=simple-to-complete

Tres pasos, cada uno sobre el anterior: los valores por defecto, valores ajustados a un caso real, y la política junto con las que se suele combinar.

### 1. Los valores por defecto :id=step-defaults

Una exportación de reportes que nunca debería ocupar todos los hilos del servicio:

<!-- snippet: bulkhead-step-1 -->
```java
@Bulkhead
String export(String reportId);
```

Sin atributos, el método tiene su propio bulkhead de 25 lugares y sin espera: mientras corren 25 llamadas, la número 26 falla al instante con `BulkheadFullException`, y el método no se llama para ella.

### 2. Ajustado a un caso real :id=step-tuned

Dos consultas usan un mismo pool de 10 conexiones a la base de datos, y el que llama puede esperar un momento por una:

<!-- snippet: bulkhead-step-2 -->
```java
@Bulkhead(name = "orders-db", maxConcurrent = 10, maxWait = "100ms")
String find(String orderId);

@Bulkhead(name = "orders-db", maxConcurrent = 10, maxWait = "100ms")
List<String> byCustomer(String customerId);
```

- **Un `name`, un solo conjunto de lugares.** Los dos métodos toman lugares del bulkhead `orders-db`, así que juntos nunca corren más de 10 consultas.
- **`maxWait = "100ms"`.** Una llamada que encuentra el bulkhead lleno espera hasta 100 ms. Si se libera un lugar a tiempo, corre; si no, falla con `BulkheadFullException`.
- **Deja `maxConcurrent` igual o por debajo del tamaño del pool**, para que los que llaman esperen en el bulkhead, donde `maxWait` los acota, y no dentro del pool.

### 3. Con otras políticas :id=step-combined

Un servicio de exportación acepta 5 trabajos en curso, y un trabajo que se reintenta sigue siendo un trabajo:

<!-- snippet: bulkhead-step-3 -->
```java
@Bulkhead(name = "export-jobs", maxConcurrent = 5)
@Retry(maxAttempts = 3, delay = "1s")
@PolicyOrder({BULKHEAD, RETRY})   // one slot per job, held across its attempts
String submit(String reportId);
```

- **El bulkhead va alrededor del retry.** Por defecto está dentro: cuenta llamadas en vuelo, libera el lugar durante la espera del retry, y el retry reintenta un `BulkheadFullException`. Con `@PolicyOrder({BULKHEAD, RETRY})` retiene un lugar durante todo el trabajo, esperas entre intentos incluidas.
- **Un trabajo rechazado no se reintenta.** El bulkhead está fuera del retry, así que un trabajo que lo encuentra lleno falla al instante.

[Combinar políticas](../guides/combining.md#bulkhead) muestra un bulkhead con un timeout y un fallback, para una dependencia lenta.

## Cómo se comporta

```mermaid
flowchart TD
    call["Llega una llamada"] --> slot{{"¿Hay un slot libre?<br/>(corren menos de maxConcurrent)"}}
    slot -- sí --> run["Tomar el slot, ejecutar el método,<br/>devolver el slot"]
    slot -- no --> mode{{"¿maxWait > 0?"}}
    mode -- no --> reject["BulkheadFullException<br/>(el método no se llama)"]
    mode -- sí --> wait["Esperar un slot"]
    wait -- "se libera un slot a tiempo" --> run
    wait -- "pasa maxWait, o el thread se interrumpe" --> reject
    class run closed
    class reject open
    class wait half
```

- **Slots.** Una llamada toma un slot antes de correr y lo devuelve cuando retorna o lanza. Como máximo `maxConcurrent` llamadas tienen un slot al mismo tiempo.
- **Rechazo.** Con `maxWait = "0"` (por defecto), una llamada que encuentra el bulkhead lleno falla enseguida con `dev.resilience4cata.BulkheadFullException` (una `RuntimeException` con `id()`; una por bulkhead, sin stack trace). El método no se llama.
- **Espera, sync.** Con `maxWait` > 0, el thread que llama se bloquea hasta que haya un slot libre o pase `maxWait`. En un virtual thread, bloquearse es barato y no fija (pin) un carrier. Si el thread que espera se interrumpe, la llamada se rechaza y el flag de interrupción se activa de nuevo. La espera no es por orden de llegada: una llamada nueva puede tomar un slot liberado antes que una que espera.
- **Es un bulkhead de semáforo**: la llamada corre en el thread de quien llama. No hay bulkhead de pool de threads; con virtual threads rara vez hace falta.
- **Desactivado** (`enabled = false`): todas las llamadas pasan.

## Atributos

| Atributo | Tipo | Por defecto | Clave de config | Significado |
|---|---|---|---|---|
| `maxConcurrent` | `int` | `25` | `defaults.bulkhead.maxConcurrent` | Llamadas que pueden correr al mismo tiempo. Al menos 1. |
| `maxWait` | duración | `0` (rechazar enseguida) | `defaults.bulkhead.maxWait` | Cuánto puede esperar una llamada por un slot libre. |
| `name` | `String` | un bulkhead por método | solo anotación | Id de la instancia; los métodos con el mismo `name` comparten un bulkhead y sus slots. |
| `config` | `String` | `default` | solo anotación | Configuración con nombre de la que partir. |
| `locked` | `boolean` | `false` | solo anotación | Conserva los valores fijados en la anotación: las claves `instances.<id>.*` no pueden cambiarlos. Ver [Bloquear una instancia](../guides/configuration.md#bloquear-una-instancia). |
| `enabled` | `boolean` | `true` | `defaults.bulkhead.enabled` | `false` deja pasar todas las llamadas; sin escribirlo, se hereda. |

Los valores por defecto son los de Resilience4j. Las claves también existen bajo `configs.<name>.` e `instances.<id>.`; ver [Configuración](../guides/configuration.md).

Llamadas que pueden esperar un poco por un slot:

<!-- snippet: bulkhead-wait -->
```java
@Bulkhead(name = "thumbnails", maxConcurrent = 4, maxWait = "250ms")
byte[] thumbnail(String imageId);
```

## Compartir e ids de instancia

Sin `name`, cada método tiene su propio bulkhead, con el id `<tipo>#<método>(<tipos de parámetros>)`. Para proteger un recurso que usan varios métodos (un pool de conexiones detrás de todo un cliente), dales el mismo `name`: entonces comparten los mismos `maxConcurrent` slots. Deben resolver la misma configuración, o envolverlos falla con [`R4C-REG-008`](../errors.md#r4c-reg-008).

### Handle

`registry.bulkhead(id)` devuelve un `BulkheadHandle`:

<!-- snippet: bulkhead-handle -->
```java
BulkheadHandle bulkhead = registry.bulkhead("thumbnails");
int running = bulkhead.concurrentCalls();        // calls inside right now
int waiting = bulkhead.waitingCalls();           // calls waiting for a slot (0 when maxWait = 0)
BulkheadSnapshot snapshot = bulkhead.snapshot(); // instance, concurrentCalls, waitingCalls, maxConcurrent
```

| Método | Qué hace |
|---|---|
| `id()` | El `name`, o el id derivado |
| `config()` | La `BulkheadConfig` resuelta |
| `concurrentCalls()` | Llamadas que tienen un slot ahora mismo |
| `waitingCalls()` | Llamadas esperando un slot ahora mismo: llamadas async en cola por un slot liberado más threads sync bloqueados en el bulkhead. Siempre 0 cuando `maxWait` es 0. Una foto para monitoreo; puede estar desactualizada cuando la lees |
| `snapshot()` | Un `BulkheadSnapshot(id, concurrentCalls, waitingCalls, maxConcurrent)`, más `availableSlots()` |

El bulkhead existe una vez que su interfaz se envolvió o su pipeline se construyó; un id desconocido lanza [`R4C-REG-009`](../errors.md#r4c-reg-009). No hay `registry.bulkheads()`: lístalos con `registry.snapshot().bulkheads()`.

## Con otras políticas

El bulkhead es la capa más interna, justo alrededor de tu método:

- Un slot se ocupa solo mientras corre el método. Durante la espera de un `@Retry`, el slot queda libre para otras llamadas.
- `BulkheadFullException` es una `Exception`: por defecto un `@Retry` externo la reintenta después de su espera (agrégala a `abortOn` para fallar rápido) pero un `@CircuitBreaker` externo nunca la registra: un bulkhead lleno es la carga de esta aplicación, no una falla de la dependencia, así que no puede abrir el breaker.
- El tiempo esperando un slot cuenta para el `@Timeout`, que está afuera: una espera sync interrumpida por el timeout termina con `CallTimeoutException`.
- Las llamadas rechazadas ya tomaron un permiso del rate limiter, porque el rate limiter está afuera.

## Async

Para un método que devuelve `CompletionStage<T>` o `CompletableFuture<T>`, la llamada ocupa su slot hasta que su stage se completa, no solo hasta que el método retorna:

<!-- snippet: bulkhead-async -->
```java
@Bulkhead(name = "thumbnails-async", maxConcurrent = 2, maxWait = "1s")
CompletableFuture<byte[]> thumbnailAsync(String imageId);
```

Una llamada async nunca bloquea un thread mientras espera: un bulkhead lleno con `maxWait` > 0 pone la llamada en cola, y la que espera desde hace más tiempo recibe directamente el siguiente slot liberado y arranca en un virtual thread nuevo. Si antes pasa `maxWait`, su future falla con `BulkheadFullException`. Sin `maxWait`, un bulkhead lleno devuelve enseguida un future fallido. Las llamadas sync y async a un bulkhead compartido usan los mismos slots. Cancelar el future devuelto cancela el stage y libera el slot de inmediato (cuando el stage es un `Future`); una llamada todavía en cola sale de la cola y nunca arranca ([cancelación](../guides/async.md#cancelación)). Ver [Métodos async](../guides/async.md).

## Lo mismo con `Pipeline`

<!-- snippet: bulkhead-pipeline -->
```java
Pipeline<String> render = Pipeline.builder(registry, "renderer", String.class)
        .bulkhead(b -> b.maxConcurrent(10))
        .build();

String report = render.execute(() -> backend.render("r-1"));
```

El id `"renderer"` es el id de instancia: `registry.bulkhead("renderer")` lo devuelve. Ver [API Pipeline](../guides/pipeline.md).

## Eventos y snapshot

| Evento | Cuándo | Campos |
|---|---|---|
| `BulkheadEvent.Rejected` | Se rechazó una llamada (lleno sin espera, pasó `maxWait`, o una espera interrumpida) | `id`, `nanoTime`, `maxConcurrent` |

Las llamadas admitidas no publican nada. Ver [Observabilidad](../guides/observability.md).

## Probarlo con `ManualClock`

Los stages pendientes ocupan sus slots, lo que hace fácil llenar un bulkhead async en un test:

<!-- snippet: bulkhead-testing -->
```java
ThumbnailService thumbnails = Resilient.of(ThumbnailService.class, backend, registry);
BulkheadHandle bulkhead = registry.bulkhead("thumbnails-async");

CompletableFuture<byte[]> a = thumbnails.thumbnailAsync("a");   // pending: holds a slot
CompletableFuture<byte[]> b = thumbnails.thumbnailAsync("b");   // pending: holds the other
CompletableFuture<byte[]> c = thumbnails.thumbnailAsync("c");   // full: waits up to 1 s
assertThat(bulkhead.concurrentCalls()).isEqualTo(2);
assertThat(bulkhead.waitingCalls()).isEqualTo(1);

clock.advance(Duration.ofSeconds(1));                          // nothing was released in time
assertThat(c).failsWithin(Duration.ofSeconds(5))
        .withThrowableThat().withCauseInstanceOf(BulkheadFullException.class);
```

Con un [`ManualClock`](../guides/testing.md), `maxWait` se mide en ese reloj, tanto para esperas async como sync: una llamada sync bloqueada obtiene un slot apenas se libera uno y se rechaza cuando el reloj pasa `maxWait`, sin importar cuánto tarde eso en tiempo real. Espera todo lo que el reloj no avance.

## Letra chica

- El límite es por JVM y por registry.
- `waitingCalls()` es solo para monitoreo; no tomes decisiones con él en el camino de la llamada.
- Cuando llamadas sync y async esperan en el mismo bulkhead, los slots liberados se alternan entre la llamada async más antigua y los threads bloqueados, de forma aproximada.
- Dentro de un [deadline](../guides/deadlines.md), una llamada espera un slot como mucho el tiempo que queda, y se rechaza al instante si no queda nada.
- Errores relacionados: [`R4C-ATR-001`](../errors.md#r4c-atr-001) (sintaxis de duración), [`R4C-ATR-003`](../errors.md#r4c-atr-003) (`maxConcurrent` menor que 1), [`R4C-ATR-006`](../errors.md#r4c-atr-006) (`enabled`), [`R4C-REG-004`](../errors.md#r4c-reg-004) (`config` desconocida), [`R4C-REG-008`](../errors.md#r4c-reg-008) (`name` compartido con otra configuración), [`R4C-REG-009`](../errors.md#r4c-reg-009) (id desconocido).

## Cuánto cuesta

> [!MEASURED]
> En AWS Graviton3 (`c7g.xlarge`, JDK 21), una llamada a través de un bulkhead con un slot libre cuesta 20,5 ns con 1 thread, un empate con Resilience4j 2.4.0 (20,4 ns), y 264 ns con 4 threads compartiéndolo, contra 432 ns; ninguno asigna memoria. Una llamada rechazada cuesta 2,3 ns y 0 B, contra 139 ns y 416 B. [Benchmarks: cierre del MVP](../benchmarks.md#cierre-del-mvp-classifier-pipeline-eventos-testkit-2026-10-24-aws-graviton3)
