# Circuit breaker

`@CircuitBreaker` deja de llamar a una dependencia que falla una y otra vez, y más tarde deja pasar unas pocas llamadas de prueba para ver si se recuperó.

<div class="r4c-facts">

| Anotación | Posición | Tipos de retorno | Valores por defecto |
|---|---|---|---|
| `@CircuitBreaker` | capa 3 de 7, dentro de Retry | sync, `CompletionStage`, `Mono`, `Flux` | ventana de 100 llamadas, abre con 50% de fallas tras 100 llamadas, 60 s abierto, 10 pruebas, detección de llamadas lentas desactivada |

</div>

**Úsalo cuando** una dependencia puede estar caída o sobrecargada un buen rato, y fallar rápido es mejor que acumular llamadas, threads y reintentos esperándola.

**No lo uses cuando** las fallas son independientes entre sí (una entrada mala no predice la siguiente llamada), o cuando no hay nada útil que hacer mientras está abierto. Un breaker sobre llamadas poco frecuentes (unas pocas por hora) nunca ve suficientes llamadas para decidir; baja `minimumCalls` o usa una [ventana por tiempo](#atributos).

## Ejemplo mínimo

<!-- compare:start -->
<!-- snippet: circuit-breaker-minimal -->
```java
import dev.resilience4cata.annotation.CircuitBreaker;

public interface PaymentGateway {

    @CircuitBreaker(name = "payments", windowSize = 10, minimumCalls = 10, failureRateThreshold = 50,
            waitInOpen = "30s", halfOpenCalls = 2)
    String charge(String orderId);
}
```
<!-- not-compiled: generated code, abridged -->
```java
public final class PaymentGateway$Resilient implements PaymentGateway {
    // …
    public PaymentGateway$Resilient(PaymentGateway delegate, dev.resilience4cata.ResilienceRegistry registry) {
        // …
        this.circuitBreaker0 = dev.resilience4cata.generated.Policies.circuitBreaker(registry, "dev.resilience4cata.examples.docs.circuitbreaker.PaymentGateway#charge(java.lang.String)", "payments", "", r4c$b -> {
            r4c$b.windowSize(10);
            r4c$b.minimumCalls(10);
            r4c$b.failureRateThreshold(50.0);
            r4c$b.waitInOpen(java.time.Duration.ofNanos(30000000000L));
            r4c$b.halfOpenCalls(2);
        }, false);
    }

    @Override
    public java.lang.String charge(java.lang.String p0) {
        final dev.resilience4cata.generated.CircuitBreakerPolicy r4c$cb = this.circuitBreaker0;
        final long r4c$token = r4c$cb.acquire();
        if (r4c$token < 0) {
            throw r4c$cb.rejection();
        }
        final long r4c$started = r4c$cb.startTimer();
        try {
            final java.lang.String r4c$result = this.delegate.charge(p0);
            r4c$cb.onSuccess(r4c$token, r4c$started);
            return r4c$result;
        } catch (java.lang.Throwable r4c$e) {
            r4c$cb.onFailure(r4c$token, r4c$started, r4c$e);
            throw r4c$e;
        }
    }
}
```
<!-- compare:end -->

Abreviado: el archivo real usa nombres totalmente calificados.

Este breaker mira las últimas 10 llamadas. Una vez que vio 10, abre cuando el 50% o más de ellas fallaron, rechaza todas las llamadas durante 30 s y luego deja pasar 2 llamadas de prueba: si falla menos del 50% de ellas se cierra; si no, vuelve a abrir.

## De lo simple a lo completo :id=simple-to-complete

Tres pasos, cada uno sobre el anterior: los valores por defecto, valores ajustados a un caso real, y la política junto a las que suelen acompañarla.

### 1. Los valores por defecto :id=step-defaults

Un servicio de perfiles se llama en cada página vista. Para empezar basta la anotación sola:

<!-- snippet: circuit-breaker-step-1 -->
```java
@CircuitBreaker
String profile(String userId);
```

- **Su propio breaker.** Sin `name`, cada método tiene un breaker propio.
- **Las últimas 100 llamadas**, y necesita las 100 antes de juzgar: 99 fallas seguidas lo dejan cerrado.
- **Se abre con 50% de fallas**, rechaza todas las llamadas por 60 s y luego deja pasar 10 llamadas de prueba: si salen bien, se cierra.

### 2. Ajustado a un caso real :id=step-tuned

Un servicio de recomendaciones recibe pocas llamadas por segundo, a veces se pone lento antes de fallar, y responde `IllegalArgumentException` para un usuario desconocido, lo que no dice nada de su salud:

<!-- snippet: circuit-breaker-step-2 -->
```java
@CircuitBreaker(name = "recommendations", windowSize = 20, minimumCalls = 10, failureRateThreshold = 50,
        slowCallDuration = "2s", slowCallRateThreshold = 80, waitInOpen = "15s",
        ignoreOn = IllegalArgumentException.class)
List<String> recommendations(String userId);
```

- **Juzga antes.** Las últimas 20 llamadas, desde la 10.ª: 5 fallas de 10 lo abren.
- **Las llamadas lentas cuentan.** Cuando el 80% de las llamadas tarda 2 s o más también se abre, aunque todas hayan respondido.
- **La entrada inválida se ignora.** Un `IllegalArgumentException` no cuenta ni como falla ni como éxito.
- **Una pausa más corta.** Queda abierto 15 s antes de probar. El `name` le da un id corto para la [configuración](../guides/configuration.md) y las métricas.

### 3. Con otras políticas :id=step-combined

Un servicio de precios que a veces se cuelga recibe un timeout dentro del breaker y un retry fuera:

<!-- snippet: circuit-breaker-step-3 -->
```java
@Retry(maxAttempts = 2, delay = "100ms")
@CircuitBreaker(name = "pricing", windowSize = 20, minimumCalls = 10, waitInOpen = "30s")
@Timeout("800ms")
long price(String sku);
```

- **Un timeout es una falla.** El timeout está dentro del breaker, así que cada intento que se cuelga más de 800 ms se registra como una.
- **Cuenta cada intento.** El retry está fuera, así que el breaker registra cada intento, no cada llamada.
- **Un breaker abierto detiene el retry.** Cuando un intento abre el breaker, el siguiente se rechaza con `CallNotPermittedException`, que un retry nunca reintenta: la llamada termina al instante en vez de esperar para nada.

Agrega un fallback para una respuesta degradada ([Con un fallback](#with-a-fallback)), y mira [Combinar políticas](../guides/combining.md#circuit-breaker) para el mismo stack armado paso a paso.

## Cómo se comporta

<figure class="r4c-states" role="img" aria-label="CLOSED → OPEN: tasa de fallas o de llamadas lentas ≥ umbral (después de minimumCalls); OPEN → HALF_OPEN: primera llamada después de waitInOpen; HALF_OPEN → CLOSED: pruebas terminadas, tasas bajo los umbrales; HALF_OPEN → OPEN: pruebas terminadas, tasa ≥ umbral, o pasó maxWaitInHalfOpen; desde cualquier estado: forceOpen() → FORCED_OPEN, disable() → DISABLED; reset() → CLOSED">
<div class="cb-main">
<div class="cb-loop cb-loop--up"><span>pruebas terminadas, tasa ≥ umbral,<br>o pasó maxWaitInHalfOpen</span></div>
<div class="cb-state cb-closed"><i></i><b>CLOSED</b></div>
<div class="cb-edge"><span>tasa de fallas o de llamadas lentas ≥ umbral<br>(después de minimumCalls)</span></div>
<div class="cb-state cb-open"><i></i><b>OPEN</b></div>
<div class="cb-edge"><span>primera llamada después de waitInOpen</span></div>
<div class="cb-state cb-half"><i></i><b>HALF_OPEN</b></div>
<div class="cb-loop cb-loop--down"><span>pruebas terminadas,<br>tasas bajo los umbrales</span></div>
</div>
<div class="cb-manual">
<div class="cb-state cb-forced"><i></i><b>FORCED_OPEN</b><small><code>forceOpen()</code> desde cualquier estado</small></div>
<div class="cb-state cb-disabled"><i></i><b>DISABLED</b><small><code>disable()</code> desde cualquier estado</small></div>
<p class="cb-reset"><code>reset()</code> → CLOSED</p>
</div>
</figure>

- **Cerrado.** Las llamadas pasan y sus resultados entran en una ventana deslizante. Con `COUNT` (por defecto) la ventana guarda las últimas `windowSize` llamadas; con `TIME` guarda las llamadas del último `windowDuration`, en buckets de un segundo.
- **Qué cuenta como falla.** Un throwable que es instancia de un tipo de `recordOn` (por defecto: `Throwable`, así que también los `Error`, como en Resilience4j) y de ningún tipo de `ignoreOn`. `ignoreOn` gana: esas llamadas no cuentan para ningún lado. Cualquier otro throwable cuenta como **éxito**: con `recordOn = IOException.class`, una `IllegalArgumentException` no abre el breaker. Un rechazo de un límite local (`BulkheadFullException`, `RateLimitExceededException`, `AdaptiveLimitFullException`) nunca se registra, digan lo que digan `recordOn`, `ignoreOn` o un clasificador (ver [Con otras políticas](#con-otras-políticas)). Con la detección de llamadas lentas activa (`slowCallDuration` > 0), una llamada que tarda `slowCallDuration` o más también cuenta como lenta, haya tenido éxito o no.
- **Apertura.** Las tasas se evalúan una vez que la ventana tiene `minimumCalls` llamadas (en una ventana por conteo, `minimumCalls` tiene tope en `windowSize`). El breaker abre cuando la tasa de fallas llega a `failureRateThreshold` o la supera, o la tasa de llamadas lentas llega a `slowCallRateThreshold` o la supera.
- **Abierto.** Toda llamada se rechaza enseguida con `CallNotPermittedException`, sin llegar al método. El breaker no se mueve solo: la primera llamada que llega después de `waitInOpen` lo pasa a half-open y se convierte en prueba. Con [`autoHalfOpen`](#auto-half-open) pasa cuando termina `waitInOpen`, sin ninguna llamada. Cada vez que se vuelve a abrir desde half-open, la espera puede crecer: con `waitInOpenMultiplier = 2` y `maxWaitInOpen = "5m"`, `waitInOpen = "10s"` da 10 s, 20 s, 40 s… hasta 5 min, y otra vez 10 s cuando se cerró.
- **Half-open.** Se dejan pasar `halfOpenCalls` llamadas de prueba; las demás se rechazan hasta que las pruebas terminan. Cuando termina la última prueba, se aplican los mismos umbrales a las pruebas: por debajo, el breaker se cierra con una ventana vacía; si no, vuelve a abrir. Si `maxWaitInHalfOpen` está definido y las pruebas no terminaron todas en ese tiempo, la siguiente llamada lo vuelve a abrir. Una prueba ignorada (una excepción de `ignoreOn`, o `IGNORE` de un classifier) devuelve su permiso.
- **Forzado abierto y desactivado** se ponen a mano, con el [handle](#handle): `forceOpen()` rechaza todo, `disable()` deja pasar todo y no registra nada, ambos hasta `reset()`. `enabled = false` arranca el breaker en `DISABLED`, y `reset()` entonces vuelve a `DISABLED`.
- El resultado de una llamada se descarta si el breaker cambió de estado mientras corría, así que una llamada lenta que empezó con el breaker cerrado no puede decidir una prueba de half-open.

El rechazo, `dev.resilience4cata.CallNotPermittedException`, es una `RuntimeException` con `id()`. Se crea una vez por breaker y no tiene stack trace, así que un rechazo no cuesta nada; su mensaje nombra al breaker.

### Half-open automático :id=auto-half-open

*Desde 1.4.0.*

Sin llamadas, un breaker abierto sigue diciendo `OPEN` en su snapshot, sus health checks y sus métricas mucho después de que pasó `waitInOpen`. `autoHalfOpen` lo pasa a half-open cuando termina la espera, como `automaticTransitionFromOpenToHalfOpenEnabled` de Resilience4j. Es una clave de configuración, apagada por defecto, también en el builder (`CircuitBreakerConfig.builder().autoHalfOpen(true)`):

```properties
instances.payments.circuitBreaker.autoHalfOpen=true
```

- **Una tarea por apertura,** en el temporizador de demoras de la librería, nunca una por llamada. Guarda el breaker con una referencia débil: un breaker que se descarta mientras está abierto se recolecta, y su tarea entonces no hace nada.
- **Una llamada y la tarea nunca lo mueven las dos:** hacen el mismo compare-and-set, y la que pierde encuentra el breaker en half-open. Una tarea cuya apertura ya terminó (el breaker se reinició, se forzó abierto o se volvió a abrir) no hace nada.
- **Las pruebas empiezan con la primera llamada.** El breaker espera en half-open mientras no llegue ninguna llamada, y `maxWaitInHalfOpen` cuenta desde la primera prueba, igual que sin `autoHalfOpen`.
- **Los listeners** ven `OPEN → HALF_OPEN` en el hilo de la tarea: un hilo virtual nuevo, o el hilo que avanza un `ManualClock` más allá de la espera.

## Atributos

| Atributo | Tipo | Por defecto | Clave de config | Significado |
|---|---|---|---|---|
| `windowType` | `WindowType` | `COUNT` | `defaults.circuitBreaker.windowType` | `COUNT`: las últimas `windowSize` llamadas. `TIME`: las llamadas del último `windowDuration`. |
| `windowSize` | `int` | `100` | `defaults.circuitBreaker.windowSize` | Llamadas de una ventana `COUNT`. Al menos 1. |
| `windowDuration` | duración | `60s` | `defaults.circuitBreaker.windowDuration` | Duración de una ventana `TIME`, en segundos enteros (al menos `1s`). |
| `minimumCalls` | `int` | `100` | `defaults.circuitBreaker.minimumCalls` | Llamadas necesarias antes de evaluar las tasas. Al menos 1. |
| `failureRateThreshold` | `double` | `50` | `defaults.circuitBreaker.failureRateThreshold` | Tasa de fallas, en porcentaje (0 < x ≤ 100), que abre el breaker. |
| `slowCallRateThreshold` | `double` | `100` | `defaults.circuitBreaker.slowCallRateThreshold` | Tasa de llamadas lentas, en porcentaje (0 < x ≤ 100), que abre el breaker. |
| `slowCallDuration` | duración | `0` (desactivado) | `defaults.circuitBreaker.slowCallDuration` | Duración a partir de la cual una llamada es lenta. `0` desactiva la detección: las llamadas no se cronometran. |
| `waitInOpen` | duración | `60s` | `defaults.circuitBreaker.waitInOpen` | Cuánto tiempo queda abierto antes de que la siguiente llamada pueda probar. |
| `halfOpenCalls` | `int` | `10` | `defaults.circuitBreaker.halfOpenCalls` | Llamadas de prueba permitidas en half-open. Al menos 1. |
| `maxWaitInHalfOpen` | duración | `0` (sin límite) | `defaults.circuitBreaker.maxWaitInHalfOpen` | Tiempo máximo en half-open antes de volver a abrir si las pruebas no terminaron. |
| `waitInOpenMultiplier` | `double` | `1` (fija) | `defaults.circuitBreaker.waitInOpenMultiplier` | Cada vez que el breaker se vuelve a abrir desde half-open, espera la espera anterior por este valor, hasta `maxWaitInOpen`; vuelve a `waitInOpen` cuando se cierra. Finito, al menos 1. *Desde 1.4.0.* |
| `maxWaitInOpen` | duración | `0` (sin límite) | `defaults.circuitBreaker.maxWaitInOpen` | La espera más larga que puede alcanzar `waitInOpenMultiplier`. No más corta que `waitInOpen`; conviene fijarla cuando el multiplicador es mayor que 1. *Desde 1.4.0.* |
| `recordOn` | `Class<? extends Throwable>[]` | `{Throwable.class}` | `defaults.circuitBreaker.recordOn` | Excepciones registradas como fallas. Los demás throwables cuentan como éxitos. Los rechazos locales nunca se registran. |
| `ignoreOn` | `Class<? extends Throwable>[]` | `{}` | `defaults.circuitBreaker.ignoreOn` | Excepciones que no cuentan para ningún lado; gana sobre `recordOn` y sobre el classifier. |
| `classifier` | `Class<?>` | ninguno | solo anotación | Un `Classifier<T>` que registra resultados y excepciones según diga. Reemplaza a `recordOn`. Ver [Classifiers](../guides/classifiers.md). |
| `name` | `String` | un breaker por método | solo anotación | Id de la instancia; los métodos con el mismo `name` comparten un breaker. |
| `config` | `String` | `default` | solo anotación | Configuración con nombre de la que partir. |
| `locked` | `boolean` | `false` | solo anotación | Conserva los valores fijados en la anotación: las claves `instances.<id>.*` no pueden cambiarlos. Ver [Bloquear una instancia](../guides/configuration.md#bloquear-una-instancia). |
| `enabled` | `boolean` | `true` | `defaults.circuitBreaker.enabled` | `false` deja pasar todas las llamadas (arranca en `DISABLED`); sin escribirlo, se hereda. |

Los valores por defecto son los de Resilience4j, salvo que la detección de llamadas lentas está desactivada. Las claves de config también aceptan kebab-case (`circuit-breaker.wait-in-open`) y existen bajo `configs.<name>.` e `instances.<id>.`; ver [Configuración](../guides/configuration.md). `autoHalfOpen` es una clave de configuración, no un atributo: ver [Half-open automático](#auto-half-open).

Un breaker que mira el último minuto, trata como lentas las llamadas de 2 s o más e ignora las entradas inválidas:

<!-- snippet: circuit-breaker-tuned -->
```java
@CircuitBreaker(windowType = WindowType.TIME, windowDuration = "60s", minimumCalls = 5,
        slowCallDuration = "2s", slowCallRateThreshold = 80,
        ignoreOn = IllegalArgumentException.class)
long balance(String account);
```

Abre una vez que vio 5 llamadas en los últimos 60 s y el 80% o más fueron lentas (o el 50% o más fallaron). Una `IllegalArgumentException` es culpa de quien llama, no de la dependencia, así que no se registra en absoluto.

## Compartir e ids de instancia

Un breaker tiene estado, así que compartirlo importa. Sin `name`, cada método tiene su propio breaker, con el id `<tipo>#<método>(<tipos de parámetros>)`. Con el mismo `name` en varios métodos (o en varias interfaces envueltas con el mismo registry), comparten un breaker: las fallas de un método lo abren para todos. Deben resolver la misma configuración, o envolverlos falla con [`R4C-REG-008`](../errors.md#r4c-reg-008). Un [`Pipeline`](#lo-mismo-con-pipeline) cuyo id es igual al `name` también lo comparte.

### Handle

`registry.circuitBreaker(id)` devuelve un `CircuitBreakerHandle` para inspeccionar el breaker y forzar su estado, en operación y en tests:

<!-- snippet: circuit-breaker-handle -->
```java
CircuitBreakerHandle breaker = registry.circuitBreaker("payments");
CircuitBreakerSnapshot snapshot = breaker.snapshot();
System.out.printf("%s is %s, %d calls, failure rate %.0f%%%n",
        snapshot.id(), snapshot.state(), snapshot.bufferedCalls(), snapshot.failureRate());

breaker.forceOpen();   // maintenance window: every call is rejected
breaker.disable();     // or let every call through, recording nothing
breaker.reset();       // back to CLOSED with an empty window
```

| Método | Qué hace |
|---|---|
| `id()` | El `name`, o el id derivado |
| `state()` | `CLOSED`, `OPEN`, `HALF_OPEN`, `FORCED_OPEN` o `DISABLED` |
| `config()` | La `CircuitBreakerConfig` resuelta |
| `snapshot()` | Un `CircuitBreakerSnapshot`: estado, tasas y conteos de la ventana actual |
| `forceOpen()` | Rechaza toda llamada hasta `reset()`, sean cuales sean los resultados |
| `disable()` | Deja pasar toda llamada y no registra nada hasta `reset()` |
| `reset()` | Vuelve al estado inicial (`CLOSED`, o `DISABLED` si `enabled = false`) con una ventana vacía |

`registry.circuitBreakers()` lista todos los breakers creados hasta ahora, ordenados por id. Un breaker existe una vez que su interfaz se envolvió (`Resilient.of`/`create`) o su pipeline se construyó; un id desconocido lanza `IllegalArgumentException` [`R4C-REG-009`](../errors.md#r4c-reg-009), con una sugerencia "did you mean".

## Con otras políticas

El breaker es la tercera capa: dentro de Retry, alrededor de RateLimiter, Timeout y Bulkhead.

- **Detiene los reintentos.** Cada intento de un `@Retry` pasa por el breaker y queda registrado. Una vez que abre, el siguiente intento recibe `CallNotPermittedException`, que un retry nunca reintenta, digan lo que digan su `abortOn`, su `retryOn` o su classifier, así que el retry se detiene sin esperar (ver [Retry](retry.md#atributos) y el [resumen](README.md#un-breaker-abierto-detiene-los-reintentos)).
- **Nunca registra el rechazo de un límite local.** `BulkheadFullException`, `RateLimitExceededException` y `AdaptiveLimitFullException` dicen que esta aplicación está ocupada, no que la dependencia esté fallando, así que el breaker no las cuenta para ningún lado (una prueba half-open recupera su permiso), digan lo que digan `recordOn`, `ignoreOn` o un clasificador. Sin esa regla, una ráfaga que llena tu propio bulkhead, sin ninguna falla de la dependencia, abriría el breaker y mandaría todas las llamadas al fallback. Una dependencia lenta igual lo abre: por sus timeouts y llamadas lentas.
- **Registra los timeouts.** `CallTimeoutException` es una falla de la dependencia y cuenta como tal por defecto; ponla en `ignoreOn` si no debe contar. Lo mismo `CallNotPermittedException` de otro breaker más adentro. Un timeout no distingue una dependencia lenta de un proceso lento: cuando al propio servicio le falta CPU, típicamente en un arranque en frío con un límite de CPU de contenedor ajustado mientras compila el JIT, las llamadas de verdad pasan su timeout y pueden abrir el breaker hasta que pase `waitInOpen`. Dale al servicio margen de CPU al arrancar, o caliéntalo antes de que reciba tráfico ([Solución de problemas](../guides/troubleshooting.md#breaker-opens-at-startup)).
- Las llamadas rechazadas nunca llegan al rate limiter, así que no gastan sus permisos.
- Un `@Fallback` en el método ve `CallNotPermittedException` como cualquier otra falla; un método hermano puede recibirla como parámetro para responder distinto mientras el breaker está abierto.

### Con un fallback :id=with-a-fallback

Un `@Fallback` es siempre la capa más externa, así que ve `CallNotPermittedException` como cualquier otra falla. Un método hermano que recibe esa excepción como parámetro responde solo mientras el breaker está abierto; las fallas de la propia dependencia se siguen lanzando, y el breaker las sigue contando:

<!-- snippet: circuit-breaker-fallback -->
```java
@Fallback(method = "quoteWhileOpen")
@CircuitBreaker(name = "quotes", windowSize = 4, minimumCalls = 4)
String quote(String sku);

default String quoteWhileOpen(String sku, CallNotPermittedException open) {
    return "quotes are paused, try again shortly";   // the quote service is not called
}
```

Recibe `Throwable`, o ningún parámetro de excepción, para responder a cualquier falla; agrega sobrecargas para responder distinto a cada una ([Fallback](fallback.md#sibling-methods)).

## Async

Para un método que devuelve `CompletionStage<T>` o `CompletableFuture<T>`, el breaker pide un permiso antes de llamar, registra el resultado cuando el stage se completa y convierte un rechazo en un future fallido (la llamada no lanza ninguna excepción):

<!-- snippet: circuit-breaker-async -->
```java
@CircuitBreaker(name = "ledger-async", windowSize = 4, minimumCalls = 4)
CompletableFuture<Long> balanceAsync(String account);
```

Las llamadas lentas se cronometran hasta que el stage se completa. Una llamada cuyo future cancela quien llama no se registra, como una llamada ignorada: un permiso de half-open se devuelve ([cancelación](../guides/async.md#cancelación)). La excepción es un `Flux` cancelado después de su primer elemento, que cuenta como éxito ([métodos Flux](../guides/reactor.md#flux)). Ver [Métodos async](../guides/async.md).

## Lo mismo con `Pipeline`

<!-- snippet: circuit-breaker-pipeline -->
```java
Pipeline<String> charge = Pipeline.builder(registry, "payments", String.class)
        .circuitBreaker(cb -> cb.windowSize(10).minimumCalls(10).waitInOpen(Duration.ofSeconds(30)))
        .build();

String receipt = charge.execute(() -> backend.charge("order-1"));
```

El id `"payments"` es el id de instancia del breaker: `registry.circuitBreaker("payments")` lo devuelve, y un método anotado con `name = "payments"` y la misma configuración lo comparte. Ver [API Pipeline](../guides/pipeline.md).

## Eventos y snapshot

| Evento | Cuándo | Campos |
|---|---|---|
| `CircuitBreakerEvent.StateTransition` | Cada cambio de estado, publicado una vez, por el thread que lo hizo | `id`, `nanoTime`, `from`, `to` |
| `CircuitBreakerEvent.Rejected` | Se rechazó una llamada (abierto, forzado abierto o sin pruebas disponibles) | `id`, `nanoTime`, `state` |

`CircuitBreakerSnapshot(id, state, failureRate, slowCallRate, bufferedCalls, failedCalls, slowCalls)`: las tasas son porcentajes, o `-1` hasta que la ventana tiene `minimumCalls` llamadas (la tasa de llamadas lentas también es `-1` mientras la detección está desactivada). En half-open, los conteos son los de las pruebas. Ver [Observabilidad](../guides/observability.md).

## Probarlo con `ManualClock`

<!-- snippet: circuit-breaker-testing -->
```java
PaymentGateway payments = Resilient.of(PaymentGateway.class, backend, registry);
CircuitBreakerHandle breaker = registry.circuitBreaker("payments");

for (int i = 0; i < 5; i++) {
    payments.charge("ok-" + i);                       // 5 successes
}
down.set(true);
for (int i = 0; i < 5; i++) {
    assertThatThrownBy(() -> payments.charge("ko")).isInstanceOf(IllegalStateException.class);
}
assertThat(breaker.state()).isEqualTo(CircuitBreakerState.OPEN);   // 10 calls, 50% failed

assertThatThrownBy(() -> payments.charge("rejected")).isInstanceOf(CallNotPermittedException.class);

down.set(false);
ResilienceTesting.elapseWaitInOpen(breaker, clock);  // 30 s later, on the test's clock
payments.charge("probe-1");                          // half-open: 2 probes
payments.charge("probe-2");
assertThat(breaker.state()).isEqualTo(CircuitBreakerState.CLOSED);
```

Con un [`ManualClock`](../guides/testing.md), `waitInOpen`, las llamadas lentas y las ventanas por tiempo se miden en ese reloj. `ResilienceTesting.elapseWaitInOpen(breaker, clock)` lo avanza el `waitInOpen` del breaker; el breaker sigue reportando `OPEN` hasta que llega la siguiente llamada. Para poner un breaker directamente en un estado, usa `forceOpen()`, `disable()` y `reset()` en su handle.

## Letra chica

- Un `minimumCalls` mayor que el `windowSize` de una ventana por conteo queda con tope en `windowSize`. Una ventana por tiempo no tiene ese tope.
- `windowSize` es para una ventana por conteo y `windowDuration` para una por tiempo; cada ventana ignora el otro, así que los valores por defecto y las configuraciones con nombre pueden poner los dos. En una anotación, que decide por un solo método, un tamaño con `windowType = TIME`, una duración con `windowType = COUNT`, o los dos juntos, es un error de compilación ([`R4C-ATR-010`](../errors.md#r4c-atr-010)).
- Una ventana por tiempo lee el reloj en cada llamada. Una ventana por conteo solo lo lee si la detección de llamadas lentas está activa.
- Con los valores por defecto, el breaker necesita 100 llamadas antes de poder abrir. Para una dependencia de poco tráfico, baja `minimumCalls` (y `windowSize`), o usa una ventana por tiempo.
- Con concurrencia, la ventana por conteo es casi exacta, no exacta, a cambio de no usar locks: un éxito que termina justo cuando se cuenta la falla de otro thread puede no registrarse, y cuando dos llamadas separadas por una ventana entera compiten por el mismo slot, el slot se queda con la que llega última. Cada carrera mueve la tasa como mucho en una llamada.
- `CallNotPermittedException` no tiene stack trace, a propósito. Registra en el log el mensaje o `id()`.
- Errores relacionados: [`R4C-ATR-001`](../errors.md#r4c-atr-001) (sintaxis de duración), [`R4C-ATR-003`](../errors.md#r4c-atr-003) (`windowSize`, `minimumCalls`, `halfOpenCalls` menores que 1), [`R4C-ATR-004`](../errors.md#r4c-atr-004) (`waitInOpenMultiplier` menor que 1), [`R4C-ATR-005`](../errors.md#r4c-atr-005) (tasas fuera de (0, 100]), [`R4C-ATR-010`](../errors.md#r4c-atr-010) (tamaño o duración de ventana para el otro tipo de ventana), [`R4C-ATR-006`](../errors.md#r4c-atr-006) (`enabled`), [`R4C-CLS-011`](../errors.md#r4c-cls-011) (`classifier` junto con `recordOn`), [`R4C-REG-004`](../errors.md#r4c-reg-004) (`config` desconocida), [`R4C-REG-008`](../errors.md#r4c-reg-008) (`name` compartido con otra configuración), [`R4C-REG-009`](../errors.md#r4c-reg-009) (id desconocido en `registry.circuitBreaker`).

## Cuánto cuesta

> [!MEASURED]
> En AWS Graviton3 (`c7g.xlarge`, JDK 21), una llamada exitosa a través de `@CircuitBreaker` cuesta 1,9 ns y no asigna memoria, con 1 thread y con 4; Resilience4j 2.4.0 (ventana por conteo, estrategia `SYNCHRONIZED` por defecto) tarda 89,2 ns con 1 thread y 832 ns con 4. Con una de cada diez llamadas fallando, con 4 threads: 274 ns contra 910 ns. [Benchmarks: cierre del MVP](../benchmarks.md#cierre-del-mvp-classifier-pipeline-eventos-testkit-2026-10-24-aws-graviton3)
