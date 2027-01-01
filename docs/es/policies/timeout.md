# Timeout

`@Timeout` acota cuánto puede tardar una llamada: una llamada sincrónica se interrumpe, una asincrónica hace fallar su future.

<div class="r4c-facts">

| Anotación | Posición | Tipos de retorno | Valores por defecto |
|---|---|---|---|
| `@Timeout` | capa 6 de 7, dentro de AdaptiveLimit | sync, `CompletionStage`, `Mono`, `Flux` | 1 s por intento |

</div>

**Úsalo cuando** una dependencia puede colgarse, y que quien llama espere para siempre (ocupando un thread, una conexión, un slot de bulkhead) es peor que un error.

**No lo uses cuando** el código que llamas no se puede interrumpir y necesitas detenerlo: un timeout sincrónico *le pide* a la llamada que se detenga interrumpiendo su thread, no puede matarla (ver [más abajo](#sync-la-llamada-se-interrumpe)). Prefiere los timeouts propios del cliente (timeouts de conexión y de lectura de tu cliente HTTP o de tu driver JDBC) donde existan, y deja `@Timeout` como cota superior.

## Ejemplo mínimo

<!-- compare:start -->
<!-- snippet: timeout-minimal -->
```java
import dev.resilience4cata.annotation.Timeout;

public interface ReportApi {

    @Timeout("2s")
    String build(String reportId);
}
```
<!-- not-compiled: generated code, abridged -->
```java
public final class ReportApi$Resilient implements ReportApi {
    // …
    public ReportApi$Resilient(ReportApi delegate, dev.resilience4cata.ResilienceRegistry registry) {
        // …
        this.timeout0 = dev.resilience4cata.generated.Policies.timeout(registry, "dev.resilience4cata.examples.docs.timeout.ReportApi#build(java.lang.String)", "", "", r4c$b -> {
            r4c$b.timeout(java.time.Duration.ofNanos(2000000000L));
        }, false);
    }

    @Override
    public java.lang.String build(java.lang.String p0) {
        final dev.resilience4cata.generated.TimeoutPolicy r4c$timeout = this.timeout0;
        final dev.resilience4cata.generated.TimeoutPolicy.Scope r4c$scope = r4c$timeout.enter();
        final java.lang.String r4c$result;
        try {
            r4c$result = this.delegate.build(p0);
        } catch (java.lang.Throwable r4c$e) {
            r4c$timeout.failed(r4c$scope, r4c$e);
            throw r4c$e;
        }
        r4c$timeout.succeeded(r4c$scope);
        return r4c$result;
    }
}
```
<!-- compare:end -->

Abreviado: el archivo real usa nombres totalmente calificados.

## De lo simple a lo completo :id=simple-to-complete

Tres pasos, cada uno sobre el anterior: los valores por defecto, valores ajustados a un caso real, y la política junto a las que suelen acompañarla.

### 1. Los valores por defecto :id=step-defaults

Un health check de una dependencia debería responder rápido o no responder.

<!-- snippet: timeout-step-1 -->
```java
@Timeout
boolean ping();
```

Sin valor, el timeout es de un segundo. Un `ping` que tarda más se interrumpe y falla con `CallTimeoutException`, cuyo `timeout()` es un segundo.

### 2. Ajustado a un caso real :id=step-tuned

Una exportación tarda decenas de segundos, y cuánto es aceptable cambia entre entornos. Saca el número del código con una configuración con nombre:

<!-- snippet: timeout-step-2 -->
```java
@Timeout(config = "exports")   // the duration lives in the named config "exports"
String export(String exportId);
```

- **La duración viene de `exports`**, definida en el registry (`.timeout("exports", t -> t.timeout(Duration.ofSeconds(30)))`) o en la configuración externa (`configs.exports.timeout.value=30s`). Con 30 segundos, una exportación que tarda 20 responde, y una que tarda 40 falla con `CallTimeoutException`.
- **Todos los métodos con `config = "exports"`** parten de los mismos valores. Un timeout no tiene `name`, así que cada método sigue teniendo su propia política ([Atributos](#atributos)).

### 3. Con otras políticas :id=step-combined

Un reporte que una vez tardó más de dos segundos tardará lo mismo en el siguiente intento, mientras que una conexión cortada merece otro intento. Reintenta los errores de I/O, no el timeout, y responde al timeout con una promesa:

<!-- snippet: timeout-step-3 -->
```java
@Fallback(method = "renderLater")
@Retry(maxAttempts = 3, delay = "200ms", abortOn = CallTimeoutException.class)
@Timeout("2s")
String render(String reportId) throws IOException;

default String renderLater(String reportId, CallTimeoutException slow) {
    return "report " + reportId + " will be emailed when ready";
}
```

- **El timeout está dentro del retry**, así que cada intento tiene sus propios dos segundos.
- **`abortOn = CallTimeoutException.class`** termina los reintentos en el primer timeout, y responde el fallback. Un `IOException` se reintenta, hasta tres intentos.
- **El fallback recibe solo `CallTimeoutException`.** Un `IOException` que sigue ahí después de tres intentos llega al que llama.

Más stacks en [Combinar políticas](../guides/combining.md#timeout).

## Cómo se comporta

### Sync: la llamada se interrumpe

La llamada corre en el thread de quien llama, como si no hubiera timeout; no hay thread extra ni executor. Un único thread daemon compartido, el watchdog, revisa las llamadas en curso e **interrumpe** el thread de quien llama cuando su llamada pasa del timeout.

```mermaid
sequenceDiagram
    participant C as Thread de quien llama
    participant M as Tu método
    participant W as Watchdog
    C->>M: llamada (se anota el inicio)
    W-->>W: en cada tick: ¿alguna llamada pasó su timeout?
    W->>C: interrupt()
    alt el método reacciona a la interrupción
        M-->>C: lanza (InterruptedException, InterruptedIOException…)
    else el método la ignora
        M-->>C: termina más tarde, normalmente
    end
    C-->>C: limpia el flag de interrupción
    Note over C: lanza CallTimeoutException<br/>(causa: lo que lanzó el método, o ninguna)
```

- Lo que pasa después depende de tu código. Las llamadas bloqueantes que responden a interrupciones (`Thread.sleep`, `Object.wait`, `BlockingQueue.take`, `java.net.http.HttpClient.send`, la mayoría de la E/S en virtual threads, los canales interrumpibles de NIO) se detienen y lanzan una excepción; el timeout entonces lanza `CallTimeoutException` con esa excepción como causa.
- **El código que ignora las interrupciones primero corre hasta el final**: un bucle ocupado, la E/S bloqueante clásica de `java.net.Socket` en un platform thread, una librería que se traga la `InterruptedException`. La llamada sigue hasta que termina; recién entonces quien llama recibe `CallTimeoutException` (sin causa), y el resultado se descarta.
- La interrupción del watchdog se limpia antes de lanzar `CallTimeoutException`, así que nunca se filtra a trabajo posterior en ese thread. Una interrupción que el thread ya tenía antes de que venciera el plazo es del llamador, así que se conserva.
- **Interrumpir una E/S puede costar una conexión.** Un thread bloqueado en un canal interrumpible (`InterruptibleChannel`, o E/S de sockets en un virtual thread) ve ese canal cerrado por la interrupción, así que la conexión del pool que usaba se pierde y el pool tiene que abrir otra. Cuando eso importe, configura los timeouts propios del cliente más cortos que `@Timeout`.
- **Precisión.** Una llamada nunca se interrumpe antes de tiempo, y como mucho unos dos ticks del watchdog tarde. Un tick es un dieciseisavo del timeout más corto en uso, entre 1 ms y 50 ms: con solo `@Timeout("2s")`, como mucho unos 100 ms tarde. Cuando ya no quedan los timeouts que necesitaban un tick corto (su registry se descartó, su aplicación se recargó), vuelve a crecer en un segundo aproximadamente. En una máquina cuyas esperas duran más que un tick (unos 2 ms en los runners Windows de GitHub y 4 ms en sus máquinas virtuales macOS, para 0,75 ms pedidos), un tick cuenta como esa espera, así que un timeout llega tarde unas pocas de esas esperas. Eso requiere que el proceso tenga CPU: con un límite de CPU de contenedor (una cuota de cgroup, lo que fija un `limits.cpu` de Kubernetes), una JVM con throttling congela a la vez el watchdog y al llamador, y el interrupt llega cuando el proceso vuelve a ejecutarse.
- Una llamada que termina a tiempo no se toca. Las llamadas con timeout no leen ningún reloj: el watchdog mantiene un reloj aproximado para ellas.

> [!MEASURED]
> AWS Graviton3, JDK 25, servicios con 1500 llamadas por segundo y un `@Timeout` de 200 ms: sin límite, el interrupt más tardío llegó a los 221,6–225,1 ms. Con medio núcleo, los interrupts llegaron hasta 4,8 s tarde, todos en el primer minuto, mientras compilaba el JIT y el servicio tenía throttling en la mayoría de los periodos; ninguno pasó de 250 ms después. Ninguno llegó antes de tiempo. [Benchmarks: servicios con límite de CPU](../benchmarks.md#cpu-limit)

### Async: el future falla

Para un método que devuelve `CompletionStage<T>` o `CompletableFuture<T>`, no se interrumpe nada. Si el stage no se completó cuando pasa el timeout, el future que recibiste falla con `CallTimeoutException`, y el stage del método se cancela si es un `Future` (un `CompletableFuture` lo es). El plazo lo lleva un timer compartido y sin locks, nunca antes de tiempo y como mucho unos dos ticks tarde (su tick también vuelve a crecer cuando ya no quedan los timeouts cortos); el timeout se completa en un virtual thread nuevo, nunca en el del timer. Un stage que ya está completo cuando el método retorna no necesita timer.

<!-- snippet: timeout-async -->
```java
@Timeout("2s")
CompletableFuture<String> build(String reportId);
```

El timeout cubre el stage, no la llamada al método que lo devuelve: un método que se bloquea 5 s *antes* de devolver su stage no recibe timeout. La cancelación pasa por las políticas que están dentro del timeout, así que un bulkhead interno libera su slot de inmediato. Cancelar el future que recibiste cancela el plazo y el stage, sin `CallTimeoutException` ni evento ([cancelación](../guides/async.md#cancelación)). Ver [Métodos async](../guides/async.md).

### La excepción

`dev.resilience4cata.CallTimeoutException` es una `RuntimeException` con `id()` y `timeout()` (la `Duration` que se superó). No tiene stack trace; el mensaje nombra la instancia y el timeout.

## La llamada entera: `total` :id=total

*Desde 1.4.0.*

`value` acota un intento. `total` acota la llamada entera, con todos los intentos y las esperas entre ellos:

<!-- snippet: timeout-total -->
```java
import dev.resilience4cata.annotation.Backoff;
import dev.resilience4cata.annotation.Fallback;
import dev.resilience4cata.annotation.Jitter;
import dev.resilience4cata.annotation.Retry;
import dev.resilience4cata.annotation.Timeout;

public interface TotalQuoteClient {

    @Fallback(method = "lastKnownPrice")
    @Retry(maxAttempts = 3, delay = "150ms", backoff = Backoff.FIXED, jitter = Jitter.NONE)
    @Timeout(value = "200ms", total = "500ms")   // 200 ms per attempt, 500 ms for the whole call
    String quotePrice(String sku);

    default String lastKnownPrice(String sku, Throwable failure) {
        return "9.99";
    }
}
```

La llamada corre dentro de un [deadline](../guides/deadlines.md) de 500 ms, abierto dentro del fallback y fuera del retry. Contra un servicio que nunca responde, el intento 1 agota su timeout a los 200 ms, el intento 2 empieza a los 350 ms y recibe los 150 ms que quedan, y no empieza un intento 3: el retry abandona con `Reason.DEADLINE` a los 500 ms y responde el fallback (`TimeoutTotalEndToEndTest`). Sin `total`, la misma llamada tarda 900 ms.

- Las llamadas protegidas hechas dentro reciben solo lo que queda, y si el deadline de quien llama vence antes, se aplica ese.
- Una llamada cuyo deadline de quien llama ya pasó falla con `DeadlineExceededException` antes de ningún intento, y el fallback la ve.
- El fallback se ejecuta fuera del total, con el deadline de quien llama.
- Con `total` y sin `value`, cada intento también puede tardar hasta `total`.
- `Pipeline`: `.timeout(t -> t.timeout(Duration.ofMillis(200)).total(Duration.ofMillis(500)))` (`PipelineTotalEquivalenceTest`).
- No en un método `Mono` o `Flux` ([`R4C-ASY-005`](../errors.md#r4c-asy-005)).

## Atributos

| Atributo | Tipo | Por defecto | Clave de config | Significado |
|---|---|---|---|---|
| `value` | duración | `1s` | `defaults.timeout.value` | Tiempo máximo que puede tardar un intento. Mayor que 0. Con `total` y sin `value`, `total`. |
| `total` | duración | ninguno | `defaults.timeout.total` | Tiempo máximo que puede tardar la llamada entera, intentos y esperas incluidos: abre un [deadline](../guides/deadlines.md) (ver [arriba](#total)). Mayor que 0. *Desde 1.4.0.* |
| `config` | `String` | `default` | solo anotación | Configuración con nombre de la que partir. |
| `locked` | `boolean` | `false` | solo anotación | Conserva los valores fijados en la anotación: las claves `instances.<id>.*` no pueden cambiarlos. Ver [Bloquear una instancia](../guides/configuration.md#bloquear-una-instancia). |
| `enabled` | `boolean` | `true` | `defaults.timeout.enabled` | `false` deja pasar todas las llamadas; sin escribirlo, se hereda. |

`@Timeout` **no tiene `name`**: un timeout no guarda estado que valga la pena compartir, así que cada método anotado tiene su propia política, con el id `<tipo>#<método>(<tipos de parámetros>)`. En la configuración externa el atributo es `value` (`configs.slow.timeout.value=10s`, `instances."com.acme.ReportApi#build(java.lang.String)".timeout.value=5s`); en código el método del builder es `TimeoutConfig.Builder.timeout(Duration)`. Ver [Configuración](../guides/configuration.md).

`registry.timeout(id)` devuelve un [`TimeoutHandle`](../guides/observability.md#handles) con `id()`, `config()` y `snapshot()`, una vez envuelta la interfaz o construido el pipeline; un id desconocido lanza [`R4C-REG-009`](../errors.md#r4c-reg-009). `registry.snapshot().timeouts()` lista un `TimeoutSnapshot(id, config)` por método.

## Con otras políticas

El timeout es la capa 6 de 7: dentro de AdaptiveLimit, alrededor de Bulkhead.

- **Por intento.** Dentro de `@Retry`, cada intento tiene el timeout completo. Para acotar toda la operación, intentos y esperas incluidos, define [`total`](#total) (o `@Retry(maxDuration = …)`, que no corta un intento en curso).
- **Alrededor del retry.** `@PolicyOrder({TIMEOUT, RETRY})` saca el timeout fuera del retry: un solo plazo para todos los intentos y las esperas entre ellos. Con `@Timeout("1s")` y `@Retry(maxAttempts = 10, delay = "300ms")` sobre una operación que siempre falla, los intentos empiezan a los 0, 300 y 900 ms y la llamada falla con `CallTimeoutException` al segundo, con siete intentos sin usar (`PolicyOrderTest`). Ver [Cambiar el orden](README.md#changing-the-order).
- `CallTimeoutException` es una `Exception`: por defecto, un `@Retry` externo la reintenta y un `@CircuitBreaker` externo la registra como falla.
- El tiempo esperando un permiso del rate limiter no cuenta (el limiter está afuera); el tiempo esperando un slot del bulkhead sí (el bulkhead está adentro). Una espera del bulkhead interrumpida termina como `CallTimeoutException`.
- `@Fallback` ve `CallTimeoutException` como cualquier otra falla.

## Lo mismo con `Pipeline`

<!-- snippet: timeout-pipeline -->
```java
Pipeline<String> build = Pipeline.builder(registry, "reports", String.class)
        .timeout(t -> t.timeout(Duration.ofSeconds(2)))
        .build();

String report = build.execute(() -> backend.build("r-1"));
```

Aquí el id del timeout es el id del pipeline, `"reports"`. Ver [API Pipeline](../guides/pipeline.md).

## Eventos y snapshot

| Evento | Cuándo | Campos |
|---|---|---|
| `TimeoutEvent.TimedOut` | Una llamada pasó su timeout | `id`, `nanoTime`, `timeout` |

Las llamadas que terminan a tiempo no publican nada. Ver [Observabilidad](../guides/observability.md).

## Probarlo con `ManualClock`

<!-- snippet: timeout-testing -->
```java
ReportApi slow = id -> {
    try {
        clock.sleep(Duration.ofSeconds(5));          // a slow dependency, on the test's clock
    } catch (InterruptedException e) {
        throw new IllegalStateException("interrupted", e);   // how the timeout reaches the call
    }
    return "report " + id;
};
ReportApi reports = Resilient.of(ReportApi.class, slow, registry);

assertThatThrownBy(() -> reports.build("r-1"))
        .isInstanceOf(CallTimeoutException.class)
        .hasCauseInstanceOf(IllegalStateException.class);   // what the call threw once interrupted
assertThat(Thread.currentThread().isInterrupted()).isFalse(); // the interrupt is cleared
```

Con un [`ManualClock`](../guides/testing.md), los timeouts sync saltan exactamente cuando el reloj pasa el plazo, sin tick de holgura, y los timeouts async saltan en el thread que avanza el reloj. Un stub que simula una dependencia lenta con `clock.sleep(…)` se interrumpe como el código bloqueante real; un stub que llama a `clock.advance(…)` en su lugar se comporta como código que ignora la interrupción.

## Letra chica

- Un timeout sync es cooperativo: depende de las interrupciones. No puede detener código que las ignora, y no conviene usarlo para acotar trabajo de CPU que nunca revisa `Thread.interrupted()`.
- Si tu código captura `InterruptedException` y sigue como si nada, la llamada no se corta; restaura el flag (`Thread.currentThread().interrupt()`) o relanza.
- Una llamada que termina justo en el plazo, mientras el watchdog la está interrumpiendo, igual recibe `CallTimeoutException`: el resultado se decide una sola vez, y luego se limpia la interrupción.
- En un platform thread, una llamada bloqueada en E/S de socket clásica retiene el thread hasta el timeout propio del socket. Los virtual threads vuelven interrumpible la mayor parte de la E/S bloqueante.
- Dentro de un [deadline](../guides/deadlines.md), un timeout espera el menor entre su valor y el tiempo que queda, y una llamada que empieza sin tiempo falla al instante con `DeadlineExceededException`, sin llamar al método.
- Con `total`, el fallback deja de ser parte del retry, así que `FallbackContext.attempts()` de un handler es `1` haga lo que haga el retry; el evento `GaveUp` del retry sigue teniendo la cuenta. Un `total` puesto en configuración cambia el valor de un método cuyo `@Timeout` declara uno. Para un método cuya anotación no lo declara, crear la instancia falla con [`R4C-REG-011`](../errors.md#r4c-reg-011), también a través de una configuración con nombre que comparte con métodos que sí lo declaran; un `Pipeline` lo usa tal como está configurado.
- Errores relacionados: [`R4C-ATR-001`](../errors.md#r4c-atr-001) (sintaxis de duración), [`R4C-ATR-002`](../errors.md#r4c-atr-002) (`@Timeout("0")`), [`R4C-ATR-006`](../errors.md#r4c-atr-006) (`enabled`), [`R4C-REG-004`](../errors.md#r4c-reg-004) (`config` desconocida).

## Cuánto cuesta

> [!MEASURED]
> En AWS Graviton3 (`c7g.xlarge`, JDK 21), una llamada sync a través de `@Timeout` que termina a tiempo cuesta 22,2 ns con 1 thread y no asigna memoria (una corrida posterior midió 23,7 ns, una pregunta abierta); Resilience4j 2.4.0 no tiene timeout en el thread de quien llama, y su `TimeLimiter` con un executor tarda 8842 ns y 176 B. Una llamada async cuyo stage sigue pendiente cuesta 152 ns y 192 B, contra 598 ns y 240 B. [Benchmarks: cierre del MVP](../benchmarks.md#cierre-del-mvp-classifier-pipeline-eventos-testkit-2026-10-24-aws-graviton3), [corrida posterior](../benchmarks.md#clases-anotadas-genéricos-overrides-de-config-bulkhead-con-ticker-2026-10-24-aws-graviton3)

> [!MEASURED]
> Con un virtual thread nuevo por petición, cada llamada con timeout es la primera de su thread y registra el thread en el watchdog: unos 270 B más por thread, y con cuatro threads arrancando a la vez unos 0,8 µs sobre los 9,3 µs que tarda un virtual thread en arrancar y terminar. Las llamadas siguientes con timeout en el mismo thread no lo pagan. [Benchmarks: un timeout por virtual thread nuevo](../benchmarks.md#review-fixes)
